# -*- coding: utf-8 -*-
"""拉取网站的「多语言简介」快照，产出 data/updates/summaries.json(.gz)。

数据从哪来：
    openapk-web 的 GET /api/summaries-export（读 D1 的 app_summary，human > project > ai 取用）。
    电视端**不直连 D1**，只读这里产出的静态文件，所以简介链路和版本链路是两条独立的通道：
        版本索引 updates.json      每天变  → 每次冷启动 + 每 6 小时拉
        简介快照 summaries.json    几个月变 → 同一个 release，独立 ETag

为什么单独一个文件、不塞进 updates.json：
    updates.json 现在 287KB / gz 51KB，每台设备每次都要拉；简介约 2900 条、改一句措辞
    就让整份版本索引重下，属于用高频通道驮低频数据。分开后简介文件变更才下载，
    其余时间 304 直接结束，版本索引一个字节都不用动。

失败怎么办：
    静默跳过（打印一行警告，退出码仍是 0）。简介是锦上添花，不能拖垮每天的版本抓取；
    客户端拿不到新快照就继续用本地缓存 / 内置的 note。

用法：
    python tools/fetch_summaries.py --dry-run
    python tools/fetch_summaries.py --out data/updates
    SUMMARIES_URL=http://localhost:5173/api/summaries-export python tools/fetch_summaries.py
"""
import argparse
import gzip
import json
import os
import sys
import time
import urllib.error
import urllib.request
from datetime import datetime, timezone

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEFAULT_OUT = os.path.join(ROOT, "data", "updates")
DEFAULT_URL = "https://openapktv.com/api/summaries-export"
UA = "OpenAPK-Summaries/1.0 (+https://github.com)"

# 一句话简介的合理上限（中文 ≤ 30 字、英文 ≤ 90 字符）。超过这个数说明导出侧写坏了，
# 宁可整份丢弃，也不要把脏数据发到几千台电视上。
MAX_LEN = 400

# 与网站 openapk-web/app/lib/locales.ts 的 12 种语言一致；服务端导出接口用的是同一份清单。
# 顺序固定：写进快照的字段顺序会参与 revision 之外的字节稳定性，别随手重排。
LOCALES = ("zh", "en", "zh-TW", "es", "pt", "ru", "id", "hi", "de", "fr", "ja", "ko", "it")


def now_iso():
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def fetch(url, etag):
    req = urllib.request.Request(url, headers={
        "User-Agent": UA,
        "Accept": "application/json",
    })
    if etag:
        req.add_header("If-None-Match", etag)
    with urllib.request.urlopen(req, timeout=30) as r:
        return r.status, r.read(), r.headers.get("ETag", "")


def sanitize(apps):
    """只留 LOCALES 里的非空字符串，顺手挡掉长度异常的条目。返回 {id: {loc?: text}}"""
    out = {}
    dropped = 0
    for aid, v in (apps or {}).items():
        if not isinstance(aid, str) or not aid or "/" in aid or len(aid) > 120:
            dropped += 1
            continue
        if not isinstance(v, dict):
            dropped += 1
            continue
        one = {}
        for loc in LOCALES:
            t = v.get(loc)
            if isinstance(t, str):
                t = t.strip()
                if t and len(t) <= MAX_LEN:
                    one[loc] = t
        if one:
            out[aid] = one
        else:
            dropped += 1
    return out, dropped


def diff_stats(old, new):
    added = sum(1 for k in new if k not in old)
    changed = sum(1 for k in new if k in old and old[k] != new[k])
    removed = sum(1 for k in old if k not in new)
    return added, changed, removed


def write_atomic(path, raw):
    tmp = path + ".tmp"
    with open(tmp, "wb") as f:
        f.write(raw)
    os.replace(tmp, path)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--url", default=os.environ.get("SUMMARIES_URL", DEFAULT_URL))
    ap.add_argument("--out", default=DEFAULT_OUT)
    ap.add_argument("--dry-run", action="store_true", help="只看统计，不写文件")
    args = ap.parse_args()

    plain = os.path.join(args.out, "summaries.json")
    gz = plain + ".gz"

    old_apps, old_rev = {}, ""
    if os.path.exists(plain):
        try:
            with open(plain, encoding="utf-8") as f:
                doc = json.load(f) or {}
            old_apps = doc.get("apps") or {}
            old_rev = doc.get("revision") or ""
        except Exception as e:
            print("  ! 本地旧快照读不出来，按空处理：%s" % e, file=sys.stderr)

    # 带上一份的 ETag：内容没变时服务端直接 304，连传输都省了。
    # 失败重试一次：网站刚部署完的几十秒里，边缘节点可能还在回旧版本 / 502。
    status, body, etag, last = None, None, "", None
    for attempt in (1, 2):
        try:
            status, body, etag = fetch(args.url, '"%s"' % old_rev if old_rev else "")
            last = None
            break
        except urllib.error.HTTPError as e:
            if e.code == 304:
                print("简介快照无变化（304，revision=%s）" % old_rev)
                return
            last = "HTTP %s" % e.code
            if e.code < 500:
                break
        except Exception as e:
            last = str(e)
        if attempt == 1:
            print("  · 第 1 次拉取失败（%s），10 秒后重试" % last, file=sys.stderr)
            time.sleep(10)
    if last is not None or status is None:
        print("  ! 拉取简介失败（%s），本轮跳过：%s" % (last, args.url), file=sys.stderr)
        return

    if status not in (200, 201):
        print("  ! 拉取简介失败（HTTP %s），本轮跳过" % status, file=sys.stderr)
        return

    try:
        doc = json.loads(body.decode("utf-8"))
        apps, dropped = sanitize(doc.get("apps"))
        revision = str(doc.get("revision") or "").strip()
    except Exception as e:
        print("  ! 简介快照解析失败，本轮跳过：%s" % e, file=sys.stderr)
        return

    if len(apps) < 100:
        # 全库 3500+ 款，正常覆盖率不该低于三位数；低于这个数多半是接口查错了库
        print("  ! 简介条数异常（%d 条），本轮跳过" % len(apps), file=sys.stderr)
        return

    cov = " ".join("%s %d" % (loc, sum(1 for v in apps.values() if v.get(loc))) for loc in LOCALES)
    added, changed, removed = diff_stats(old_apps, apps)
    print("简介：%d 条（%s，丢弃 %d）" % (len(apps), cov, dropped))
    print("  相比上一份：新增 %d / 修改 %d / 消失 %d" % (added, changed, removed))

    if not revision:
        # 服务端没给 revision 就自己算一份，保证客户端的 ETag 仍然稳定
        import hashlib
        revision = hashlib.sha256(json.dumps(
            apps, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode()).hexdigest()[:12]
        print("  · 服务端未给 revision，本地按内容算了 %s" % revision)

    if not added and not changed and not removed and revision == old_rev:
        print("  内容与上一份一致，不重写文件")
        return

    if args.dry_run:
        print("--dry-run：不写文件")
        return

    doc = {
        "schema": 1,
        "revision": revision,
        "generated": doc.get("generated") or now_iso(),
        "apps": dict(sorted(apps.items())),
    }
    raw = json.dumps(doc, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    os.makedirs(args.out, exist_ok=True)
    write_atomic(plain, raw)
    with open(gz + ".tmp", "wb") as f:
        with gzip.GzipFile(fileobj=f, mode="wb", mtime=0) as g:  # mtime=0：内容不变则字节稳定
            g.write(raw)
    os.replace(gz + ".tmp", gz)
    print("写出 %s (%.1f KB) 与 .gz (%.1f KB)" % (
        plain, len(raw) / 1024, os.path.getsize(gz) / 1024))
    print("客户端 ETag = \"%s\"" % revision)


if __name__ == "__main__":
    main()
