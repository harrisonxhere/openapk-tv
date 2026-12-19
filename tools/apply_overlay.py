# -*- coding: utf-8 -*-
"""把人工补充的图（art/apps/<id>/）写进 catalog.json 的 `art`。

为什么要有这个脚本：
    `fetch_art.py` 只能从上游仓库里"找"图，找不到就没有 —— BT 这种仓库只放了
    几张截图，banner / icon 在 APK 里，上游根本没有可抓的文件。
    这类缺口只能人工补：从 APK 里提、或者自己画一张。

    取图口径（2026-12-19 用户定）：仓库里已有的横幅 / 图标 / 截图一律直接引用仓库 raw 地址，
    不要复制进这里；本目录只放仓库里没有、由我们补的图（用户发来的截图、APK 提取、自渲染）。
    补出来的图必须有地方放，而且不能每加一个应用就手改一遍 JSON。

做法（约定优于配置）：
    openapk-tv/art/apps/<app-id>/banner.png      16:9 横图，电视首页/详情页主图
    openapk-tv/art/apps/<app-id>/icon.png        方图，列表小图标
    openapk-tv/art/apps/<app-id>/feature.png     可选，详情页大图
    openapk-tv/art/apps/<app-id>/shot-1.jpg      可选，截图，按文件名自然序

    文件名决定字段，目录名决定应用。放好图跑一次脚本即可，不用改代码。

写回规则：
    - 只覆盖该目录里真实存在的字段，没放图就保持上游抓到的值
    - 条目标记 `artSrc: "overlay"`，`fetch_art.py` 见到这个标记会整条跳过，
      避免定时任务用自动挑选的结果盖掉人工图
    - 目录被删掉时（配合 --prune）撤销标记并清空 art，交回给自动流程

用法：
    python tools/apply_overlay.py                # 应用并写回 catalog.json
    python tools/apply_overlay.py --check        # 只体检，不写文件
    python tools/apply_overlay.py --prune        # 顺带撤销已删目录的应用
"""
import argparse
import io
import json
import os
import re
import struct
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CATALOG = os.path.join(ROOT, "app", "src", "main", "assets", "catalog.json")
ART_DIR = os.path.join(ROOT, "art", "apps")

REPO = "harrisonxhere/openapk-tv"
BRANCH = "main"
# 人工补图存 R2 bucket openapk-art，公开地址 https://art.openapktv.com/apps/<id>/<file>（见 tools/r2_art.py）
BASE = "https://art.openapktv.com/apps"

IMG_EXT = (".png", ".jpg", ".jpeg", ".webp")

# 字段 → 文件名正则（不含扩展名）
FIELD_RULES = [
    ("banner", re.compile(r"^banner$", re.I)),
    ("icon", re.compile(r"^icon$", re.I)),
    ("feature", re.compile(r"^feature$", re.I)),
]
SHOT_RULE = re.compile(r"^shot[-_ ]?\d*$", re.I)

# 体积上限：单张超过这个数说明尺寸没压过，电视端加载会拖慢详情页
MAX_BYTES = 600 * 1024


def natkey(s):
    return [(0, int(t)) if t.isdigit() else (1, t.lower()) for t in re.split(r"(\d+)", s) if t]


def img_size(path):
    """只读文件头拿宽高，不依赖 Pillow。"""
    with open(path, "rb") as f:
        head = f.read(32)
    if head[:8] == b"\x89PNG\r\n\x1a\n" and len(head) >= 24:
        return struct.unpack(">II", head[16:24])
    if head[:4] == b"RIFF" and head[8:12] == b"WEBP" and len(head) >= 30:
        chunk = head[12:16]
        if chunk == b"VP8X":
            return int.from_bytes(head[24:27], "little") + 1, int.from_bytes(head[27:30], "little") + 1
        if chunk == b"VP8 ":
            return (int.from_bytes(head[26:28], "little") & 0x3FFF,
                    int.from_bytes(head[28:30], "little") & 0x3FFF)
        if chunk == b"VP8L" and len(head) >= 25:
            bits = int.from_bytes(head[21:25], "little")
            return (bits & 0x3FFF) + 1, ((bits >> 14) & 0x3FFF) + 1
    if head[:2] == b"\xff\xd8":
        with open(path, "rb") as f:
            data = f.read(65536)
        i = 2
        while i + 9 < len(data):
            if data[i] != 0xFF:
                i += 1
                continue
            m = data[i + 1]
            if m in (0xD8, 0xD9) or 0xD0 <= m <= 0xD7:
                i += 2
                continue
            seg = struct.unpack(">H", data[i + 2:i + 4])[0]
            if 0xC0 <= m <= 0xCF and m not in (0xC4, 0xC8, 0xCC):
                h, w = struct.unpack(">HH", data[i + 5:i + 9])
                return w, h
            i += 2 + seg
    return None


def scan():
    """返回 {app_id: {"banner": url, "icon": url, "feature": url, "shots": [url]}}"""
    found = {}
    warns = []
    if not os.path.isdir(ART_DIR):
        return found, warns

    for app_id in sorted(os.listdir(ART_DIR)):
        d = os.path.join(ART_DIR, app_id)
        if not os.path.isdir(d) or app_id.startswith("."):
            continue
        fields, shots, used = {}, [], []

        for name in sorted(os.listdir(d), key=natkey):
            stem, ext = os.path.splitext(name)
            if ext.lower() not in IMG_EXT:
                continue
            path = os.path.join(d, name)
            size = os.path.getsize(path)
            dims = img_size(path)
            if size > MAX_BYTES:
                warns.append("%s/%s 有 %d KB，超过 %d KB 上限" % (app_id, name, size // 1024, MAX_BYTES // 1024))

            url = "%s/%s/%s" % (BASE, app_id, name)
            matched = False
            for field, rx in FIELD_RULES:
                if rx.match(stem):
                    if field in fields:
                        warns.append("%s 有多个 %s，用 %s" % (app_id, field, name))
                        continue
                    fields[field] = url
                    matched = True
                    used.append(name)
                    break
            if matched:
                if dims:
                    w, h = dims
                    if field == "banner" and not (1.6 <= w / h <= 2.0):
                        warns.append("%s/%s 比例 %.2f，电视横幅建议 16:9" % (app_id, name, w / h))
                    if field == "icon" and abs(w / h - 1) > 0.05:
                        warns.append("%s/%s 不是方图（%dx%d）" % (app_id, name, w, h))
                continue
            if SHOT_RULE.match(stem):
                shots.append((name, url))
                used.append(name)
            else:
                warns.append("%s/%s 文件名不认识（应为 banner / icon / feature / shot-N）" % (app_id, name))

        if used:
            entry = dict(fields)
            if shots:
                entry["shots"] = [u for _, u in shots]
            found[app_id] = entry
    return found, warns


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true", help="只体检，不写文件")
    ap.add_argument("--prune", action="store_true", help="撤销已删除目录的应用")
    args = ap.parse_args()

    with io.open(CATALOG, encoding="utf-8") as f:
        doc = json.load(f)
    apps = doc["apps"]
    by_id = {a["id"]: a for a in apps}

    found, warns = scan()

    for aid in found:
        if aid not in by_id:
            warns.append("art/apps/%s 不是已知应用 id（先把它加进 catalog）" % aid)

    changed = 0
    for aid, entry in sorted(found.items()):
        a = by_id.get(aid)
        if a is None:
            continue
        art = a.setdefault("art", {})
        before = json.dumps(art, sort_keys=True, ensure_ascii=False)
        for k, v in entry.items():
            art[k] = v
        a["artSrc"] = "overlay"
        after = json.dumps(art, sort_keys=True, ensure_ascii=False)
        if before != after or a.get("artSrc") != "overlay":
            changed += 1
            fields = " ".join("%s(%d)" % (k, len(v)) if isinstance(v, list) else k for k, v in entry.items())
            print("  %-36s %s" % (aid, fields))

    if args.prune:
        for a in apps:
            if a.get("artSrc") == "overlay" and a["id"] not in found:
                a.pop("artSrc", None)
                a["art"] = {}
                changed += 1
                print("  %-36s 目录已删除，撤销 overlay" % a["id"])

    print("\n补充 %d 个应用，%d 处变更%s" % (len(found), changed, "（--check 未写文件）" if args.check else ""))
    for w in warns:
        print("  ! " + w, file=sys.stderr)

    if args.check:
        return 0 if not warns else 1

    if changed:
        tmp = CATALOG + ".tmp"
        with io.open(tmp, "w", encoding="utf-8", newline="") as f:
            json.dump(doc, f, ensure_ascii=False, separators=(",", ":"))
        os.replace(tmp, CATALOG)
        print("已写回 %s" % CATALOG)

    # 人工图同步到 R2：新文件不上传的话 /art/apps/... 会 404
    try:
        import r2_art
        files = r2_art.all_local_files()
        files = [f for f in files if f.startswith("art/apps/")]
        if files:
            ok, fail = r2_art.upload_many(files, workers=4)
            print("R2 同步 art/apps：成功 %d，失败 %d" % (len(ok), len(fail)))
            if fail:
                for rel, err in fail[:5]:
                    print("  ! %s: %s" % (rel, err), file=sys.stderr)
                return 1
    except Exception as e:
        print("  ! R2 上传失败：%s（手动执行 python tools/r2_art.py --all）" % e, file=sys.stderr)

    return 0


if __name__ == "__main__":
    sys.exit(main())
