# -*- coding: utf-8 -*-
"""从仓库源码里找横幅 / 图标 / 截图，写回 catalog.json 的 `art`。

为什么要有这个脚本：
    catalog 的 `art` 上游只认两种位置 —— fastlane 元数据图、`res/drawable*/banner.png`。
    剩下 3,500 款里绝大多数其实在 `docs/`、`screenshots/`、`assets/` 里放了图，
    只是位置不在那两个白名单里，于是详情页只能显示一张放大到糊的图标。

做法：**每个仓库只花 1 次请求**。
    `GET /repos/{repo}/git/trees/HEAD?recursive=1` 一次就把全仓库路径 + 字节数拿回来
    （不 clone、不逐目录列举），在本地按路径/文件名/体积打分挑图。

打分口径（都在 [pick_shots] / [pick_banner] / [pick_icon] 里）：
    目录名 > 文件名 > 数字序号；`res/`、`src/` 里的图降权；图标/logo/角标/壁纸/缩略图一律排除；
    太小（<15 KB 多是占位图）和太大（>4 MB 是宣传视频帧）的都不要。

用法：
    python tools/fetch_art.py --sample 30 --dry-run       # 抽样看挑选结果，不写文件
    python tools/fetch_art.py --limit 40                  # 只补前 40 个缺图的
    python tools/fetch_art.py --ids a b c                 # 指定几个 id，调试用
    python tools/fetch_art.py --token ghp_xxx             # 全量必备：匿名 60 次/小时，全量 3,500+
    python tools/fetch_art.py --art                       # 连空的 banner / icon 一起补
    python tools/fetch_art.py --shots-only                # 默认：只补截图，不动横幅图标

缓存：`data/art-cache.json`（键 repo）。命中就直接用，支持断点续跑；
      `--refresh` 强制重取。
"""
import argparse
import copy
import gzip
import json
import os
import re
import struct
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from concurrent.futures import ThreadPoolExecutor, as_completed
from http.client import IncompleteRead

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CATALOG = os.path.join(ROOT, "app", "src", "main", "assets", "catalog.json")
CACHE = os.path.join(ROOT, "data", "art-cache.json")
TREE = "https://api.github.com/repos/%s/git/trees/HEAD?recursive=1"
RAW = "https://raw.githubusercontent.com/%s/HEAD/%s"
UA = "OpenAPK-Art/1.0 (+https://github.com)"

MAX_SHOTS = 5                 # 详情页截图条最多 5 张（用户 2026-12-01 定）
MIN_BYTES = 15 * 1024         # 小于这个基本是占位图 / 1×1 透明块
MAX_BYTES = 4 * 1024 * 1024   # 大于这个是宣传视频帧或 PSD 导出，下载会拖慢详情页

IMG_EXT = (".png", ".jpg", ".jpeg", ".webp")

# 出现这些词段的一律不算素材（图标 / 角标 / 壁纸 / 缩略图 / 赞助码 / 遥控器示意图）
BAD_WORDS = re.compile(
    r"icon|logo|badge|wallpaper|screensaver|thumb|splash|favicon|avatar|qrcode|qr-code|qr_code|"
    r"feature[_-]?graphic|store[_-]?listing|screenshot[_-]?template|contribut|"
    r"zfb|alipay|wechat|weixin|donat|reward|sponsor|appreciate|"
    r"(^|[/_\-. ])(pay|payment|qr|control|remote|aerial|guide|tutorial)([^a-z]|$)",
    re.I,
)
# 这些目录里的图即便叫 screenshot 也不是界面（构建产物 / 依赖 / 测试夹具）
BAD_DIRS = {"node_modules", "build", "dist", "target", "vendor", "pods", ".git", ".gradle"}

SHOT_DIR = re.compile(r"screenshot|screens|shots?\b|previews?|gallery|demos?\b", re.I)
SHOT_NAME = re.compile(r"(^|[/_\-. ])(shot|screen|screenshot|preview|demo)[-_ ]?\d*", re.I)
ANDROID_RES = re.compile(r"(^|/)res/", re.I)

BANNER_RANK = [
    (re.compile(r"tv[_-]?banner", re.I), 100),
    (re.compile(r"(^|/)banner", re.I), 90),
    (re.compile(r"feature[_-]?graphic", re.I), 80),
    (re.compile(r"(^|/)(hero|cover|social[-_]?preview)", re.I), 70),
]
# vector drawable 横幅（Leanback 规范 160×90dp）：路径数据是 SVG 语法，但 XML 本身
# 不是图片，Coil 加载不了。自动流程只提示，不写 URL —— 要人工栅格化后自托管。
VECTOR_BANNER = re.compile(r"(?:^|/)res/drawable[^/]*/(?:tv[_-]?banner|banner)\.xml$", re.I)
ICON_RANK = [
    (re.compile(r"fastlane/.*/images/icon\.(png|webp)$", re.I), 100),
    (re.compile(r"(^|/)(ic_launcher|app[-_]?icon|logo)\.(png|webp)$", re.I), 80),
    (re.compile(r"(^|/)icon\.(png|webp)$", re.I), 70),
]
# 矢量图标：位图找不到时退而栅格化。adaptive-icon 是首选（自带背景），
# 其次是 drawable 里的 ic_launcher / app_icon 矢量。TV-only 应用常常只有矢量图标。
VECTOR_ICON_RANK = [
    (re.compile(r"mipmap[^/]*/ic_launcher\.xml$", re.I), 100),
    (re.compile(r"drawable[^/]*/ic_launcher\.xml$", re.I), 90),
    (re.compile(r"drawable[^/]*/(app[-_]?icon|ic_app|launcher_icon)\.xml$", re.I), 80),
    (re.compile(r"drawable[^/]*/logo\.xml$", re.I), 60),
]


# ---------------------------------------------------------------- README 预览图
#
# 为什么单独走一条通道：
#   仓库里真正"设计过、横屏"的图，八成只在 README 里出现过一次（`![](./docs/preview.png)`），
#   既不在 fastlane 白名单里、也不在 screenshots 目录下，tree 打分根本看不见。
#   而 fastlane 的 phoneScreenshots 全是 1080×1920 竖图 —— 电视上两侧一大片留白，
#   排得再准也只是凑数。README 里作者自己挑的那几张，往往才是唯一能用的横图。
#
# 代价：每个仓库多 1 次 raw 请求（不吃 API 限额），外加最多 6 次 Range 探尺寸。

README_NAMES = ("README.md", "readme.md", "README.MD", "Readme.md", "README.markdown")
MD_IMG = re.compile(r"!\[[^\]]*\]\(\s*<?([^)\s>]+)|<img[^>]+?src=[\"']([^\"']+)", re.I)
# README 里必然出现、但都不是界面的东西：徽章、图标、吉祥物、赞助、二维码
README_SKIP = re.compile(
    r"shields\.io|badgen\.net|badge|star-history|contrib\.rocks|visitor-badge|socialify|"
    r"opencollective|patreon|ko-fi|buymeacoffee|liberapay|paypal|"
    r"weixin|wechat|alipay|wxpay|"
    r"feature[_-]?graphic|"
    r"logo|icon|mascot|avatar|favicon|qrcode|qr-code|qr_code|sponsor|donat|appreciate|reward", re.I)
MAX_PREVIEW_BYTES = 2500 * 1024   # README 图常是 4K 原图，超过这个电视上加载会明显卡
MIN_PREVIEW_W = 640               # 小于这个宽度在电视上就是放大糊图（res/drawable 的 logo 常是 256）
MAX_ASPECT = 3.0                  # 宽高比超过 3:1 基本是页头 / 下载按钮 / 进度条，不是界面


def repo_path_of(u, repo):
    """README 里的图片地址 → 仓库内相对路径；外链（图床/徽章站）返回 None。

    只收「仓库自己托管」的图：raw.githubusercontent / github.com/…/blob 能稳定直连，
    外部图床既可能防盗链、也可能哪天挂掉，塞进 catalog 就是长期坏图。
    """
    u = u.strip().strip("<>").strip("\"'")
    if not u or u.startswith(("data:", "#", "mailto:")):
        return None
    if u.startswith("//"):
        u = "https:" + u
    if u.lower().startswith(("http://", "https://")):
        m = re.match(r"https?://raw\.githubusercontent\.com/[^/]+/[^/]+/[^/]+/(.+?)(?:[?#].*)?$", u, re.I)
        if m:
            return urllib.parse.unquote(m.group(1))
        m = re.match(r"https?://github\.com/[^/]+/[^/]+/(?:blob|raw)/[^/]+/(.+?)(?:[?#].*)?$", u, re.I)
        if m:
            return urllib.parse.unquote(m.group(1))
        return None
    p = urllib.parse.unquote(re.split(r"[?#]", u)[0])
    while p.startswith("./"):
        p = p[2:]
    if not p or p.startswith(("../", "/")):
        return None
    return p


def fetch_text(url, tries=2):
    """取纯文本。404 直接返回 None（换下一个文件名），网络抖动才重试。"""
    for _ in range(tries):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": UA})
            with urllib.request.urlopen(req, timeout=25) as r:
                return r.read().decode("utf-8", "replace")
        except urllib.error.HTTPError:
            return None
        except Exception:
            time.sleep(1)
    return None


def readme_image_paths(repo):
    """按 README 里出现的顺序，返回仓库内图片路径（最多 6 张候选）。"""
    for name in README_NAMES:
        txt = fetch_text(RAW % (repo, name))
        if not txt:
            continue
        out = []
        for m in MD_IMG.finditer(txt):
            raw = m.group(1) or m.group(2) or ""
            if README_SKIP.search(raw):
                continue
            if not re.search(r"\.(png|jpe?g|webp)([?#]|$)", raw, re.I):
                continue
            p = repo_path_of(raw, repo)
            if p and p not in out:
                out.append(p)
            if len(out) >= 6:
                break
        return out
    return []


def probe_meta(repo, path, cache_dims, tries=2):
    """(宽, 高, 字节数)。字节数从 Content-Range 的总长拿，拿不到记 0、不据此排除。

    **只有「确定不是图」才写负缓存**（404/410，或 200 但头部解不出宽高）。
    超时 / 连接重置这类抖动不落盘，只记一笔 `!fail` 给上层判断「这轮结论不可信」。
    2026-12-05 全量跑时踩过：24 并发把代理打满，每张图的探针都超时，
    负缓存一写，整个仓库就被永久判成「没有预览图」，重跑也是 0 命中。
    """
    key = path + "#meta"
    if key in cache_dims:
        v = cache_dims[key]
        return tuple(v) if v else None
    url = RAW % (repo, urllib.parse.quote(path))
    for i in range(tries):
        req = urllib.request.Request(url, headers={"User-Agent": UA, "Range": "bytes=0-16383"})
        try:
            with urllib.request.urlopen(req, timeout=20) as r:
                head = r.read(16384)
                cr = r.headers.get("Content-Range") or ""
                tail = cr.rsplit("/", 1)[-1] if "/" in cr else ""
                total = int(tail) if tail.isdigit() else 0
            wh = img_size(head)
            if wh:
                out = (wh[0], wh[1], total)
                cache_dims[key] = list(out)
                return out
            cache_dims[key] = None          # 200 但解不出宽高：确实不是图
            return None
        except urllib.error.HTTPError as e:
            if e.code in (404, 410):
                cache_dims[key] = None
                return None
        except Exception:
            pass
        if i + 1 < tries:
            time.sleep(0.8)
    cache_dims["!fail"] = cache_dims.get("!fail", 0) + 1   # 抖动，不下结论
    return None


def path_of_url(u):
    """catalog 里的 raw URL → 仓库内路径；解析不了返回空串。用来判断两张图是不是同一张。"""
    if not u:
        return ""
    m = re.search(r"raw\.githubusercontent\.com/[^/]+/[^/]+/[^/]+/(.+)$", u)
    return urllib.parse.unquote(m.group(1)) if m else ""


def pick_readme_previews(repo, cache_dims, skip=(), limit=3):
    """README 里挑横屏 / 近方形的图。竖图直接丢 —— fastlane 已经有一堆，电视上也难看。

    [skip] 是已经在 banner / feature 里的路径：同一张图再进截图条，详情页会出现两遍。

    返回 (paths, 有抖动)。第二个值为真说明这轮有探针超时，**结论不可信**，
    调用方不该把「没有预览图」写进缓存，否则要 --force 才能救回来。
    """
    cache_dims.pop("!fail", None)
    wide, square = [], []
    for p in readme_image_paths(repo):
        if p in skip:
            continue
        m = probe_meta(repo, p, cache_dims)
        if not m:
            continue
        w, h, nbytes = m
        if nbytes and nbytes > MAX_PREVIEW_BYTES:
            continue
        if w < MIN_PREVIEW_W:
            continue
        if h and (w > h * MAX_ASPECT or w < h * 0.9):
            continue                    # 细长条 / 竖图都不是界面截图
        if w >= h * 1.15:
            wide.append(p)
            if len(wide) >= limit:      # 够数就停，省掉后面几张图的探针
                break
        elif w >= h * 0.9:
            square.append(p)
    return (wide + square)[:limit], bool(cache_dims.pop("!fail", 0))


_RAW_URL = re.compile(
    r"https?://raw\.githubusercontent\.com/([^/]+)/([^/]+)/(?:refs/heads/)?[^/]+/(.+)", re.I
)


def shot_key(url):
    """同一张图的不同 ref 写法算同一个键：`.../HEAD/a.png` 与 `.../main/a.png` 是同一张。

    目录里混着两种来源 —— 脚本写 HEAD，人工补的常常写 main（见 §36 的 MyDouyin），
    只按完整 URL 去重会让同一张图在详情页出现两次。
    """
    m = _RAW_URL.match(url)
    if not m:
        return url.lower()
    return "%s/%s/%s" % (m.group(1).lower(), m.group(2).lower(), m.group(3).lower())


def merge_shots(front, back):
    """README 图排前面（作者自己挑的展示图），fastlane 截图补后面，去重后截到 5 张。"""
    out, seen = [], set()
    for u in list(front) + list(back):
        if not u:
            continue
        k = shot_key(u)
        if k in seen:
            continue
        seen.add(k)
        out.append(u)
    return out[:MAX_SHOTS]


# ---------------------------------------------------------------- 打分


def _is_img(path):
    return path.lower().endswith(IMG_EXT)


def _usable(entry):
    """体积过滤：tree 接口对 >100 MB 的文件不给 size，那种直接跳过。"""
    size = entry.get("size")
    if entry.get("type") != "blob" or not _is_img(entry["path"]):
        return False
    if size is None or size < MIN_BYTES or size > MAX_BYTES:
        return False
    if set(entry["path"].lower().split("/")) & BAD_DIRS:
        return False
    if BAD_WORDS.search(entry["path"]):
        return False
    return True


def score_shot(entry):
    path = entry["path"]
    parts = path.split("/")
    dirs = "/".join(parts[:-1])
    name = parts[-1]
    score = 0
    if SHOT_DIR.search(dirs):
        score += 4
    if "fastlane" in dirs.lower() and re.search(r"(phone|teninch|seveninch|tv)screenshots", dirs, re.I):
        score += 3
    if SHOT_NAME.search(name):
        score += 2
    if dirs.startswith("docs") or "/docs/" in "/" + dirs:
        score += 1
    if re.search(r"\d", name):
        score += 1
    if ANDROID_RES.search(path):
        score -= 1          # res/drawable 里的多是自己造的占位图
    if len(parts) > 5:
        score -= 1          # 太深的多半是示例工程
    return score


def natkey(s):
    """`Screenshot_10` 要排在 `Screenshot_9` 后面 —— 纯字典序会把 05 排到 01 前面。"""
    return [(0, int(t)) if t.isdigit() else (1, t.lower()) for t in re.split(r"(\d+)", s) if t != ""]


def img_size(head):
    """从文件头读尺寸，只花 header 字节，不解码图片。PNG / JPEG / WebP 三种足够覆盖。

    为什么必须读：树接口只给路径和字节数，**不知道宽高**。而电视上要的是横屏图，
    9:16 的手机商店截图塞进 16:9 的截图条只剩中间一条，用户明确要求「尽量横屏」。"""
    if head[:8] == b"\x89PNG\r\n\x1a\n" and len(head) >= 24:
        w, h = struct.unpack(">II", head[16:24])
        return w, h
    if head[:4] == b"RIFF" and head[8:12] == b"WEBP" and len(head) >= 30:
        chunk = head[12:16]
        if chunk == b"VP8X":
            w = int.from_bytes(head[24:27], "little") + 1
            h = int.from_bytes(head[27:30], "little") + 1
            return w, h
        if chunk == b"VP8 ":
            w = int.from_bytes(head[26:28], "little") & 0x3FFF
            h = int.from_bytes(head[28:30], "little") & 0x3FFF
            return w, h
        if chunk == b"VP8L" and len(head) >= 25:
            bits = int.from_bytes(head[21:25], "little")
            return (bits & 0x3FFF) + 1, ((bits >> 14) & 0x3FFF) + 1
        return None
    if head[:2] == b"\xff\xd8":                     # JPEG：扫到 SOF 段
        i = 2
        while i + 9 < len(head):
            if head[i] != 0xFF:
                i += 1
                continue
            m = head[i + 1]
            if m in (0xD8, 0xD9) or 0xD0 <= m <= 0xD7:
                i += 2
                continue
            seg = struct.unpack(">H", head[i + 2:i + 4])[0]
            if 0xC0 <= m <= 0xCF and m not in (0xC4, 0xC8, 0xCC):
                h, w = struct.unpack(">HH", head[i + 5:i + 9])
                return w, h
            i += 2 + seg
        return None
    return None


def probe_size(repo, path, cache_dims):
    """取 16 KB 头读宽高；命中缓存就不再发请求。读不到就当未知，不影响别的候选。"""
    if path in cache_dims:
        v = cache_dims[path]
        return tuple(v) if v else None
    url = RAW % (repo, urllib.parse.quote(path))
    req = urllib.request.Request(url, headers={"User-Agent": UA, "Range": "bytes=0-16383"})
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            size = img_size(r.read(16384))
    except Exception:
        size = None
    cache_dims[path] = list(size) if size else None
    return size


def pick_shots(entries, repo="", cache_dims=None):
    """先按路径打分筛候选，再看宽高把横屏的排到前面。

    排序：横屏（宽 ≥ 高 × 1.15）→ 近方形 → 竖屏；同一档内按路径分、再按自然序号。
    横屏不足 3 张时才用竖屏补齐；若全是竖屏（或近方形），最多只留 2 张
    （电视上竖图两侧全是留白，用户 2026-12-11 定的规矩）。"""
    cands = [(score_shot(e), e) for e in entries if _usable(e)]
    cands = [(s, e) for s, e in cands if s >= 3]
    cands.sort(key=lambda x: (-x[0], natkey(x[1]["path"])))

    seen, pool = set(), []
    for s, e in cands:
        key = os.path.basename(e["path"]).lower()
        if key in seen:
            continue
        seen.add(key)
        pool.append((s, e))
        if len(pool) >= 10:          # 最多探 10 张，够挑 5 张横屏
            break

    sized = []
    for s, e in pool:
        wh = probe_size(repo, e["path"], cache_dims) if (repo and cache_dims is not None) else None
        if wh:
            w, h = wh
            tier = 0 if w >= h * 1.15 else (1 if w >= h * 0.9 else 2)
        else:
            tier = 1                 # 读不到就按近方形算，不给它优先也不排除
        sized.append((tier, -s, e))
    sized.sort(key=lambda x: (x[0], x[1], natkey(x[2]["path"])))

    wide = [e["path"] for t, _, e in sized if t == 0][:MAX_SHOTS]
    rest = [e["path"] for t, _, e in sized if t != 0]
    if len(wide) < 3:
        # 没有横屏时，竖屏/近方形最多 2 张，不再拿满 5 张竖图占位。
        wide += rest[: min(MAX_SHOTS - len(wide), 2)]
    return wide


def pick_banner(entries, allow_feature=False):
    """挑横幅。默认不认 featureGraphic —— 它是商店头图，且常被 `art.feature` 占用。

    `allow_feature=True` 时，在没有任何专用 banner 的仓库上退而用它：
    Google Play 的 featureGraphic 是 1024×500 的设计稿，塞进 16:9 的横幅位只是轻微留边，
    比「没有横幅 → 详情页只剩一张糊图标」强。只在显式传参时启用，避免全量跑改写上千条。
    """
    best = None
    for e in entries:
        if not _usable(e):
            if not (allow_feature and re.search(r"feature[_-]?graphic", e["path"], re.I)
                    and e.get("type") == "blob" and _is_img(e["path"])):
                continue
        size = e.get("size") or 0
        if size < 8 * 1024:
            continue
        for rx, rank in BANNER_RANK:
            if rx.search(e["path"]):
                # 同等匹配下挑大一点的（320×180 的 TV banner 只有 8 KB，能大就大）
                cand = (rank, min(size, 400 * 1024), e["path"])
                if best is None or cand > best:
                    best = cand
                break
    return best[2] if best else None


def pick_icon(entries):
    best = None
    for e in entries:
        if e.get("type") != "blob" or not _is_img(e["path"]):
            continue
        size = e.get("size") or 0
        if size < 2 * 1024 or size > 1024 * 1024:
            continue
        for rx, rank in ICON_RANK:
            if rx.search(e["path"]):
                cand = (rank, min(size, 256 * 1024), e["path"])
                if best is None or cand > best:
                    best = cand
                break
    return best[2] if best else None


def pick_vector_icon(entries):
    """位图图标缺失时挑一个矢量图标（adaptive-icon 优先）。返回仓库内路径。"""
    best = None
    for e in entries:
        if e.get("type") != "blob" or not e["path"].lower().endswith(".xml"):
            continue
        for rx, rank in VECTOR_ICON_RANK:
            if rx.search(e["path"]):
                cand = (rank, -len(e["path"]), e["path"])
                if best is None or cand > best:
                    best = cand
                break
    return best[2] if best else None


# ---------------------------------------------------------------- 抓取


class Limiter:
    """匿名 60 次/小时，全量必须带 token；额度用尽就停，不要硬撞墙。"""

    def __init__(self, token):
        self.token = token
        self.remaining = None

    def headers(self):
        # gzip 很关键：readest 这种仓库的树有 1.9 MB，国内链路 50 多秒；压完 ~180 KB
        h = {"User-Agent": UA, "Accept": "application/vnd.github+json", "Accept-Encoding": "gzip"}
        if self.token:
            h["Authorization"] = "bearer " + self.token
        return h

    def note(self, resp):
        try:
            self.remaining = int(resp.headers.get("X-RateLimit-Remaining", ""))
        except (TypeError, ValueError):
            pass


def _raw_openers():
    """raw / codeload 下载的 opener 候选：环境变量代理 → 系统默认 → 直连。

    本机 v2rayN 的 mixed 代理对 raw.githubusercontent.com 偶发 502 / SSL EOF，
    而 CI 上系统默认 opener 正常。设 OPENAPK_RAW_PROXY=http://127.0.0.1:10808
    可优先走本地代理；不设时行为与原版一致（系统默认），最后兜底直连。
    """
    ops = []
    alt = os.environ.get("OPENAPK_RAW_PROXY", "").strip()
    if alt:
        ph = urllib.request.ProxyHandler({"http": alt, "https": alt})
        ops.append(urllib.request.build_opener(ph))
    ops.append(urllib.request.build_opener())                               # 系统默认
    ops.append(urllib.request.build_opener(urllib.request.ProxyHandler({})))  # 直连兜底
    return ops


# 公共代理前缀：本机实测 raw + release 都真通（2026-12-13）。其它 18 条要么 502/429，
# 要么返回 HTTP 200 但正文是 HTML 落地页 / JS 跳转页，会被 _verify_magic 拦掉，不放进来。
PUBLIC_PROXY_PREFIXES = (
    "https://gh-proxy.org/",
    "https://cors.isteed.cc/",
)


def _relay_prefixes():
    """代理 URL 前缀候选：自建 relay 优先，其次公共代理。

    默认走自建 relay（部署在 openapktv.com/gh，与网站同域名同部署，比公共代理稳
    也不吃 workers.dev 的不稳定）。设 OPENAPK_RELAY="" 可显式禁用自建走纯公共代理；
    设成别的 URL 可指向自己的部署。
    """
    out = []
    relay = os.environ.get("OPENAPK_RELAY", "https://openapktv.com/gh").strip()
    if relay:
        out.append(relay.rstrip("/") + "/")
    out.extend(PUBLIC_PROXY_PREFIXES)
    return out


def _looks_like_landing(data):
    """假 OK 拦截：代理返回的 HTML 落地页 / JS 跳转页，不是真实文件字节。

    实测 gh-proxy.cfd / gitproxy.click / gh-proxy.net 会回 200 + 几百字节的
    <script>window.location...</script>，只看状态码会把跳转页当图片存下来。
    """
    if not data:
        return True
    head = data[:1024].lstrip().lstrip(b"\xef\xbb\xbf").lower()
    if head.startswith(b"<") and not head.startswith(
            (b"<?xml", b"<vector", b"<layer-list", b"<shape", b"<svg", b"<!--")):
        return True
    for marker in (b"<!doctype html", b"<html", b"<script", b"window.location",
                   b"document.location", b"<meta http-equiv"):
        if marker in head:
            return True
    return False


def _verify_magic(data, kind):
    """按文件类型校验魔数；kind=None 时只做假页面拦截。"""
    if _looks_like_landing(data):
        return False
    if not kind:
        return True
    if kind == "png":
        return data.startswith(b"\x89PNG\r\n\x1a\n")
    if kind == "jpg":
        return data.startswith(b"\xff\xd8\xff")
    if kind == "webp":
        return data[:4] == b"RIFF" and data[8:12] == b"WEBP"
    if kind == "gif":
        return data.startswith(b"GIF8")
    if kind == "zip":
        return data[:2] == b"PK"
    if kind == "xml":
        s = data[:256].lstrip().lstrip(b"\xef\xbb\xbf").lower()
        return s.startswith((b"<?xml", b"<vector", b"<layer-list", b"<shape", b"<svg", b"<!--"))
    return True


def _kind_of_path(path):
    """从仓库内路径推断期望的文件类型，供 fetch_raw_bytes 做魔数校验。"""
    p = path.lower()
    if p.endswith(".png"):
        return "png"
    if p.endswith((".jpg", ".jpeg")):
        return "jpg"
    if p.endswith(".webp"):
        return "webp"
    if p.endswith(".gif"):
        return "gif"
    if p.endswith(".xml"):
        return "xml"
    return None


def _open_with_fallback(url, timeout=120, headers=None, kind=None):
    """用 opener 候选链依次打开 URL，读成 bytes 并按 kind 校验后返回。

    每个 opener 都单独校验，避免系统代理回的 HTML 假页挡住后面的直连。
    """
    req = urllib.request.Request(url, headers=headers or {"User-Agent": UA})
    last = None
    for op in _raw_openers():
        try:
            r = op.open(req, timeout=timeout)
            try:
                buf = r.read()
            finally:
                r.close()
            if _verify_magic(buf, kind):
                return buf
            last = RuntimeError("内容校验失败 %s" % url[:80])
        except Exception as e:
            last = e
    raise last if last else RuntimeError("fetch failed")


def fetch_bytes(url, timeout=120, headers=None, kind=None):
    """取 URL 字节：原始 URL → 自建 relay → 公共代理前缀，逐个校验内容真假。

    只换 URL 前缀、不换 opener，本机 10808 与 CI 直连两条链都复用；
    每个候选都按 kind 校验，挡掉返回 200 的 HTML/JS 落地页。
    """
    last = None
    for u in [url] + [p + url for p in _relay_prefixes()]:
        try:
            return _open_with_fallback(u, timeout=timeout, headers=headers, kind=kind)
        except Exception as e:
            last = e
    raise last if last else RuntimeError("fetch failed")


def fetch_tree_via_codeload(repo):
    """API 限额耗尽（403/429）时的降级路径：下载整仓 zip 当树用，不吃 API 限额。

    返回与 GitHub tree API 同构的 (sha, entries)，entries 每项含 path/size/type。
    zip 顶层目录是 `<repo>-<branch>`，剥掉这层前缀就是仓库内路径。
    默认分支名未知，逐个试 main / master；都不行抛异常。
    """
    import io
    import zipfile
    last = None
    for branch in ("main", "master"):
        url = "https://codeload.github.com/%s/zip/refs/heads/%s" % (repo, branch)
        try:
            buf = fetch_bytes(url, timeout=180, kind="zip")
            z = zipfile.ZipFile(io.BytesIO(buf))
            prefix = z.namelist()[0].split("/")[0] + "/"   # 顶层目录
            entries = []
            for zi in z.infolist():
                if zi.is_dir():
                    continue
                p = zi.filename[len(prefix):] if zi.filename.startswith(prefix) else zi.filename
                entries.append({"path": p, "size": zi.file_size, "type": "blob"})
            # 统一用 HEAD：与 API 路径拼出的 raw URL 保持一致（默认分支最新），
            # 不要返回分支名让 URL 里出现 /master/ 这种与其它条目不同的写法。
            return "HEAD", entries
        except Exception as e:
            last = e
    raise last


def fetch_tree(repo, lim, tries=3):
    url = TREE % urllib.parse.quote(repo)
    last = None
    for _ in range(tries):
        req = urllib.request.Request(url, headers=lim.headers())
        try:
            with urllib.request.urlopen(req, timeout=120) as r:
                lim.note(r)
                buf = bytearray()
                while True:                     # 大仓库会被中途掐断，分块读比 read() 稳
                    chunk = r.read(65536)
                    if not chunk:
                        break
                    buf += chunk
                if r.headers.get("Content-Encoding") == "gzip":
                    buf = bytearray(gzip.decompress(bytes(buf)))
            data = json.loads(bytes(buf).decode())
            return data.get("sha") or "", data.get("tree") or []
        except urllib.error.HTTPError as e:
            if e.code in (403, 429):
                # 限额耗尽 / 限流：codeload 不走 API，照常把这一轮跑完
                print("    ~ %s API %s，降级 codeload 取树" % (repo, e.code), file=sys.stderr)
                return fetch_tree_via_codeload(repo)
            raise                               # 404 等重试没意义，交给上层判断
        except (urllib.error.URLError, IncompleteRead, OSError) as e:
            last = e
        time.sleep(1)
    # 网络反复失败也试一次 codeload（另一条链路，可能更稳）
    try:
        return fetch_tree_via_codeload(repo)
    except Exception:
        raise last if last else RuntimeError("tree fetch failed")


def one(app, lim, rec_in, with_art, force=False, repick=False, readme=False, readme_only=False,
        banner_from_feature=False, icon_only=False):
    """返回 (id, patch, rec)。

    rec 是这个仓库的缓存记录，**由 worker 拿副本改、交回主线程合并** —— 多线程直接往
    共享的 cache dict 里塞键，会让 flush() 里的 json.dump 撞上
    `RuntimeError: dictionary changed size during iteration`（2026-12-05 全量跑时炸过）。
    """
    # 人工补充过图的应用整条跳过：art/apps/<id>/ 里的图是提 APK 或手绘的，
    # 上游根本没有可抓的同款，自动流程再挑一次只会把它盖回一张糊图。
    if app.get("artSrc") == "overlay":
        return app["id"], None, None
    repo = app["repo"]
    art = app.get("art") or {}
    rec = copy.deepcopy(rec_in) if rec_in else {}
    need_shots = False if (readme_only or icon_only) else (force or repick or not art.get("shots"))
    need_banner = with_art and not icon_only and not art.get("banner")
    need_icon = with_art and (force or not art.get("icon"))
    # README 预览图只取一次，结果进缓存；--force 才重取（README 改图不频繁）
    need_readme = readme and (force or "readme" not in rec)
    if not (need_shots or need_banner or need_icon or need_readme):
        return app["id"], None, None

    patch = {}
    previews = []
    if need_readme:
        dims = rec.setdefault("dims", {})
        # 已经当 banner / feature 用过的图不再进截图条（DECISIONS §16.2）
        skip = {path_of_url(art.get("banner")), path_of_url(art.get("feature"))}
        previews, shaky = pick_readme_previews(repo, dims, skip)
        # 有探针超时又没挑到图：别记「这个仓库没有预览图」，下次重试
        if previews or not shaky:
            rec["readme"] = {"ts": int(time.time()), "shots": previews}
    elif readme:
        previews = (rec.get("readme") or {}).get("shots") or []

    # 只补 README 时不必取 tree —— 省一次 API 限额（全量 3,500 个差别很大）
    entries, sha = [], rec.get("sha") or ""
    if need_shots or need_banner or need_icon:
        sha, entries = fetch_tree(repo, lim)

    if need_shots:
        dims = rec.setdefault("dims", {})
        shots = pick_shots(entries, repo, dims)
        if shots or force:
            # force 时即便一张都没挑到也写空数组 —— 用来清掉之前挑错的截图
            patch["shots"] = [RAW % (repo, urllib.parse.quote(p)) for p in shots]
        if repick and patch.get("shots"):
            wide = [(dims.get(p) or [0, 0]) for p in shots]
            if not any(w and w[0] >= w[1] * 1.15 for w in wide):
                rec["portrait_final"] = True   # 真没有横图，别再来重挑
    # README 的图排在 fastlane 截图前面：那是作者自己挑出来展示的
    if previews:
        base = patch.get("shots") or art.get("shots") or []
        patch["shots"] = merge_shots(
            [RAW % (repo, urllib.parse.quote(p)) for p in previews], base)
    if need_banner:
        b = pick_banner(entries, allow_feature=banner_from_feature)
        if b:
            patch["banner"] = RAW % (repo, urllib.parse.quote(b))
        else:
            vb = next((e["path"] for e in entries if VECTOR_BANNER.search(e["path"])), None)
            if vb:
                print("  ! %s 有 vector 横幅 %s（XML 不是图片，需转 PNG 自托管）" % (repo, vb),
                      file=sys.stderr)
    if need_icon:
        i = pick_icon(entries)
        if i:
            patch["icon"] = RAW % (repo, urllib.parse.quote(i))
        else:
            # 没有位图图标就栅格化矢量图标：TV-only 应用十有八九只给了 ic_launcher.xml
            v = pick_vector_icon(entries)
            if v:
                import vector_banner as VB
                name = app["id"] + "-icon.png"
                try:
                    out = os.path.join(ROOT, "data", "art", name)
                    VB.render_icon([e["path"] for e in entries], v,
                                   lambda p: fetch_raw_bytes(p, repo), out)
                    patch["icon"] = SELF_ART % name
                    upload_self_hosted(out, name)
                except Exception as e:
                    print("  ! %s 矢量图标失败 %s: %s" % (repo, v, e), file=sys.stderr)
    if sha:
        rec["sha"] = sha
    # 合并而不是覆盖：只跑 --readme 时 patch 里没有 banner/icon，别把旧 patch 冲掉
    rec["patch"] = dict(rec.get("patch") or {}, **patch)
    rec["ts"] = int(time.time())
    return app["id"], patch, rec


def load_cache():
    try:
        with open(CACHE, encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError):
        return {}


SELF_ART = "https://art.openapktv.com/%s"   # R2 bucket openapk-art 自定义域，见 tools/r2_art.py
LEGACY_SELF_ART = "https://openapktv.com/art/"   # 旧 Worker /art/* 地址，仅用于识别历史条目


def upload_self_hosted(path, name):
    """自托管图落在本地后同步到 R2；失败不阻塞写回，但提示手动补传。"""
    try:
        import r2_art
        rel = os.path.relpath(path, ROOT).replace("\\", "/")
        r2_art.upload_rel(rel)
        return True
    except Exception as e:
        print("  ! 上传 R2 失败 %s: %s（手动执行 python tools/r2_art.py data/art/%s）" % (name, e, name),
              file=sys.stderr)
        return False


def fetch_raw_bytes(path, repo, tries=3):
    """取仓库内文件的原始字节；raw 不吃 API 限额，只做网络重试。

    走 fetch_bytes：原始 URL 不通时自动换自建 relay / 公共代理前缀，
    并按扩展名校验魔数，挡掉代理返回的 HTML/JS 假页。
    """
    url = "https://raw.githubusercontent.com/%s/HEAD/%s" % (repo, urllib.parse.quote(path))
    kind = _kind_of_path(path)
    last = None
    for _ in range(tries):
        try:
            return fetch_bytes(url, timeout=40, kind=kind)
        except Exception as e:
            last = e
    raise last


def detect_banner_mode(ids=None, write=False, token="", limit=0, top=0, dry_run=False, force=False,
                       workers=4):
    """横幅专项入口：找出仓库里的位图 / 矢量横幅。

    默认只报告；`--write` 时把 `<vector>` / `<layer-list>` 横幅栅格化到 data/art/
    并写回 catalog —— 位图候选不动，交给正常的 --art 流程。
    """
    import vector_banner as VB

    with open(CATALOG, encoding="utf-8") as f:
        doc = json.load(f)
    cache = load_cache()
    by_id = {a["id"]: a for a in doc["apps"]}
    lim = Limiter(token)

    apps = list(doc["apps"])
    if top:
        apps = sorted(apps, key=lambda a: -a["stars"])[:top]
    if ids:
        apps = [a for a in apps if a["id"] in ids]
    if limit:
        apps = apps[:limit]

    print("横幅检测：%d 个仓库%s%s" % (len(apps), "（写回）" if write else "", "（试跑）" if dry_run else ""))
    n_vec = n_raster = n_wrote = 0

    def plan(a):
        """worker：取树 → 判矢量/位图 → 需要时渲染 PNG。只碰文件，不动 doc/cache。"""
        if a.get("artSrc") == "overlay":
            return None
        try:
            _, entries = fetch_tree(a["repo"], lim)
        except urllib.error.HTTPError as e:
            return a, {"err": "HTTP %s" % e.code}
        except Exception as e:
            return a, {"err": str(e)}
        paths = [e["path"] for e in entries]
        vec = sorted({p for p in paths if VECTOR_BANNER.search(p)})
        raster = pick_banner(entries, allow_feature=True)
        cur = (a.get("art") or {}).get("banner") or ""
        name = a["id"] + "-banner.png"
        self_hosted = cur.startswith(SELF_ART % "") or cur.startswith(LEGACY_SELF_ART) or "/data/art/" in cur
        info = {"vec": len(vec), "raster": raster, "cur": cur, "name": name,
                "self_hosted": self_hosted}
        if not (write and vec and (force or not self_hosted)):
            return a, info
        out = os.path.join(ROOT, "data", "art", name)
        try:
            info["size"] = VB.render_banner(
                paths, vec[0], lambda p, repo=a["repo"]: fetch_raw_bytes(p, repo), out)
            upload_self_hosted(out, name)
        except Exception as e:
            info["err"] = "渲染失败 %s: %s" % (vec[0], e)
            return a, info
        info["url"] = SELF_ART % name
        return a, info

    with ThreadPoolExecutor(max_workers=workers) as ex:
        futs = [ex.submit(plan, a) for a in apps]
        for f in as_completed(futs):
            got = f.result()
            if not got:
                continue
            a, info = got
            if "err" in info and "vec" not in info:      # 取树就失败
                print("  ! %-38s %s" % (a["id"], info["err"]))
                continue
            vec, raster, cur = info["vec"], info["raster"], info["cur"]
            if vec:
                n_vec += 1
            if raster:
                n_raster += 1
            action = ("已自托管" if info["self_hosted"] and not force else
                      ("栅格化 → " + info["name"] if write else "待栅格化")) if vec else (
                "位图 " + raster.rsplit("/", 1)[-1] if raster else "无素材")
            print("  %-38s 矢量=%d 位图=%s 当前=%s | %s" %
                  (a["id"], vec, "有" if raster else "无", "有" if cur else "无", action))
            if info.get("err"):
                print("    ! %s" % info["err"], file=sys.stderr)
                continue
            if not info.get("url"):
                continue
            a.setdefault("art", {})["banner"] = info["url"]
            rec = cache.setdefault(a["repo"], {})
            rec.setdefault("patch", {})["banner"] = info["url"]
            rec["ts"] = int(time.time())
            n_wrote += 1
            print("    ok %dx%d → %s" % (info["size"][0], info["size"][1], info["name"]))

    print("\n完成：矢量横幅 %d，位图候选 %d，写回 %d" % (n_vec, n_raster, n_wrote))
    if write and n_wrote and not dry_run:
        save_json(CATALOG, doc)
        save_json(CACHE, cache)
        print("已写回 %s（%d 条）" % (CATALOG, n_wrote))
    elif write and dry_run:
        print("--dry-run：不写文件")


def save_json(path, obj, indent=None):
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8", newline="") as f:
        json.dump(obj, f, ensure_ascii=False, separators=(",", ":") if indent is None else None,
                  indent=indent)
    os.replace(tmp, path)


def default_token():
    """token 来源：环境变量 > 家目录文件（--token 仍然优先）。

    本机把 PAT 放在 ~/.gh_token 或 ~/.gh_token.txt 里，省得每条命令前 export；
    读不到就返回空串，退回匿名 60 次/小时。
    """
    v = (os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN") or "").strip()
    if v:
        return v
    home = os.path.expanduser("~")
    for name in (".gh_token", ".gh_token.txt", ".config/gh_token"):
        try:
            with open(os.path.join(home, name), encoding="utf-8") as f:
                v = f.read().strip()
        except OSError:
            continue
        if v:
            return v
    return ""


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--limit", type=int, default=0, help="最多处理多少个仓库（0 = 不限）")
    ap.add_argument("--sample", type=int, default=0, help="按星标取前 N 个做抽样自检")
    ap.add_argument("--top", type=int, default=0, help="只在星标前 N 名里补（重复跑幂等，适合定时任务）")
    ap.add_argument("--ids", nargs="*", default=None, help="只处理这些 id")
    ap.add_argument("--ids-file", default="", help="从文件读 id（一行一个），上千条时避免命令行超长")
    ap.add_argument("--vector-icon", action="store_true",
                    help="只补缺图标的条目：位图找不到就把矢量 ic_launcher 栅格化自托管")
    ap.add_argument("--workers", type=int, default=4)
    ap.add_argument("--token", default=default_token())
    ap.add_argument("--art", action="store_true", help="连空的 banner / icon 一起补")
    ap.add_argument("--shots-only", action="store_true", help="（默认行为）只补截图")
    ap.add_argument("--refresh", action="store_true", help="忽略缓存重新取树")
    ap.add_argument("--force", action="store_true", help="已有截图的也重挑（配合 --ids 修单个条目）")
    ap.add_argument("--repick-portrait", action="store_true",
                    help="把「全是竖图」的旧条目重新挑一次（按缓存里的宽高判断，不花请求）")
    ap.add_argument("--readme", action="store_true",
                    help="把 README 里展示的预览图并进截图条（对已有截图的条目也生效）")
    ap.add_argument("--readme-only", action="store_true",
                    help="只补 README 预览图，不取 tree / 不补截图横幅（不耗 API 限额，可全量跑）")
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--banner-from-feature", action="store_true",
                    help="没有专用 banner 时用 fastlane 的 featureGraphic 顶上（只对 --ids 之类的小批量用）")
    ap.add_argument("--detect-banner", action="store_true",
                    help="横幅专项入口：列出位图/矢量横幅；--write 时自动栅格化矢量横幅并自托管")
    ap.add_argument("--write", action="store_true", help="配合 --detect-banner 写回目录；--force 可重渲已自托管的")
    args = ap.parse_args()

    if args.ids_file:
        with open(args.ids_file, encoding="utf-8") as f:
            extra = [x.strip() for x in f if x.strip()]
        args.ids = list(args.ids or []) + extra

    if args.detect_banner:
        detect_banner_mode(args.ids, args.write, args.token, args.limit, args.top, args.dry_run,
                           args.force, args.workers)
        return

    with_art = (args.art or args.vector_icon) and not args.shots_only and not args.readme_only
    readme = args.readme or args.readme_only
    readme_only = args.readme_only
    with open(CATALOG, encoding="utf-8") as f:
        doc = json.load(f)
    apps = doc["apps"]
    by_id = {a["id"]: a for a in apps}

    cache = load_cache()
    lim = Limiter(args.token)

    todo, repick_set = [], set()
    for a in apps:
        if args.ids and a["id"] not in args.ids:
            continue
        if a.get("artSrc") == "overlay":
            continue          # 人工补过图，交给 tools/apply_overlay.py 管
        art = a.get("art") or {}
        rec = cache.get(a["repo"]) or {}
        has_shots = bool(art.get("shots")) and not (args.force or args.repick_portrait)
        repick = False
        if art.get("shots") and args.repick_portrait and not rec.get("portrait_final"):
            dims = rec.get("dims") or {}
            known = [dims.get(x.rpartition("/HEAD/")[2]) for x in art["shots"]]
            known = [k for k in known if k]
            repick = bool(known) and not any(k[0] >= k[1] * 1.15 for k in known)
        if repick:
            repick_set.add(a["id"])
        need_readme = readme and (args.refresh or args.force or "readme" not in rec)
        if args.readme_only:
            if need_readme:
                todo.append(a)
            continue
        if args.vector_icon:
            if args.force or not art.get("icon"):
                todo.append(a)
            continue
        if (not has_shots or repick or need_readme
                or (with_art and not (art.get("banner") and art.get("icon")))):
            todo.append(a)
    if args.top:
        ranked = sorted(apps, key=lambda a: -a["stars"])[: args.top]
        keep = {a["id"] for a in ranked}
        todo = [a for a in todo if a["id"] in keep]
        todo.sort(key=lambda a: -a["stars"])
    if args.sample:
        todo = sorted(todo, key=lambda a: -a["stars"])[: args.sample]
    if args.limit:
        todo = todo[: args.limit]

    print("待补 %d 个仓库%s" % (len(todo), "" if args.token else "（匿名 60 次/小时，全量请带 --token）"))

    patches = {}
    applied = set()
    ok = miss = fail = 0
    t0 = time.time()
    done = 0

    def flush():
        """每 10 个落一次盘。之前一整批跑完才写，进程被中断就白烧了几十次请求。"""
        if args.dry_run:            # 试跑不该写盘：批量跑满 10 个时这里会提前落盘
            return
        for aid, p in patches.items():
            if aid in applied:
                continue
            by_id[aid].setdefault("art", {}).update(p)
            applied.add(aid)
        save_json(CATALOG, doc)
        save_json(CACHE, cache)
    with ThreadPoolExecutor(max_workers=args.workers) as ex:
        futs = {}
        for a in todo:
            cached = cache.get(a["repo"])
            cached_patch = dict(cached.get("patch") or {}) if cached else {}
            # 缓存复用必须覆盖本轮的全部需求。之前为截图跑过的仓库，缓存 patch 里只有
            # shots；若直接重放会把本轮要补的横幅/图标短路掉（2026-12-06 批量跑时踩到：
            # 报告"11 个有图"实际只有 1 条变化、额度一点没耗）。缺口没被缓存覆盖就走 one()。
            art_now = a.get("art") or {}
            need_b = bool(with_art and not art_now.get("banner"))
            need_i = bool(with_art and not art_now.get("icon"))
            covers = (not need_b or "banner" in cached_patch) and (not need_i or "icon" in cached_patch)
            # 缓存里还没有 README 结果时不能走"直接复用"：那会把 --readme 变成空转
            if (cached and covers and not (args.refresh or args.force or a["id"] in repick_set)
                    and not (readme and "readme" not in cached)):
                p = cached_patch
                # 缓存里已有 README 结果：直接并进 patch，不用再请求
                rv = (cached.get("readme") or {}).get("shots")
                if readme and rv:
                    a_art = a.get("art") or {}
                    skip = {path_of_url(a_art.get("banner")), path_of_url(a_art.get("feature"))}
                    base = p.get("shots") or a_art.get("shots") or []
                    p["shots"] = merge_shots(
                        [RAW % (a["repo"], urllib.parse.quote(x)) for x in rv if x not in skip], base)
                if p:
                    patches[a["id"]] = p
                    ok += 1
                else:
                    miss += 1
                done += 1
                continue
            futs[ex.submit(one, a, lim, cache.get(a["repo"]), with_art,
                           args.force or (args.refresh and readme_only),
                           a["id"] in repick_set, readme, readme_only,
                           args.banner_from_feature, args.vector_icon)] = a
        for f in as_completed(futs):
            a = futs[f]
            try:
                aid, patch, rec = f.result()
                if rec is not None:
                    cache[a["repo"]] = rec          # worker 交回副本，主线程统一落盘
            except urllib.error.HTTPError as e:
                if e.code in (403, 429):
                    print("\n! 额度用尽或限流（%s），已取到 %d 个，加 --token 再来" % (e.code, done))
                    for x in futs:
                        x.cancel()
                    flush()
                    break
                if e.code == 404:      # 仓库没了 / 私有
                    cache[a["repo"]] = {"patch": {}, "ts": int(time.time())}
                    miss += 1
                    done += 1
                    continue
                fail += 1
                print("  ! %s: HTTP %s" % (a["repo"], e.code), file=sys.stderr)
                continue
            except Exception as e:      # 网络抖动：下次再说
                fail += 1
                print("  ! %s: %s" % (a["repo"], e), file=sys.stderr)
                continue
            done += 1
            if patch:
                patches[aid] = patch
                ok += 1
            else:
                miss += 1
            if done % 10 == 0:
                flush()
            if done % 25 == 0:
                print("  ... %d/%d  命中 %d  用时 %.0fs  剩余额度 %s" %
                      (done, len(todo), ok, time.time() - t0, lim.remaining))

    print("\n完成：%d 个仓库有图，%d 个没有可用截图，%d 个失败，用时 %.0fs" %
          (ok, miss, fail, time.time() - t0))
    for aid, p in list(patches.items())[:10]:
        print("  %-38s %s" % (aid, " · ".join("%s=%s" % (k, len(v) if isinstance(v, list) else v.rpartition("/")[2])
                                              for k, v in p.items())))

    if args.dry_run:
        print("\n--dry-run：不写文件")
        return
    flush()
    print("已写回 %s（%d 条）与缓存 %s" % (CATALOG, len(patches), CACHE))


if __name__ == "__main__":
    main()
