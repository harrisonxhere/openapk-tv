# -*- coding: utf-8 -*-
"""抓取 catalog 里每个仓库的「最新 Release」，产出一份很小的更新索引。

    （catalog 数据更新后手动补一轮 due 的占位注释，见 2026-12-31；v1.1.23 发版后
    release 触发的 hot 与 README 同步抢 main 失败，再补一轮，见 2027-01-02。）

为什么不用下载 APK：
    判断「有没有新版」只需要 latest release 的 tag；versionCode / 签名要到真正安装时
    才需要，而那时 Android 自己会用本地已装的包做比对。所以一轮采集 **0 次 APK 下载**。

    唯一的例外是「一个 Release 挂了多个 APK」的条目：客户端按 ABI 挑不出正确的包，
    必须知道每个 APK 里的包名（见 annotate_apks）。这类包会下载一次并缓存进
    data/updates-state.json 的 `apkmeta` 段，之后同一个包不再重复下。

为什么默认走 REST 而不是 GraphQL：
    GraphQL 的额度按「节点数」计费，`releaseAssets(first: 40)` 一个仓库就要 40 点，
    50 个一包 = 2100 点，5000 点/小时只够查 119 个仓库 —— 2923 个要跑 24 小时，必然撞墙。
    REST 的 `releases/latest` 按「请求数」计费（5000/小时），一个仓库 1 次，
    而且一次就带回全部 assets，不需要第二次查询。2923 次 = 一小时额度的 58%，8 并发 2 分钟跑完。

为什么按「活跃度」分档（本文件的核心）：
    有的应用一周三版（LocalSend、Jellyfin），有的一年不动（2019 年的老工具）。
    统一每天查一遍等于给死人做体检 —— 2923 次请求里 90% 是白跑的。
    每档一个间隔，脚本自己学：
        首次按 catalog 的 date 估（近 30 天 → 1 天，一年以上 → 7 天）
        之后自适应：查到新版 → 立刻回到每天；连续没变 → 间隔翻倍，封顶 7 天
    这样「高频的勤查、低频的懒查」，最坏的发现延迟也只有 7 天，且不需要人工维护任何分类表。

发版后的自更新索引：release.yml 打完 tag 会 workflow_dispatch 一轮 hot，客户端「检查更新」
只读这里的 `self` 段。注意那一轮**可能与 release.yml 自己的 README 提交抢 push**
（v1.1.7 实测：12:13 那轮挂在「提交索引与调度状态」的 `git push` 上，索引 self 停在上一版）。
失败不影响已发出的 APK，但客户端会看不到新版 —— 要么等下一轮定时（hot 每 6 小时），
要么改本文件触发一次 push 轮（paths 只挂了这一个文件）。v1.1.9 又复现了一次
（12-16 17:13 那轮同样挂在 `git push`，17:05 的 README 提交先落地）；v1.1.10 第三次复现
（12-16 23:46 那轮撞上 51d8662 README 提交，改本行重新触发）；v1.1.11 第四次复现
（12-18 19:00 那轮撞上 89c2376 README 提交，改本行重新触发）；v1.1.12 第五次复现
（12-18 22:02 那轮撞上 764e63b README 提交，改本行重新触发）；v1.1.13 第六次复现
（12-19 01:21 那轮撞上 60c2fa3 README 提交，改本行重新触发）；v1.1.14 第七次复现
（12-19 10:30 那轮撞上 9a07f32 README 提交，改本行重新触发）；v1.1.15 第八次复现
（12-19 12:19 那轮撞上 133e2c4 README 提交，改本行重新触发）；v1.1.18 第九次复现
（12-25 13:04 那轮撞上 8ff1d91 README 提交，改本行重新触发）；v1.1.19 第十次复现
（12-25 15:42 那轮撞上 9bd26d7 README 提交，改本行重新触发）；v1.1.20 第十一次复现
（12-25 23:57 那轮撞上 37797df README 提交，改本行重新触发）；v1.1.21 第十二次复现
（12-26 10:45 那轮撞上 8c877af README 提交，改本行重新触发）。

但分层有个前提：due 轮得真的每天跑成一次。GitHub 的 schedule 在整点最容易被丢弃，
    所以 hot 轮还兼一道补漏 —— 逾期超过「自身间隔 + 1 天」的应用顺手查掉（见 is_stale）。
    补漏不引入新字段，判据完全由已有的 `l` / `iv` 推出来。

产出：
    data/updates/updates.json(.gz)   客户端拉的索引，只含「比内置 catalog 新」的条目
    data/updates-state.json          调度状态（每档的下次检查时间），需提交回仓库

用法：
    python tools/fetch_updates.py --dry-run              # 只统计，不写文件
    python tools/fetch_updates.py --tier due             # 每天：只查「到期」的
    python tools/fetch_updates.py --tier hot             # 每 6 小时：只查刚发过版的
    python tools/fetch_updates.py --tier all             # 全量（首次部署 / 修数据用）
    python tools/fetch_updates.py --rest --sample 20 --dry-run --anon
                                                        # 无 token 时抽样自检
"""
import argparse
import gzip
import hashlib
import json
import os
import re
import sys
import time
import urllib.error
import urllib.request
from concurrent.futures import ThreadPoolExecutor, as_completed
from datetime import datetime, timedelta, timezone

import apkmeta

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CATALOG = os.path.join(ROOT, "app", "src", "main", "assets", "catalog.json")
DEFAULT_OUT = os.path.join(ROOT, "data", "updates")
STATE = os.path.join(ROOT, "data", "updates-state.json")

# APK 元信息缓存：`name@size` → {pkg, ver, code}。随 state 一起提交回仓库，
# 所以同一个包只在第一次见到时下载一次，正常每天只有几个新增。
META = {}
META_MAX_BYTES = 150 * 1024 * 1024

GRAPHQL = "https://api.github.com/graphql"
REST = "https://api.github.com/repos/%s/releases/latest"
UA = "OpenAPK-Index/1.1 (+https://github.com)"

# 电视盒子的优先级：先 arm64，再 32 位 arm，最后才是 x86 / 通用包
ABI_ORDER = ["arm64-v8a", "armeabi-v7a", "armeabi", "x86_64", "x86", "any"]

# 间隔阶梯（天）。查到新版回落到 1，没变化逐级翻倍，封顶 MAX_IV。
# 上限 7 天是刻意选的：再长就会出现「应用发版一周后用户才知道」的投诉。
MAX_IV = 7
HOT_HOURS = 6          # hot 轮间隔：刚发过版的那几个，6 小时再看一眼
HOT_INITIAL_DAYS = 3   # 首次部署时，最近 3 天发过版的直接进热层
HOT_LIMIT = 400        # 单次 hot 轮上限。首次部署时 catalog 落后很多，
                       # 会有一大批同时判为「发现新版」而挤进热层，这里兜一下
SWEEP_LIMIT = 400      # 单次 hot 轮「补漏」上限，见 is_stale()

# 大屏变体：同一个仓库既发手机包、又发 TV / 车机包时，电视上要装的是后者。
# 两者的包名往往不同（如 BiliMusic：手机 app.bilimusic.mobile / 大屏 app.bilimusic.large），
# 只按 ABI 挑会拿到手机包 —— 用户点「更新」装出来的是另一个应用，预览图还是手机版布局。
# 判据只认名字里的分隔边界，避免 `activetv`、`smartviewtv` 这类词段误命中：
#   `android-tv` / `-tv` / `_tv` / `TV-` / `BitChordTV` / `large` / `LargeScreen` / `leanback`
# 词按小写匹配（`LargeScreen`、`ANDROID-TV` 都算），驼峰粘连的 `BitChordTV` 另用
# 大写一支兜住 —— 这一支不能开 ignorecase，否则 `activetv` 又会被算成大屏包。
TV_WORD = re.compile(r"large|leanback|android[-_ ]?tv|(?:^|[^a-z])tv(?:[^a-z]|$)")
TV_CAMEL = re.compile(r"TV(?![a-z])")


def is_tv_variant(name):
    n = name or ""
    return bool(TV_WORD.search(n.lower()) or TV_CAMEL.search(n))


def abi_of(name):
    n = name.lower()
    if "arm64" in n or "aarch64" in n or "v8a" in n:
        return "arm64-v8a"
    if "armeabi-v7a" in n or "armv7" in n or "-arm" in n or "arm32" in n:
        return "armeabi-v7a"
    if "x86_64" in n or "x64" in n:
        return "x86_64"
    if "x86" in n:
        return "x86"
    if "universal" in n or "all" in n:
        return "any"
    return "any"


# ---------------------------------------------------------------- 外部 APK 源（buildbot）
#
# 有的开源项目（libretro/RetroArch）根本不把 APK 挂到 GitHub Release 上，只发源码包，
# 真正的安装包在自建 buildbot 的目录列表里。对这类条目，catalog 用 `apkFeed` 记一个
# 带 `{v}` 占位符的目录 URL，这里直接以 buildbot 为版本源：先抓-stable 目录列出所有
# 版本号取最大，再抓该版本的 android 目录拿 APK 名/大小/日期，包名与 ABI 从 catalog 里
# 已有的同名 APK 继承（文件名跨版本稳定）。这样不需要下载 180MB 的 APK 去读 manifest，
# 也绕开了 `META_MAX_BYTES` 的限制。

H5AI_ROW = re.compile(
    r'<td class="fb-n"><a href="[^"]*/([^"/]+)">[^<]*</a></td>'
    r'<td class="fb-d">([^<]*)</td><td class="fb-s">([^<]*)</td>'
)
H5AI_VER = re.compile(r'href="[^"]*/([0-9][0-9.]*)/"')


def fetch_page(url):
    """抓一个可解析的目录页 HTML。失败返回 None，不抛 —— 一轮里一个源挂了不该拖垮全库。"""
    for attempt in (0, 1):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": UA})
            with urllib.request.urlopen(req, timeout=30) as r:
                return r.read().decode("utf-8", "replace")
        except Exception as e:
            if attempt:
                print("  ! apkFeed 抓取失败 %s: %s" % (url, e), file=sys.stderr)
        time.sleep(1)
    return None


def feed_latest(app):
    """apkFeed 条目的「最新 Release」，结构与 parse_release 一致，供 push() 复用。"""
    tmpl = app.get("apkFeed")
    if not tmpl or "{v}" not in tmpl:
        return None
    index = tmpl.split("{v}", 1)[0]
    page = fetch_page(index)
    if not page:
        return None
    vers = H5AI_VER.findall(page)
    if not vers:
        return None
    ver = max(vers, key=ver_key)
    dir_url = tmpl.replace("{v}", ver)
    if not dir_url.endswith("/"):
        dir_url += "/"
    page = fetch_page(dir_url)
    if not page:
        return None

    base = {a["name"]: a for a in app.get("apks", [])}
    apks, dates = [], []
    for name, day, size_text in H5AI_ROW.findall(page):
        if not name.lower().endswith(".apk"):
            continue
        ref = base.get(name) or {}
        size_match = re.search(r"([\d.]+)", size_text)
        size = int(float(size_match.group(1)) * 1024) if size_match else 0
        apks.append({
            "name": name,
            "abi": ref.get("abi") or abi_of(name),
            "url": dir_url + name,
            "size": size,
            "pkg": ref.get("pkg"),
            # ver / code 故意留空：版本由 tag 驱动。写死会让以后每版都停在 1.22.2。
            "ver": "",
            "code": 0,
            "sdk": ref.get("sdk") or 0,
        })
        if day.strip():
            dates.append(day.strip()[:10])
    if not apks:
        return None
    apks.sort(key=lambda x: ABI_ORDER.index(x["abi"]) if x["abi"] in ABI_ORDER else 99)
    return {"tag": ver, "date": max(dates) if dates else "", "pre": False, "apks": apks[:3]}


def ver_key(tag):
    """把 tag 拆成数字元组：v1.18.2 / 1.18.2-beta / release-1.18 → (1,18,2)。
    `+build` 这类构建元数据先丢掉，否则 v1.2.3+build5 会被判成比 v1.2.3 新。
    没有数字（nightly、latest）时返回空元组。"""
    if not tag:
        return ()
    s = str(tag).split("+")[0]
    nums = re.findall(r"\d+", s)
    if not nums:
        return ()
    return tuple(int(x) for x in nums[:4])


# 显式修订号 `rN`（alpha-r1125 / v1.1.0.r1241.e916647f.release / 13.7.1-r63）。
# `r0.6.5` 里的 r0 不是修订号（那是 release 0.6.5）：只有**位于开头且紧跟 `.数字`**
# 的才排除；`v1.1.0.r1251.239b4ebb.release` 这种缩写在版本后的 `.rN.<hex>`，
# hex 以数字开头（239b4ebb）也必须认，不能一刀切 `(?!\.\d)`。
_REV_RE = re.compile(r"(?<![a-z0-9])r(\d+)(?![0-9a-z])", re.I)
_REV_DOTTED_HEAD = re.compile(r"\.\d")


def _rev_match(tag):
    s = str(tag or "")
    for m in _REV_RE.finditer(s):
        if m.start() == 0 and _REV_DOTTED_HEAD.match(s, m.end()):
            continue
        return m
    return None


def rev_of(tag):
    """ tag 里显式的修订号 rN；没有返回 None。"""
    m = _rev_match(tag)
    return int(m.group(1)) if m else None


def rev_only(tag):
    """只有修订号、没有其他版本数字的老式 tag：alpha-r1125 / bridge-r1057 / R6。
    带日期或别处数字的（v7a-stable-20260706-r5）不算，仍按原来的数字段比。"""
    s = str(tag or "")
    m = _rev_match(s)
    if not m:
        return False
    rest = s[:m.start()] + s[m.end():]
    return not re.search(r"\d", rest)


def compare(remote, local):
    """返回 1 / 0 / -1（remote 比 local 新 / 一样 / 更旧），无法判断返回 None。

    只信数字：一边没有数字（nightly、latest、日期区间）时宁可不报，
    也不要用字符串比较硬猜——那会把「nightly」当成比 v1.2.1 新，天天提示更新。

    例外：项目把 tag 从「只有修订号」换成「版本号 + 修订号」后（myBV：
    alpha-r1125 → v1.1.0.r1241.e916647f.release），直接比数字元组会把
    (1,1,0,1241) < (1125) 误判成更旧。两边都带 rN、且有一边是老式修订号时按 rN 比。"""
    rk, lk = ver_key(remote), ver_key(local)
    if not rk or not lk:
        return None
    rr, lr = rev_of(remote), rev_of(local)
    if rr is not None and lr is not None and (rev_only(remote) or rev_only(local)):
        return (rr > lr) - (rr < lr)
    if rk > lk:
        return 1
    if rk < lk:
        return -1
    return 0


def pick_apks(assets, tag):
    """只留 .apk，按 ABI 优先级排序，最多 6 个。

    同一个 Release 里既有大屏包、也有手机包时，**先筛成大屏包再排 ABI** ——
    否则 arm64 电视一定会拿到手机包（ABI 优先级把手机包排在前面），
    客户端还会信它：`UpdateIndex.effective()` 直接用索引里的 apk 覆盖 catalog 的，
    结果「更新」装出另一个包名的应用。

    多 ABI 变体必须全部保留（SmartTube 同时发 arm64-v8a / armeabi-v7a / x86 /
    universal 四档）：索引要是只剩 x86，arm64 电视和 x86_64 模拟器都会判成
    「不支持」；先截断再去重会把 universal 兜底包挤掉，也一样。所以先去重再封顶，
    上限放到 6 档给不同 ABI 留余量。"""
    apks = []
    for a in assets or []:
        name = a.get("name") or ""
        if not name.lower().endswith(".apk"):
            continue
        apks.append(
            {
                "name": name,
                "abi": abi_of(name),
                "url": a.get("downloadUrl") or a.get("browser_download_url"),
                "size": a.get("size") or 0,
                # 资产摘要（REST 的 digest，形如 sha256:...）：只用于 apkmeta 缓存键，
                # 防同名同大小的连续两版撞缓存（看电视 v6.7.8 / v6.8.0 实测）
                "digest": a.get("digest") or "",
            }
        )
    tv = [a for a in apks if is_tv_variant(a["name"])]
    if tv:
        apks = tv
    apks.sort(key=lambda x: ABI_ORDER.index(x["abi"]) if x["abi"] in ABI_ORDER else 99)
    # 先去重再截断：annotate -> dedupe 后才能按 (包名, ABI) 识别同包的多 ABI 变体
    kept = dedupe_same_pkg(annotate_apks(apks), tag)
    return kept[:6]


def _ver_num(s):
    """版本号里的数字段（32.97 / 32.97s / v2.24-guard 都拿到 (32, 97) / (2, 24)）。"""
    return tuple(int(x) for x in re.findall(r"\d+", str(s or ""))[:4])


def tracks_updates(app):
    """这条应用是否参与更新索引调度。

    versionFromApk（PandaTv 等跨平台仓库）在索引里改走「只收本应用包名 APK + 真实
    manifest 版本注解」机制，新客户端读注解版本；catalog 上同时保留 skipUpdates，
    是为了让不认识 versionFromApk 的旧版 APK 继续跳过直查/索引，不至于重新拿 tag
    跟 TV 包版本比而回到「装完还提示更新」的死循环 (§122)。
    """
    return bool(app.get("versionFromApk")) or not app.get("skipUpdates")


def tag_version_detached(tag, version_name):
    """tag 数字段与 APK versionName 数字段对不上 → 客户端拿 tag 比会死循环。

    iptvnator：tag `v0.26.0` → (0,26,0)，TV shell 包 versionName 写死 `0.1.0` → (0,1,0)。
    客户端按 tag 比已装版本永远判「有更新」，装完 versionName 还是 0.1.0，再比还是 true。
    这类条目必须注解，让客户端走 apk.ver / apk.code 分支而不是 tag。
    """
    t, v = _ver_num(tag), _ver_num(version_name)
    return bool(t) and bool(v) and t != v


_API_RANGE_RE = re.compile(r"[-_.]api(\d{1,2})-(\d{1,2})(?=[-_.]|$)", re.I)


def api_range_of(name):
    """文件名里写死的 API 区间：`BT-v0.9.44-universal-api19-22.apk` → (19, 22)。

    上游把「给老系统单独编的包」直接标在文件名上，包名、ABI、tag 与主包完全相同，
    只有文件名标了区间（客户端 `apiRangeOf` / `sdkFits` 靠它排除不适用于本机的包）。
    索引端去重必须把不同区间分桶，否则体积更大的 api19-22 包会把现代系统用的
    universal 挤掉；反过来只留一个区间也不行 —— 老系统电视就装不上能兼容的包。
    """
    m = _API_RANGE_RE.search(str(name or ""))
    if not m:
        return None
    lo, hi = int(m.group(1)), int(m.group(2))
    return (lo, hi) if lo <= hi else None


def dedupe_same_pkg(apks, tag):
    """同一个「包名 + ABI + API 区间」只留一个 APK。

    Aerial tv 一个 Release 挂三个包：standard / guard 都是 `app.orchard.tv`，
    versionCode 也相同（180），只有 versionName 差个 `-guard` 后缀、体积差 145 字节。
    客户端按 ABI / 体积都挑不出来，只能靠「谁跟 tag 对得上」判断主包。

    官方说明：standard 是「Android 5.0+ 先装这个」，guard 只在 standard 装不上时用，
    lite 是 Android 4.x 专用（包名不同，不受这里影响）。所以保留 versionName 与
    tag 对得上的那个，其余丢掉 —— 留着只会让客户端有概率装错。

    但同一个包名的**不同 ABI** 是正常的多架构发布（SmartTube 的 arm64 / arm32 /
    x86 / universal 全是 `org.smarttube.stable`），必须分开保留，客户端按
    `chooseApk` 的 ABI 优先级挑；按包名单键分组会把四档合成一档，选了
    arm64 的电视拿到 x86 包就报「不支持」。

    文件名带 API 区间的老系统变体（BT 的 `universal-api19-22` 与 `universal`）同理
    必须分桶：两者同包名同 ABI，api19-22 包体积更大且 versionCode（60）反而比
    universal（59）大，按单键去重会只留老系统包，现代电视拿到的就是它。按区间
    分开后两个都保留，客户端按本机 SDK 选对应的那个。

    包名缺失（注解失败）的条目不动，避免把不相干的 APK 合成一组。
    """
    groups = {}
    for a in apks:
        pkg = a.get("pkg")
        if pkg:
            groups.setdefault(
                (pkg, a.get("abi") or "", api_range_of(a.get("name"))), []
            ).append(a)
    drop = set()
    for (pkg, abi, _api_range), group in groups.items():
        if len(group) < 2:
            continue

        def rank(x):
            n = (x.get("name") or "").lower()
            # 0 = 主包；1 = 配套 / 备用变体（guard / lite / remote-shortcut / remote-keys 等）
            # 配套变体往往和主包同包名、同版本、同体积，仅靠 ABI 和体积分不出来，
            # 顺序还会让 remote-shortcut 之类排到主包前面，所以显式降权。
            fallback = 1 if any(t in n for t in (
                "guard", "lite", "remote-shortcut", "remote-keys", "addon", "add-on", "companion"
            )) else 0
            # versionName 与 tag 数字段一致优先（`32.97` vs tag `32.97s` 算一致）
            same = 0 if (_ver_num(x.get("ver")) and _ver_num(x.get("ver")) == _ver_num(tag)) else 1
            return (fallback, same, -(x.get("size") or 0))

        best = sorted(group, key=rank)[0]
        for a in group:
            if a is not best:
                drop.add(id(a))
                print("  同包去重：丢弃 %s（%s, %s），保留 %s"
                      % (a["name"], a.get("ver") or "?", abi, best["name"]))
    return [a for a in apks if id(a) not in drop]


def meta_key(a):
    """APK 元信息缓存键：`name@size`，有资产摘要时再拼 `#摘要前 12 位`。

    只看 name@size 会撞车：同一个项目连续两版包体字节数完全一样时（看电视 v6.7.8
    → v6.8.0 的 leanback-arm64_v8a.apk 都是 94196524 字节、armeabi 都是 81138784），
    新包会命中旧包的 ver/code（6.7.8/678），索引写出 `tag=v6.8.0, ver=6.7.8`，
    电视端 `target()` 取 apk.ver 比已装 6.7.8 → 永远判「已是最新」。
    摘要变了就是新包；没有摘要（GraphQL / apkFeed / 老缓存）时退回 name@size。"""
    key = "%s@%s" % (a["name"], a.get("size") or 0)
    d = str(a.get("digest") or "").strip().lower()
    if d:
        if d.startswith("sha256:"):
            d = d[7:]
        key += "#" + d[:12]
    return key


def annotate_apks(apks, force=False):
    """给多包 Release 里的每个 APK 补上包名 / 版本号。

    为什么只在「一个 Release 挂了多个 APK」时才做：那种情况客户端没法靠 ABI 区分。
    Aerial TV v2.23 就是 guard(app.orchard.tv) / lite(app.orchard.tv.lite) / standard
    三个包全是 `abi: any`，`pickApk` 永远取第一个，给 lite 用户装 guard 包必然报
    `INSTALL_FAILED_INVALID_APK: specified package`，用户看到的就是「装完还提示可更新」。

    单 APK 的条目默认不补（省流量），但 push() 现在会在两种情况下 force=True：
      ① 版本号换了写法（修订号 → 版本号 + 修订号），老客户端按 tag 比不出新旧；
      ② tag 与 APK 真实 versionName 数字段脱节（tag_version_detached），
         客户端拿 tag 比写死的 versionName 会「装完还提示更新」死循环。
    带 `ver/code` 的条目会让客户端直接按 APK 的真实版本走，不再拿 tag 猜。
    """
    if len(apks) < 2 and not force:
        return apks
    # 缺缓存的先并发补（Range 只读 manifest），别在一个多包 Release 里串行等 4 档架构
    missing = {}
    for a in apks:
        key = meta_key(a)
        if key not in META and key not in missing:
            missing[key] = (a.get("url"), a.get("size") or 0)
    if missing:
        with ThreadPoolExecutor(max_workers=min(8, len(missing))) as ex:
            futs = {ex.submit(_download_meta, u, s): k for k, (u, s) in missing.items()}
            for f in as_completed(futs):
                try:
                    m = f.result()
                except Exception:
                    m = None
                if m and m.get("pkg"):
                    META[futs[f]] = m
    ok = fail = 0
    for a in apks:
        key = meta_key(a)
        meta = META.get(key)
        if not meta or not meta.get("pkg"):
            fail += 1
            continue
        a["pkg"] = meta["pkg"]
        a["ver"] = meta.get("ver") or ""
        a["code"] = meta.get("code") or 0
        # minSdk 决定这台机器能不能装：Aerial 的 lite 是 14（Android 4.x 专用），
        # standard 是 21。0 = 老缓存里没这个字段，客户端当「不知道」处理。
        a["sdk"] = meta.get("sdk") or 0
        ok += 1
    if ok or fail:
        print("  包名注解：%d 成功 / %d 失败" % (ok, fail))
    return apks


def _download_meta(url, size):
    """读出 APK 的 manifest：只发 4 次 Range 请求读 AndroidManifest.xml，不整包下载。

    多包 Release 常挂 4 档 ABI、每档 30–150MB，只为读 30KB manifest 就整包拉，
    一轮全量能传几十 GB；Range 路径固定 4 次小请求、总流量 < 200KB。
    历史全量重建实测：Range 失败 18/1627（1.1%），且全是非 Android 的 OpenWrt/Alpine
    `.apk`（同扩展名、非 ZIP 格式），整包下载也读不出 pkg —— 兜底只有流量没有收益。
    失败只打一行日志并返回 None，条目不带版本注解，客户端退回 tag 比较。
    """
    if not url or size > META_MAX_BYTES:
        return None
    try:
        meta = apkmeta.read_apk_remote(url, size)
        if meta.get("pkg"):
            return meta
        raise ValueError("manifest 里没有包名")
    except Exception as e:
        print("  ! 远程读 manifest 失败 %s: %s（不兜底下载，条目不带版本注解）"
              % (url.rsplit("/", 1)[-1], e), file=sys.stderr)
    return None


def parse_release(rel):
    if not rel:
        return None
    tag = rel.get("tagName") or rel.get("tag_name")
    if not tag:
        return None
    assets = rel.get("releaseAssets")
    if assets is None:
        assets = rel.get("assets")
    if isinstance(assets, dict):  # GraphQL 的连接对象
        assets = assets.get("nodes") or []
    return {
        "tag": tag,
        "date": (rel.get("publishedAt") or rel.get("published_at") or "")[:10],
        "pre": bool(rel.get("isPrerelease") or rel.get("prerelease")),
        "apks": pick_apks(assets, tag),
    }


# ---------------------------------------------------------------- 抓取


def rest_one(repo, token):
    """单个仓库的最新正式版。404 = 这个仓库没有发过 release（不是错误）。"""
    headers = {"User-Agent": UA, "Accept": "application/vnd.github+json"}
    if token:
        headers["Authorization"] = "bearer " + token
    req = urllib.request.Request(REST % repo, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            return parse_release(json.loads(r.read().decode()))
    except urllib.error.HTTPError as e:
        if e.code == 404:
            return None
        raise


def fetch_rest(apps, token, workers):
    """并发抓。返回 {id: release|None}；异常单独记，不污染判断。"""
    out, errors = {}, []
    with ThreadPoolExecutor(max_workers=workers) as ex:
        futs = {ex.submit(rest_one, a["repo"], token): a for a in apps}
        for i, f in enumerate(as_completed(futs), 1):
            a = futs[f]
            try:
                out[a["id"]] = f.result()
            except Exception as e:  # 网络/限流：跳过，下次再说
                errors.append("%s: %s" % (a["repo"], e))
            if i % 500 == 0:
                print("  ... %d/%d" % (i, len(apps)))
    if errors:
        print("  ! %d 个仓库抓取失败，样例：%s" % (len(errors), errors[:3]), file=sys.stderr)
    return out


def graphql_batch(batch, token):
    """GraphQL 备选路径。注意 first 必须小：每个仓库的成本 = 1 + 1 + first，
    所以 first: 6 时 50 个仓库一批约 400 点，5000 点/小时能跑 12 批（600 个仓库）。
    这就是为什么全量必须走 REST。"""
    parts = []
    for i, app in enumerate(batch):
        owner, _, name = app["repo"].partition("/")
        parts.append(
            'r%d: repository(owner: "%s", name: "%s") { '
            "latestRelease { tagName publishedAt isPrerelease "
            "releaseAssets(first: 6) { nodes { name size downloadUrl } } } }" % (i, owner, name)
        )
    body = json.dumps({"query": "query {\n%s\n}" % "\n".join(parts)}).encode()
    req = urllib.request.Request(
        GRAPHQL,
        data=body,
        headers={"Authorization": "bearer " + token, "User-Agent": UA, "Content-Type": "application/json"},
    )
    with urllib.request.urlopen(req, timeout=60) as r:
        data = json.loads(r.read().decode())
    if "errors" in data:
        msgs = "; ".join(e.get("message", "?") for e in data["errors"][:3])
        print("  ! graphql: %s" % msgs, file=sys.stderr)
    return data.get("data") or {}


# ---------------------------------------------------------------- 调度


def parse_day(s):
    try:
        return datetime.strptime(str(s)[:10], "%Y-%m-%d").date()
    except (ValueError, TypeError):
        return None


def parse_ts(s):
    if not s:
        return None
    for fmt in ("%Y-%m-%dT%H:%M:%SZ", "%Y-%m-%dT%H:%M", "%Y-%m-%d"):
        try:
            return datetime.strptime(s, fmt).replace(tzinfo=timezone.utc)
        except ValueError:
            continue
    return None


def now_ts():
    return datetime.now(timezone.utc).replace(microsecond=0)


def cap_for(last_change, today):
    """由「最近一次发现新版」的日期推导检查间隔上限（天）。

    为什么用滚动日期而不是 catalog 里的 date：catalog 是打包时的快照，一年不动；
    而 `s` 每次发现新版就会前移，所以一个沉寂两年的项目突然发版，
    下一轮它的上限就从 7 天变成 1 天 —— 自动跟上真实节奏，不用人工改任何表。

    为什么上限而不是间隔：自适应会翻倍退避，如果统一封顶 7 天，
    高频应用发版后三轮没动静也会掉到 7 天档，等于「所有应用一样慢」。
    """
    if not last_change:
        return MAX_IV
    age = (today - last_change).days
    if age <= 30:
        return 1    # 最近还在发版 → 每天
    if age <= 90:
        return 2
    if age <= 365:
        return 4
    return MAX_IV   # 一年以上没动 → 每周


def tag_hash(tag):
    """state 里只存 tag 的短哈希：判断「变没变」够用，2923 条能省 100KB。"""
    return hashlib.md5(str(tag).encode("utf-8")).hexdigest()[:6] if tag else ""


def load_state():
    if not os.path.exists(STATE):
        return {}
    try:
        with open(STATE, encoding="utf-8") as f:
            return (json.load(f) or {}).get("apps") or {}
    except Exception:
        return {}


def load_meta():
    """APK 元信息缓存（和调度状态同一个文件，不同段）。"""
    if not os.path.exists(STATE):
        return {}
    try:
        with open(STATE, encoding="utf-8") as f:
            return (json.load(f) or {}).get("apkmeta") or {}
    except Exception:
        return {}


def save_state(apps_state, meta=None):
    doc = {"schema": 1, "updated": now_ts().strftime("%Y-%m-%dT%H:%M:%SZ"), "apps": apps_state}
    if meta:
        doc["apkmeta"] = meta
    with open(STATE + ".tmp", "w", encoding="utf-8") as f:
        json.dump(doc, f, ensure_ascii=False, separators=(",", ":"), sort_keys=True)
    os.replace(STATE + ".tmp", STATE)


def is_due(st, iv, now, tier):
    if tier == "all":
        return True
    last = parse_ts(st.get("l"))
    if tier == "hot":
        # hot 轮只碰「刚发过版、进了热层」的那一小撮。用独立标记而不用 iv==1，
        # 是因为高频档（cap=1）有一千多个，6 小时一轮全查等于把全库查两遍。
        if not st.get("h"):
            return False
        if last is None:
            return True
        return (now - last).total_seconds() >= HOT_HOURS * 3600
    if last is None:
        return True
    return (now - last).total_seconds() >= iv * 86400


def is_stale(st, iv, now):
    """「补漏」判据：比自己的间隔又多逾期了一整天。

    正常节奏下 due 轮每天跑一遍，任何应用最晚在 iv 天内必被查到，这里永远为假。
    只有 due 轮整轮没跑成（GitHub 的 schedule 在整点最容易被丢弃，2026-12-01 就丢了一轮），
    才会攒出「逾期一个完整周期以上」的应用 —— 由 6 小时一次的 hot 轮顺手补掉，
    这样即使每日轮被吞两次，最坏延迟也从 48 小时压到 6 小时。

    不新增状态字段：判据完全由已有的 `l`（上次检查时间）和 `iv`（当前间隔）推出来，
    状态文件格式不用动，也就不存在「新老格式混跑」的问题。

    `l` 为空（从未查过）时返回 False：那种应用该由 due / all 轮统一扫，
    不该在首次部署时把几千个塞进 hot 轮。
    """
    last = parse_ts(st.get("l"))
    if last is None:
        return False
    return (now - last).total_seconds() >= (iv + 1) * 86400


def next_iv(iv, changed, cap):
    """有新版 → 立刻回到每天；没变 → 翻倍，但不超过这个应用自己的上限 cap。

    cap=1 的应用（近 30 天还在发版）永远是 1，不会被退避拖慢；
    cap=7 的应用（一年没动）最多一周一次。
    """
    if changed:
        return 1
    return max(1, min(iv * 2, cap))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=DEFAULT_OUT)
    ap.add_argument("--tier", choices=["due", "hot", "all"], default="due",
                    help="due=每日轮（所有到期的） hot=每 6 小时轮（刚发过版的） all=全量")
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--graphql", action="store_true", help="改用 GraphQL（默认 REST）")
    ap.add_argument("--rest", action="store_true", help="兼容旧参数：默认就是 REST")
    ap.add_argument("--sample", type=int, default=0, help="只取均匀抽样的 N 个仓库")
    ap.add_argument("--anon", action="store_true", help="匿名调用（仅抽样自检用，60 次/小时）")
    ap.add_argument("--workers", type=int, default=8)
    ap.add_argument("--limit", type=int, default=0, help="索引最多保留多少条（保护性上限）")
    ap.add_argument("--ids", default="", help="只查这些 id（逗号分隔），修单条数据时用")
    ap.add_argument("--self", default=os.environ.get("GITHUB_REPOSITORY", ""),
                    help="自身仓库 owner/repo，写进索引供客户端自更新；默认取 GITHUB_REPOSITORY")
    ap.add_argument("--token", default=os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN") or "")
    args = ap.parse_args()

    token = "" if args.anon else args.token
    if args.graphql and not token:
        sys.exit("GraphQL 必须认证；无 token 请用 --rest --sample 20 --dry-run --anon")

    with open(CATALOG, encoding="utf-8") as f:
        catalog = json.load(f)
    all_apps = catalog["apps"]
    print("catalog: %s, %d 个应用" % (catalog.get("generated", "?"), len(all_apps)))

    apps = all_apps
    # 跨平台仓库的 Release tag 可能与 TV APK 版本脱节（PandaTv：tag v1.2.19 / TV 包 1.12）。
    # 这种条目若按 tag 当版本进索引，用户装完 TV 包仍会被判「落后于 v1.2.19」，下载下来
    # 还是同一个包，于是永远提示更新。catalog 里标了 skipUpdates 的只保留快照，不参与
    # 更新索引调度；标 versionFromApk 的（如 PandaTv）则进索引，但只收本应用包名的 APK
    # 并按真实 versionName/versionCode 注解（见 push），客户端不再拿 tag 当版本。
    apps = [a for a in apps if tracks_updates(a)]
    if args.ids:
        want = {x.strip() for x in args.ids.split(",") if x.strip()}
        apps = [a for a in apps if a["id"] in want]
        print("限定 id: %d 个" % len(apps))
    if args.sample:
        step = max(1, len(apps) // args.sample)
        apps = apps[::step][: args.sample]
        print("抽样: %d 个（每 %d 个取 1 个）" % (len(apps), step))

    # 抽样自检不读状态：避免把「抽了 20 个」的结论写进去污染真实间隔
    state = {} if args.sample else load_state()
    if not args.sample:
        META.update(load_meta())
    today = now_ts().date()
    now = now_ts()

    # 1. 算出每个应用的「间隔上限 cap」和「当前间隔 iv」
    iv_of, cap_of, s_of, picked = {}, {}, {}, []
    sweep = []
    hot_n = 0
    for a in apps:
        st = dict(state.get(a["id"]) or {})
        # s = 最近一次「发现新版」的日期；没有记录就退回 catalog 的打包日期
        s = parse_day(st.get("s")) or parse_day(a.get("date"))
        cap = cap_for(s, today)
        iv = int(st.get("iv") or 0) or cap
        iv = max(1, min(iv, cap))
        if "h" not in st:  # 首次：最近发过版的先进热层
            st["h"] = bool(s and (today - s).days <= HOT_INITIAL_DAYS)
        if st["h"]:
            hot_n += 1
        iv_of[a["id"]] = iv
        cap_of[a["id"]] = cap
        s_of[a["id"]] = s
        if is_due(st, iv, now, args.tier):
            picked.append(a)
        elif args.tier == "hot" and is_stale(st, iv, now):
            sweep.append(a)

    buckets = {}
    for a in apps:
        cap = cap_of[a["id"]]
        buckets[cap] = buckets.get(cap, 0) + 1
    print("间隔上限分布（天:数量）: %s；热层 %d 个" % (
        "  ".join("%d:%d" % (k, buckets[k]) for k in sorted(buckets)), hot_n))

    # 热层本体先按上限截断，补漏的那批单独排队，别被这次截断挤掉
    if args.tier == "hot" and len(picked) > HOT_LIMIT:
        # 首次部署或 catalog 落后太多时，会有一大批同时进热层，按「最近发版的」优先
        picked.sort(key=lambda a: s_of[a["id"]] or today, reverse=True)
        print("  热层 %d 个超过上限，本轮只查最近的 %d 个" % (len(picked), HOT_LIMIT))
        picked = picked[:HOT_LIMIT]

    if args.tier == "hot" and sweep:
        if len(sweep) > SWEEP_LIMIT:
            # 按「最久没查」优先：补漏批次一旦超量，先救拖得最久的
            sweep.sort(key=lambda a: parse_ts((state.get(a["id"]) or {}).get("l")) or now)
            print("  补漏 %d 个超过上限，本轮只查最久没查的 %d 个" % (len(sweep), SWEEP_LIMIT))
            sweep = sweep[:SWEEP_LIMIT]
        print("  补漏 %d 个：逾期已超过一个完整周期（due 轮多半没跑成）" % len(sweep))
        picked = picked + sweep

    print("本轮 tier=%s 需检查 %d 个（其余未到期，跳过）" % (args.tier, len(picked)))

    # 匿名 REST 只有 60 次/小时：几十个仓库以上硬跑，只会抓一小撮再逐个整包下载 APK，
    # 看起来像「跑不完」还把更新时间耗光（2026-12-16 本地重建踩过：29 分钟只跑 263 行）。
    # CI 永远带 token；手动全量/大批量请先 export GITHUB_TOKEN。
    if not token and not args.sample and len(picked) > 30:
        sys.exit(
            "拒绝匿名跑大批量：本轮需检查 %d 个仓库，但未配置 GITHUB_TOKEN。\n"
            "匿名只能 60 次/小时，请设置 GITHUB_TOKEN 后重跑（或加 --sample N 自检）。" % len(picked)
        )

    if not picked:
        print("本轮无到期应用")
        # 索引主体不动，但 self 仍要刷新：自更新不该被调度节流拖住
        if args.self and not args.sample:
            refresh_self(args, token)
        return

    # 2. 抓
    stats = dict(total=len(picked), no_release=0, newer=0, same=0, older=0, no_apk=0, pre=0, odd=0, failed=0)
    entries = {}
    checked_ts = now.strftime("%Y-%m-%dT%H:%M:%SZ")
    new_state = dict(state)

    # apkFeed 条目（官方 APK 在自建 buildbot、GitHub Release 只有源码）不从 GitHub 抓，
    # 单独走 buildbot 目录页。其余照旧。两类合并进同一个 results，后面的判定逻辑不用分叉。
    rest_apps = [a for a in picked if not a.get("apkFeed")]
    feed_apps = [a for a in picked if a.get("apkFeed")]
    if args.graphql:
        batches = [rest_apps[i : i + 50] for i in range(0, len(rest_apps), 50)]
        results = {}
        for bi, batch in enumerate(batches, 1):
            data = graphql_batch(batch, token)
            for i, a in enumerate(batch):
                results[a["id"]] = parse_release((data.get("r%d" % i) or {}).get("latestRelease"))
            print("  批次 %d/%d" % (bi, len(batches)))
            time.sleep(0.2)
    else:
        results = fetch_rest(rest_apps, token, args.workers)
    if feed_apps:
        print("  apkFeed 条目 %d 个（走 buildbot 目录，不走 GitHub API）" % len(feed_apps))
        for a in feed_apps:
            try:
                results[a["id"]] = feed_latest(a)
            except Exception as e:
                print("  ! apkFeed %s 抓取异常: %s" % (a["id"], e), file=sys.stderr)
                results[a["id"]] = None

    # 3. 判定 + 更新间隔
    for a in picked:
        if a["id"] not in results:      # 抓取失败：不动间隔，下轮重试
            stats["failed"] += 1
            continue
        rel = results[a["id"]]
        st = dict(state.get(a["id"]) or {})
        prev_seen = st.get("t") or tag_hash(a.get("version"))
        if rel is None:
            stats["no_release"] += 1
            changed = False
        else:
            if rel["pre"]:
                stats["pre"] += 1
            push(a, rel, entries, stats)
            changed = tag_hash(rel["tag"]) != prev_seen
        iv = iv_of[a["id"]]
        cap = cap_of[a["id"]]
        s = s_of[a["id"]]
        if changed:
            iv, hot = 1, True       # 刚发现新版 → 进热层，6 小时后再看一眼；活跃度同时前移
            s = today
        else:
            iv = next_iv(iv, False, cap)
            # hot 轮里查完没变化就退出热层：发版后 6 小时内没再发，说明这次是普通节奏
            hot = False if args.tier == "hot" else bool(st.get("h"))
        new_state[a["id"]] = {
            "iv": iv, "l": checked_ts, "h": hot,
            "t": tag_hash(rel["tag"]) if rel is not None else st.get("t", ""),
            "s": s.isoformat() if s else "",
        }

    # 3.4 清掉「已经不在 catalog 里」的状态条目。
    # 目录每次换快照都可能删掉/改名一些仓库，但状态文件从来没删过，已经攒了 216 条孤儿
    # （3799 条状态对 3583 个应用，约 12KB）。它们不会产生请求 —— 挑人的循环走的是 catalog ——
    # 但会让「逾期统计」一类的排查全是噪音：这次查「谁逾期了」的 175 条全是孤儿。
    known_ids = {a["id"] for a in all_apps}
    orphans = [k for k in new_state if k not in known_ids]
    if orphans:
        for k in orphans:
            del new_state[k]
        print("  清理已下架应用的调度状态 %d 条" % len(orphans))

    # 3.5 沿用上一份索引里「本轮没查」的条目。
    # 每轮只查到期 / 热层的一部分应用，若只写本轮结果，没轮到的应用会从索引里消失，
    # 客户端和网页就会退回 catalog 快照里的旧版本（例：SmartTube 32.80s 被 32.71s 覆盖）。
    picked_ids = {a["id"] for a in picked}
    by_id = {a["id"]: a for a in all_apps}
    prev_plain = os.path.join(args.out, "updates.json")
    carried = 0
    # 抽样自检是隔离的（state 也不读），就别把真实索引掺进来
    if not args.sample and os.path.exists(prev_plain):
        try:
            with open(prev_plain, encoding="utf-8") as f:
                prev_apps = (json.load(f) or {}).get("apps") or {}
        except Exception as e:
            print("  ! 读取上一份索引失败，本轮只写新结果：%s" % e, file=sys.stderr)
            prev_apps = {}
        for aid, e in prev_apps.items():
            app = by_id.get(aid)
            if aid in picked_ids or app is None or aid in entries:
                continue
            if (compare(e.get("tag"), app.get("version")) or 0) > 0:
                entries[aid] = e
                carried += 1
    print("  沿用上一份索引 %d 条" % carried)

    if args.limit and len(entries) > args.limit:
        keep = sorted(entries.items(), key=lambda kv: kv[1]["date"], reverse=True)[: args.limit]
        entries = dict(keep)

    print("\n统计：")
    for k in ("total", "newer", "same", "older", "no_release", "no_apk", "pre", "odd", "failed"):
        print("  %-11s %d" % (k, stats[k]))
    print("  索引条数    %d" % len(entries))
    hot_next = sum(1 for a in picked if (new_state.get(a["id"]) or {}).get("h"))
    print("  本轮后热层  %d 个（下次 hot 轮会查）" % hot_next)

    if args.dry_run:
        print("\n--dry-run：不写文件")
        for k, v in list(entries.items())[:5]:
            print("  样例 %-42s %s -> %s" % (k, v.get("from", ""), v["tag"]))
        return

    os.makedirs(args.out, exist_ok=True)

    # 自身也要进索引：客户端只读这一个文件，自更新就不用再打一次 api.github.com。
    # 抽样自检时跳过，免得把 --sample 的结果当成真实发布状态。
    self_rel = fetch_self(args.self, token) if (args.self and not args.sample) else None

    doc = {
        "schema": 1,
        "generated": checked_ts,
        "catalog": catalog.get("generated", ""),
        "stats": stats,
        "apps": entries,
    }
    if self_rel:
        doc["self"] = self_rel
    write_index(args.out, doc)
    if not args.sample:
        save_state(new_state, META)


def fetch_self(repo, token):
    """抓自身仓库的最新 Release（供客户端自更新）。任何失败都只返回 None，
    不影响索引主体 —— 自更新是锦上添花，不能拖垮每日抓取。"""
    if not repo:
        return None
    try:
        rel = rest_one(repo, token)
    except Exception as e:
        print("  ! self: 抓取 %s 失败（客户端这轮看不到自更新）：%s" % (repo, e), file=sys.stderr)
        return None
    if not rel:
        print("  ! self: %s 还没有发布过 release" % repo, file=sys.stderr)
        return None
    apks = rel.get("apks") or []
    if not apks:
        print("  ! self: %s 的 release 没有 .apk 附件" % repo, file=sys.stderr)
        return None
    # 自己的包只有一个，取体积最大的（体积 = 不含 ABI 拆分的全量包）
    best = max(apks, key=lambda x: x.get("size") or 0)
    print("\nself: %s → %s (%s, %.1f MB)" % (
        repo, rel["tag"], best["name"], (best.get("size") or 0) / 1048576))
    return {"repo": repo, "tag": rel["tag"], "date": rel["date"], "apk": best}


def validate_entries(apps):
    """写出前的结构自检：宁可让 CI 报错，也别把会显示「不支持」的坏索引发布出去。

    - 每条至少一个 APK，name/url/abi 不能缺
    - 同一条里不能有重复的 (pkg, abi, API 区间)：说明多 ABI 变体被错误合并/覆盖了。
      带 API 区间的老系统变体（BT 的 `universal-api19-22` 与 `universal`）同包同 ABI
      但面向不同系统版本，和 dedupe_same_pkg 一样必须分桶，不能算重复。
    """
    problems = []
    for aid, e in (apps or {}).items():
        apks = e.get("apks") or []
        if not apks:
            problems.append("%s: 没有 apk" % aid)
            continue
        seen = set()
        for a in apks:
            for k in ("name", "url", "abi"):
                if not a.get(k):
                    problems.append("%s: apk 缺字段 %s（%s）" % (aid, k, a.get("name") or "?"))
            pkg = a.get("pkg")
            if pkg:
                key = (pkg, a.get("abi"), api_range_of(a.get("name")))
                if key in seen:
                    problems.append("%s: 重复的 (pkg, abi, api)=%s" % (aid, key))
                seen.add(key)
    if problems:
        raise ValueError(
            "索引自检失败（%d 处）：\n  %s" % (len(problems), "\n  ".join(problems[:20]))
        )


def write_index(out, doc):
    os.makedirs(out, exist_ok=True)
    validate_entries(doc.get("apps") or {})
    raw = json.dumps(doc, ensure_ascii=False, separators=(",", ":")).encode()
    plain = os.path.join(out, "updates.json")
    gz = plain + ".gz"
    with open(plain, "wb") as f:
        f.write(raw)
    with open(gz, "wb") as f:  # mtime=0：内容不变时 gz 字节也稳定，diff 才有意义
        with gzip.GzipFile(fileobj=f, mode="wb", mtime=0) as g:
            g.write(raw)
    print("\n写出 %s (%.1f KB) 与 .gz (%.1f KB)" % (plain, len(raw) / 1024, os.path.getsize(gz) / 1024))


def refresh_self(args, token):
    """本轮没有到期应用时，只把 self 段刷一遍。
    self 和调度无关：如果跟着 due 轮一起被跳过，客户端要等到「某个应用到期」
    才能看到 OpenAPK TV 的新版本，可能拖上一整天。"""
    plain = os.path.join(args.out, "updates.json")
    if not os.path.exists(plain):
        return
    try:
        with open(plain, encoding="utf-8") as f:
            doc = json.load(f)
    except Exception as e:
        print("  ! 现有索引读不出来，跳过 self 刷新：%s" % e, file=sys.stderr)
        return
    rel = fetch_self(args.self, token)
    if rel is None:
        return
    if doc.get("self") == rel:
        print("  self 无变化：%s" % rel["tag"])
        return
    doc["self"] = rel
    doc["generated"] = now_ts().strftime("%Y-%m-%dT%H:%M:%SZ")
    write_index(args.out, doc)


def drop_subpackage_apks(apks, app_pkg, aliases=()):
    """丢掉同包名下的配套附加包（herald 的 remote-keys 是 co.tbrkr.herald.remote）。

    这类附加包包名以主包名为前缀，但功能是独立插件（远程按键 / 无障碍辅助）。
    更新索引里它们不该当主包，否则客户端和网站下载按钮会把它排在最前面。
    只在同一 Release 里确实有主包（包名与 catalog 一致）时才剔除，避免
    F-Droid 构建包名差异（obtainium：catalog 是 .fdroid、APK 是主包名）被误删。
    """
    if not app_pkg:
        return apks
    main = {app_pkg, *(aliases or ())}
    if not any(a.get("pkg") in main for a in apks):
        return apks
    kept = []
    for a in apks:
        pkg = a.get("pkg")
        if pkg and pkg not in main and pkg.startswith(app_pkg + "."):
            print("  配套附加包剔除：丢弃 %s（%s）" % (a["name"], pkg))
            continue
        kept.append(a)
    return kept


def keep_main_pkg_apks(apks, app_pkg, aliases=(), strict=False):
    """跨平台 Release 只保留本应用包名的 APK（PandaTv 同一 Release 挂手机 / TV / iOS…）。

    用于标了 `versionFromApk` 的条目：客户端只认带 pkg/ver 的注解版本，直接把别的端
    的包写进索引，按 ABI 挑就会把手机包当 TV 更新。同条里已有确认命中的包时，注解
    失败的 APK 也一并丢掉：留着客户端按 ABI / 体积仍可能选中它。

    一个都没命中时两种口径（`strict`）：
      - False（默认，历史口径）：原样返回，兼容 F-Droid 构建等包名差异，避免把整条清空；
      - True（`versionFromApk` 用）：返回空，表示这个 Release 没有本端的包（只发了
        手机/桌面包，或 TV 包 manifest 没读出来）。对齐 openshelf 的 tv_release 口径：
        没有 TV 包时宁可不写，绝不把手机包顶上来当更新；索引里上一轮的旧条目会沿用。
    """
    if not app_pkg:
        return apks
    main = {app_pkg, *(aliases or ())}
    matched = [a for a in apks if a.get("pkg") in main]
    if not matched:
        if strict:
            for a in apks:
                print("  无本应用包命中：丢弃 %s（%s）" % (a["name"], a.get("pkg") or "?"))
            return []
        return apks
    for a in apks:
        if a.get("pkg") not in main:
            print("  非本应用包剔除：丢弃 %s（%s），保留包名 %s"
                  % (a["name"], a.get("pkg") or "?", app_pkg))
    return matched


def push(app, rel, entries, stats):
    if not rel["apks"]:
        stats["no_apk"] += 1
        return
    cmp = compare(rel["tag"], app.get("version"))
    if cmp is None:
        stats["odd"] += 1
        return
    if cmp <= 0:
        stats["same" if cmp == 0 else "older"] += 1
        return
    stats["newer"] += 1
    apks = rel["apks"]
    # 单 APK 也要注解的两种情况：
    #   ① 老客户端不认修订号（alpha-r1125 vs v1.1.0.r1241）；
    #   ② tag 与 APK 真实 versionName 数字段脱节（iptvnator: v0.26.0 vs 0.1.0），
    #      拿 tag 比写死的 versionName 会无限提示更新。
    #   ③ 目录标了 versionFromApk（PandaTv：跨平台仓库 tag 跟桌面主包走，TV 包在附件里）：
    #      版本以 APK 自己的 versionName / versionCode 为准，强制注解后才进索引。
    # 带 pkg/ver/code 的条目会绕过 tag 比较直接拿 APK 真实版本来比。
    if app.get("versionFromApk") or (
        len(apks) == 1 and (
            rev_only(rel["tag"])
            or rev_only(app.get("version"))
            or tag_version_detached(rel["tag"], app.get("versionName"))
        )
    ):
        apks = annotate_apks(apks, force=True)
    if app.get("versionFromApk"):
        apks = keep_main_pkg_apks(apks, app.get("package"), app.get("pkgAliases") or (), strict=True)
        if not apks:
            # 本 Release 没挂本应用包名的包（只发手机/桌面包，或 TV 包 manifest 读不出）：
            # 整条跳过，不拿别的端包顶上来（对齐 openshelf tv_release：没有 TV 包宁可不报）。
            # 上一轮写进索引的旧条目由「沿用上轮」保留，等下一个带本包的 Release 再更新。
            print("  ! %s 标了 versionFromApk 但本 Release 无包名 %s 的 APK，本轮跳过"
                  % (app.get("id"), app.get("package")), file=sys.stderr)
            stats["odd"] += 1
            return
        if not any(a.get("pkg") and a.get("ver") for a in apks):
            # 命中包名但拿不到版本（manifest 里缺 versionName）也别写 tag 版本条目：
            # 客户端只认 apk.ver，写出去只会是条无用的 tag 记录，等下一轮重试注解。
            print("  ! %s 标了 versionFromApk 但没有带版本的 APK 注解，本轮跳过"
                  % app.get("id"), file=sys.stderr)
            stats["odd"] += 1
            return
    apks = drop_subpackage_apks(apks, app.get("package"), app.get("pkgAliases") or ())
    entries[app["id"]] = {
        "tag": rel["tag"],
        "date": rel["date"],
        "from": app.get("version") or "",
        "apks": apks,
    }


if __name__ == "__main__":
    main()
