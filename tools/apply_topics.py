"""把人工编辑的应用专题（data/topics.json）写进 catalog.json 的根级 `topics`。

为什么要单独一个源文件：
  专题是「人挑的六个应用 + 一句话理由」，和抓取流水线产出的仓库数据是两拨东西。
  放在 data/topics.json 里可以单独 review、单独 diff，不会混进几万行 app 字段里。

为什么写进 catalog.json 而不是 APK 资产：
  远程目录（catalog.json.gz）每几小时刷新一次，客户端拉到的快照里就带着专题，
  改一期专题不用发 APK。App 级的 `topics` 是 GitHub 仓库标签，和这里不是一回事：
  根级 `topics` = 人工专题，app 内 `topics` = 仓库标签。

用法：
    python tools/apply_topics.py              # 校验并写入两份 catalog.json
    python tools/apply_topics.py --check      # 只校验，不写
"""

from __future__ import annotations

import argparse
import io
import json
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "data", "topics.json")
CATALOGS = [
    os.path.join(ROOT, "app", "src", "main", "assets", "catalog.json"),
    os.path.join(os.path.dirname(ROOT), "openapk-web", "data", "catalog.json"),
]

LOCALES = ["zh", "zh-TW", "en", "es", "pt", "ru", "id", "hi", "de", "fr", "ja", "ko", "it"]


def load(path):
    with io.open(path, encoding="utf-8") as f:
        return json.load(f)


def dump(path, doc):
    tmp = path + ".tmp"
    with io.open(tmp, "w", encoding="utf-8", newline="") as f:
        json.dump(doc, f, ensure_ascii=False, separators=(",", ":"))
    os.replace(tmp, path)


def check(doc, topics):
    """返回 (errors, warnings)。错误阻断写入，警告只提示。"""
    errors, warnings = [], []
    apps = {a["id"]: a for a in doc.get("apps", [])}
    seen = set()
    for t in topics:
        tid = t.get("id", "")
        if not tid:
            errors.append("专题缺 id")
            continue
        if tid in seen:
            errors.append("专题 id 重复：%s" % tid)
        seen.add(tid)
        for key in ("name", "blurb"):
            missing = [l for l in LOCALES if not str(t.get(key, {}).get(l, "")).strip()]
            if missing:
                warnings.append("%s.%s 缺语言：%s" % (tid, key, ",".join(missing)))
        ids = [x.get("id") for x in t.get("apps", [])]
        if not ids:
            errors.append("%s 没有应用" % tid)
        if len(set(ids)) != len(ids):
            errors.append("%s 应用 id 重复" % tid)
        for x in t.get("apps", []):
            aid = x.get("id")
            a = apps.get(aid)
            if a is None:
                errors.append("%s 引用了目录里不存在的应用：%s" % (tid, aid))
                continue
            if a.get("archived"):
                warnings.append("%s 引用了已归档应用：%s" % (tid, aid))
            if not (a.get("art") or {}).get("banner"):
                warnings.append("%s 引用的应用没有横幅：%s" % (tid, aid))
            missing = [l for l in LOCALES if not str((x.get("why") or {}).get(l, "")).strip()]
            if missing:
                warnings.append("%s/%s 的 why 缺语言：%s" % (tid, aid, ",".join(missing)))
    return errors, warnings


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true", help="只校验，不写回")
    args = ap.parse_args()

    src = load(SRC)
    topics = src.get("topics") or []
    if not topics:
        print("data/topics.json 里没有专题", file=sys.stderr)
        return 1

    failed = False
    for path in CATALOGS:
        if not os.path.isfile(path):
            print("跳过（不存在）：%s" % path, file=sys.stderr)
            continue
        doc = load(path)
        errors, warnings = check(doc, topics)
        rel = os.path.relpath(path, os.path.dirname(ROOT))
        print("%s  专题 %d 个" % (rel, len(topics)))
        for w in warnings:
            print("  ! %s" % w)
        for e in errors:
            print("  x %s" % e, file=sys.stderr)
        if errors:
            failed = True
            continue
        if args.check:
            print("  校验通过（未写入）")
            continue
        doc["topics"] = topics
        dump(path, doc)
        print("  已写入根级 topics")

    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
