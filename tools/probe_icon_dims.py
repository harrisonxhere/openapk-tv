#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""探测 catalog 里 art.icon 的真实宽高，找出矩形（非 1:1）图标。

只读图片头 2KB（Range: 0-2047），不下载整图；raw.githubusercontent 走本地代理
（OPENAPK_RAW_PROXY，默认 http://127.0.0.1:10808），自托管 art.openapktv.com 走直连。

结果写 .tmp/icon-dims/results.jsonl（每行一条），断点续跑（按 id 去重，保留最后一次）。

用法：
    python tools/probe_icon_dims.py                 # 探测全部未缓存的 icon
    python tools/probe_icon_dims.py --workers 16
    python tools/probe_icon_dims.py --url <单条>     # 只测一个 URL
"""
import argparse
import concurrent.futures as cf
import json
import os
import pathlib
import re
import struct
import sys
import time
import urllib.error
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parent.parent
CATALOG = ROOT / "app/src/main/assets/catalog.json"
CACHE = ROOT / "data/art-cache.json"
OUT = ROOT / ".tmp/icon-dims/results.jsonl"
PROXY = os.environ.get("OPENAPK_RAW_PROXY", "http://127.0.0.1:10808")

UA = "OpenAPK-Index/1.1 (dims probe; +https://openapktv.com)"

RAW_RE = re.compile(r"raw\.githubusercontent\.com/[^/]+/[^/]+/[^/]+/(.+)$")
ART_RE = re.compile(r"(?:https://art\.openapktv\.com/|openapktv\.com/art/)(.+)$")


def dims_from_head(b):
    if b[:8] == b"\x89PNG\r\n\x1a\n":
        w, h = struct.unpack(">II", b[16:24]); return w, h
    if b[:2] == b"\xff\xd8":
        i = 2
        while i + 9 < len(b):
            if b[i] != 0xff:
                i += 1
                continue
            m = b[i + 1]; i += 2
            if m in (0xd8, 0xd9) or 0xd0 <= m <= 0xd7:
                continue
            if i + 2 > len(b): break
            ln = struct.unpack(">H", b[i:i + 2])[0]
            if m in (0xc0, 0xc1, 0xc2, 0xc3, 0xc5, 0xc6, 0xc7, 0xc9, 0xca, 0xcb):
                if i + 7 <= len(b):
                    h, w = struct.unpack(">HH", b[i + 3:i + 7])
                    return w, h
            i += ln
    if b[:4] == b"RIFF" and b[8:12] == b"WEBP":
        kind = b[12:16]
        if kind == b"VP8X":
            return int.from_bytes(b[24:27], "little") + 1, int.from_bytes(b[27:30], "little") + 1
        if kind == b"VP8 " and len(b) >= 30:
            w, h = struct.unpack("<HH", b[26:30]); return w & 0x3fff, h & 0x3fff
        if kind == b"VP8L" and len(b) >= 25:
            bits = int.from_bytes(b[21:25], "little")
            return (bits & 0x3fff) + 1, ((bits >> 14) & 0x3fff) + 1
    return None


def cached_dims(app, cache):
    u = app.get("art", {}).get("icon") or ""
    d = cache.get(app.get("repo", ""), {}).get("dims", {})
    m = RAW_RE.search(u)
    if m:
        p = urllib_parse_unquote(m.group(1))
        for k in (p, p + "#meta"):
            wh = d.get(k)
            if valid(wh): return wh
    return None


def urllib_parse_unquote(s):
    import urllib.parse
    return urllib.parse.unquote(s)


def valid(wh):
    return (isinstance(wh, (list, tuple)) and len(wh) >= 2
            and all(isinstance(x, int) and x > 0 for x in wh[:2]))


def fetch_head(url):
    """返回图片头 bytes，优先 Range 2KB，失败则退化到普通 GET 前 64KB。"""
    last = None
    for rng in (True, False):
        try:
            req = urllib.request.Request(url, headers={
                "User-Agent": UA,
                "Range": "bytes=0-2047",
                "Accept-Encoding": "identity",
            } if rng else {"User-Agent": UA, "Accept-Encoding": "identity"})
            handlers = []
            if "raw.githubusercontent.com" in url and PROXY:
                handlers.append(urllib.request.ProxyHandler({"http": PROXY, "https": PROXY}))
            else:
                handlers.append(urllib.request.ProxyHandler({}))
            handlers.append(urllib.request.HTTPSHandler(context=__import__("ssl")._create_unverified_context()))
            op = urllib.request.build_opener(*handlers)
            with op.open(req, timeout=30) as r:
                data = r.read(65536 if not rng else 4096)
            if data: return data
        except urllib.error.HTTPError as e:
            last = "HTTP %s" % e.code
        except Exception as e:
            last = str(e)[:120]
    raise RuntimeError(last or "empty")


def probe(app):
    u = app.get("art", {}).get("icon") or ""
    row = {"id": app["id"], "name": app.get("name", ""), "repo": app.get("repo", ""),
           "icon_url": u, "has_banner": bool(app.get("art", {}).get("banner"))}
    try:
        data = fetch_head(u)
        wh = dims_from_head(data)
        if wh:
            row["dims"] = list(wh)
            row["status"] = "ok"
        else:
            row["status"] = "undecodable"
            row["head"] = repr(data[:32])
    except Exception as e:
        row["status"] = "error"
        row["reason"] = str(e)[:160]
    return row


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--workers", type=int, default=12)
    ap.add_argument("--url", help="只探测这一个 URL")
    ap.add_argument("--ids", help="逗号分隔的 id，只探测这些")
    args = ap.parse_args()

    if args.url:
        data = fetch_head(args.url)
        print("dims", dims_from_head(data), "head", repr(data[:32]))
        return

    apps = json.loads(CATALOG.read_text(encoding="utf-8"))["apps"]
    cache = json.loads(CACHE.read_text(encoding="utf-8"))
    targets = [a for a in apps if (a.get("art") or {}).get("icon")]

    done = {}
    if OUT.exists():
        for line in OUT.read_text(encoding="utf-8").splitlines():
            try:
                r = json.loads(line); done[r["id"]] = r
            except Exception: pass

    if args.ids:
        want = {x.strip() for x in args.ids.split(",") if x.strip()}
        targets = [a for a in targets if a["id"] in want]
    else:
        # 已知尺寸（缓存 + 自托管本地）的直接写入，不联网
        art_dir = ROOT / "data/art"
        for a in targets:
            if a["id"] in done: continue
            wh = cached_dims(a, cache)
            if not wh:
                m = ART_RE.search(a["art"]["icon"] or "")
                if m:
                    f = art_dir / urllib_parse_unquote(m.group(1))
                    if f.exists():
                        try:
                            from PIL import Image
                            with Image.open(f) as im: wh = list(im.size)
                        except Exception: pass
            if valid(wh):
                done[a["id"]] = {"id": a["id"], "name": a.get("name", ""), "repo": a.get("repo", ""),
                                 "icon_url": a["art"]["icon"],
                                 "has_banner": bool(a.get("art", {}).get("banner")),
                                 "dims": list(wh), "status": "ok", "src": "cache"}
        targets = [a for a in targets if a["id"] not in done]

    OUT.parent.mkdir(parents=True, exist_ok=True)
    total = len(targets)
    print("待探测 %d 个，已有 %d 个" % (total, len(done)), flush=True)
    t0 = time.time()
    n = 0
    with OUT.open("a", encoding="utf-8") as fout:
        with cf.ThreadPoolExecutor(max_workers=args.workers) as ex:
            futs = {ex.submit(probe, a): a for a in targets}
            for fut in cf.as_completed(futs):
                try:
                    row = fut.result()
                except Exception as e:
                    a = futs[fut]; row = {"id": a["id"], "status": "error", "reason": str(e)[:160]}
                fout.write(json.dumps(row, ensure_ascii=False) + "\n"); fout.flush()
                n += 1
                if n % 100 == 0:
                    print("  %d/%d (%.0fs)" % (n, total, time.time() - t0), flush=True)
    print("完成 %d 个，用时 %.0fs" % (n, time.time() - t0))


if __name__ == "__main__":
    main()
