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
UA = "TVHub-Art/1.0 (+https://github.com)"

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
ICON_RANK = [
    (re.compile(r"fastlane/.*/images/icon\.(png|webp)$", re.I), 100),
    (re.compile(r"(^|/)(ic_launcher|app[-_]?icon|logo)\.(png|webp)$", re.I), 80),
    (re.compile(r"(^|/)icon\.(png|webp)$", re.I), 70),
]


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
    横屏不足 3 张时才用竖屏补齐（电视上竖图两侧全是留白，能少放就少放）。"""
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
        wide += rest[: MAX_SHOTS - len(wide)]
    return wide
    return out


def pick_banner(entries):
    best = None
    for e in entries:
        if not _usable(e):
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
        except (urllib.error.HTTPError, urllib.error.URLError) as e:
            if isinstance(e, urllib.error.HTTPError):
                raise                       # 403/404 重试没意义，交给上层判断
            last = e
        except (IncompleteRead, OSError) as e:
            last = e
        time.sleep(1)
    raise last if last else RuntimeError("tree fetch failed")


def one(app, lim, cache, with_art, force=False, repick=False):
    """返回 (id, patch) ；patch 里只有需要改的字段。"""
    # 人工补充过图的应用整条跳过：art/apps/<id>/ 里的图是提 APK 或手绘的，
    # 上游根本没有可抓的同款，自动流程再挑一次只会把它盖回一张糊图。
    if app.get("artSrc") == "overlay":
        return app["id"], None
    repo = app["repo"]
    art = app.get("art") or {}
    need_shots = force or repick or not art.get("shots")
    need_banner = with_art and not art.get("banner")
    need_icon = with_art and not art.get("icon")
    if not (need_shots or need_banner or need_icon):
        return app["id"], None

    sha, entries = fetch_tree(repo, lim)
    patch = {}
    if need_shots:
        dims = cache.setdefault(repo, {}).setdefault("dims", {})
        shots = pick_shots(entries, repo, dims)
        if shots or force:
            # force 时即便一张都没挑到也写空数组 —— 用来清掉之前挑错的截图
            patch["shots"] = [RAW % (repo, urllib.parse.quote(p)) for p in shots]
        if repick and patch.get("shots"):
            wide = [(dims.get(p) or [0, 0]) for p in shots]
            if not any(w and w[0] >= w[1] * 1.15 for w in wide):
                cache.setdefault(repo, {})["portrait_final"] = True   # 真没有横图，别再来重挑
    if need_banner:
        b = pick_banner(entries)
        if b:
            patch["banner"] = RAW % (repo, urllib.parse.quote(b))
    if need_icon:
        i = pick_icon(entries)
        if i:
            patch["icon"] = RAW % (repo, urllib.parse.quote(i))
    rec = cache.setdefault(repo, {})
    rec.update({"sha": sha, "patch": patch, "ts": int(time.time())})
    return app["id"], patch


def load_cache():
    try:
        with open(CACHE, encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError):
        return {}


def save_json(path, obj, indent=None):
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8", newline="") as f:
        json.dump(obj, f, ensure_ascii=False, separators=(",", ":") if indent is None else None,
                  indent=indent)
    os.replace(tmp, path)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--limit", type=int, default=0, help="最多处理多少个仓库（0 = 不限）")
    ap.add_argument("--sample", type=int, default=0, help="按星标取前 N 个做抽样自检")
    ap.add_argument("--top", type=int, default=0, help="只在星标前 N 名里补（重复跑幂等，适合定时任务）")
    ap.add_argument("--ids", nargs="*", default=None, help="只处理这些 id")
    ap.add_argument("--workers", type=int, default=4)
    ap.add_argument("--token", default=os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN") or "")
    ap.add_argument("--art", action="store_true", help="连空的 banner / icon 一起补")
    ap.add_argument("--shots-only", action="store_true", help="（默认行为）只补截图")
    ap.add_argument("--refresh", action="store_true", help="忽略缓存重新取树")
    ap.add_argument("--force", action="store_true", help="已有截图的也重挑（配合 --ids 修单个条目）")
    ap.add_argument("--repick-portrait", action="store_true",
                    help="把「全是竖图」的旧条目重新挑一次（按缓存里的宽高判断，不花请求）")
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()

    with_art = args.art and not args.shots_only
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
        if not has_shots or repick or (with_art and not (art.get("banner") and art.get("icon"))):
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
            if cached and not (args.refresh or args.force or a["id"] in repick_set):
                if cached.get("patch"):
                    patches[a["id"]] = cached["patch"]
                    ok += 1
                else:
                    miss += 1
                done += 1
                continue
            futs[ex.submit(one, a, lim, cache, with_art, args.force, a["id"] in repick_set)] = a
        for f in as_completed(futs):
            a = futs[f]
            try:
                aid, patch = f.result()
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
