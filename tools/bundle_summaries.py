# -*- coding: utf-8 -*-
"""把网站 D1 里的中文简介落成 APK 内置的一份快照：app/src/main/assets/summaries-zh.json。

为什么要内置一层（M2）：
    网络快照（summaries.json.gz）解决的是「联网过一次之后」；从没连过网的电视，
    详情页只能显示 catalog 里的英文 note。内置这一份把那个洞补上，代价约 90KB。

为什么落到独立资产、而不是塞进 catalog.json：
    塞进 catalog 要动 3,583 条的解析路径、`BinCache.FORMAT` 得 +1（旧缓存会读错），
    而且每次发版往 git 里多一个 4.3MB 的 blob。独立文件只有 90KB，客户端惰性读，
    坏了删掉也不影响主流程。

为什么入库而不是 CI 现场生成：
    APK 里有什么，源码树里就有什么，能 git blame 到「这句简介是哪来的」，
    网站挂了也照样能发版。代价是数据会滞后——但滞后无害：联网后网络快照会整份覆盖。

用法：
    python tools/bundle_summaries.py            # 拉生产接口并写入
    python tools/bundle_summaries.py --dry-run  # 只看会改多少
"""
import argparse
import json
import os
import sys
import urllib.error

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from fetch_summaries import DEFAULT_URL, ROOT, fetch, now_iso, sanitize  # noqa: E402

OUT = os.path.join(ROOT, "app", "src", "main", "assets", "summaries-zh.json")


def read_old():
    if not os.path.exists(OUT):
        return {}, ""
    try:
        with open(OUT, encoding="utf-8") as f:
            doc = json.load(f) or {}
        return doc.get("apps") or {}, doc.get("revision") or ""
    except Exception as e:
        print("  ! 旧的 assets 快照读不出来，按空处理：%s" % e, file=sys.stderr)
        return {}, ""


def render(revision, generated, apps):
    """一个应用一行：这样 git diff 能看出「哪几条简介变了」，而不是一坨 94KB 的单行"""
    lines = [
        "{",
        '  "schema": 1,',
        '  "revision": %s,' % json.dumps(revision, ensure_ascii=False),
        '  "generated": %s,' % json.dumps(generated, ensure_ascii=False),
        '  "apps": {',
    ]
    items = sorted(apps.items())
    for i, (aid, text) in enumerate(items):
        comma = "," if i < len(items) - 1 else ""
        lines.append("    %s: %s%s" % (
            json.dumps(aid, ensure_ascii=False),
            json.dumps(text, ensure_ascii=False),
            comma))
    lines.append("  }")
    lines.append("}")
    return ("\n".join(lines) + "\n").encode("utf-8")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--url", default=os.environ.get("SUMMARIES_URL", DEFAULT_URL))
    ap.add_argument("--out", default=OUT)
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()

    old_apps, old_rev = read_old()

    try:
        status, body, _ = fetch(args.url, '"%s"' % old_rev if old_rev else "")
    except urllib.error.HTTPError as e:
        # 304 是「内置的这份已经是最新」——正常收工，不是失败。
        # （fetch() 直接把 urlopen 抛的 HTTPError 漏出来，这里不接就会被当成错误退出 1）
        if e.code == 304:
            print("内置快照已是最新（304，revision=%s），不重写" % old_rev)
            return 0
        print("  ! 拉取失败（HTTP %s）" % e.code, file=sys.stderr)
        return 1
    except Exception as e:
        print("  ! 拉取失败：%s" % e, file=sys.stderr)
        return 1
    if status not in (200, 201):
        print("  ! 拉取失败（HTTP %s）" % status, file=sys.stderr)
        return 1

    try:
        doc = json.loads(body.decode("utf-8"))
        apps, dropped = sanitize(doc.get("apps"))
        revision = str(doc.get("revision") or "").strip()
    except Exception as e:
        print("  ! 解析失败：%s" % e, file=sys.stderr)
        return 1

    zh = {aid: v["zh"] for aid, v in apps.items() if v.get("zh")}
    if len(zh) < 100:
        print("  ! 中文简介只有 %d 条，明显不对，拒绝写入" % len(zh), file=sys.stderr)
        return 1

    changed = [k for k in zh if old_apps.get(k) != zh[k]]
    gone = [k for k in old_apps if k not in zh]
    print("中文简介 %d 条（丢弃 %d）· 相比上一份：新增/修改 %d，消失 %d"
          % (len(zh), dropped, len(changed), len(gone)))

    if not changed and not gone and revision == old_rev:
        print("  与内置的一致，不重写")
        return 0
    if args.dry_run:
        for k in changed[:10]:
            print("  ~ %s" % k)
        print("--dry-run：不写文件")
        return 0

    raw = render(revision, doc.get("generated") or now_iso(), zh)
    os.makedirs(os.path.dirname(args.out), exist_ok=True)
    tmp = args.out + ".tmp"
    with open(tmp, "wb") as f:
        f.write(raw)
    os.replace(tmp, args.out)
    print("写出 %s (%.1f KB)，内置 revision=%s" % (args.out, len(raw) / 1024, revision))
    for k in changed[:5]:
        print("  ~ %s: %s" % (k, zh[k][:40]))
    return 0


if __name__ == "__main__":
    sys.exit(main())
