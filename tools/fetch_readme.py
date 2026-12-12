#!/usr/bin/env python3
"""抓仓库 README 首段，给「简介是占位句」的条目补上下文。

上游很多仓库没写 GitHub About，catalog 里的 note 就成了
"Open-source Android TV app." 这类默认值，机翻出来是废话。
这里直接读 raw README，抽出第一段能当描述用的话，供人工写简介。

用法：
    python tools/fetch_readme.py --tsv ../summary-zh-work.tsv --out ../.readme.tsv
    OPENAPK_RAW_PROXY=http://127.0.0.1:10808 python tools/fetch_readme.py ...

输出 TSV：id, repo, status, excerpt
status: ok / empty / 404
"""
from __future__ import annotations

import argparse
import csv
import io
import re
import sys
import threading
import urllib.request
from concurrent.futures import ThreadPoolExecutor, as_completed

UA = "Mozilla/5.0 (compatible; openapk-readme/1.0)"
NAMES = ("README.md", "readme.md", "README.rst", "README", "README.markdown",
         "README.txt", "docs/README.md")

_cjk = re.compile(r"[\u4e00-\u9fff]")
_latin = re.compile(r"[A-Za-z]")
_badge = re.compile(r"\[!\[|!\[|^\s*<img|^\s*<p align|^\s*<div|^\s*<h[1-6]|^\s*</")
_html = re.compile(r"<[^>]+>")
_md_img = re.compile(r"!\[[^\]]*\]\([^)]*\)")
_md_link = re.compile(r"\[([^\]]*)\]\([^)]*\)")


def _openers():
    ops = []
    alt = (__import__("os").environ.get("OPENAPK_RAW_PROXY") or "").strip()
    if alt:
        ops.append(urllib.request.build_opener(
            urllib.request.ProxyHandler({"http": alt, "https": alt})))
    ops.append(urllib.request.build_opener())
    ops.append(urllib.request.build_opener(urllib.request.ProxyHandler({})))
    return ops


def get(url: str, timeout: int = 25) -> bytes | None:
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    last = None
    for op in _openers():
        try:
            with op.open(req, timeout=timeout) as r:
                return r.read(200_000)
        except Exception as e:  # noqa: BLE001
            last = e
            if "404" in str(e):
                return None
    if last:
        return None
    return None


def clean(md: str) -> list[str]:
    """把 markdown 切成可读段落，去掉徽章 / 代码 / 图片 / 表格。"""
    md = re.sub(r"```.*?```", "", md, flags=re.S)          # 代码块
    md = re.sub(r"<!--.*?-->", "", md, flags=re.S)          # 注释
    out = []
    for raw in md.splitlines():
        s = raw.strip()
        if not s:
            out.append("")
            continue
        if _badge.search(s) or s.startswith("|") or s.startswith("---"):
            continue
        s = _md_img.sub("", s)
        s = _md_link.sub(r"\1", s)
        s = _html.sub("", s)
        s = re.sub(r"^[>\-\*\+]\s*", "", s)
        s = re.sub(r"^#+\s*", "", s)
        s = s.strip()
        if len(_latin.findall(s)) + len(_cjk.findall(s)) < 8:
            continue
        out.append(s)
    paras, cur = [], []
    for s in out:
        if s:
            cur.append(s)
        elif cur:
            paras.append(" ".join(cur))
            cur = []
    if cur:
        paras.append(" ".join(cur))
    return paras


def excerpt(md: str) -> str:
    paras = clean(md)
    if not paras:
        return ""
    # 第一段经常是标题或 logo 说明，取前 3 段里信息量最高的一段
    best, best_score = "", -1
    for p in paras[:4]:
        letters = len(_latin.findall(p)) + len(_cjk.findall(p))
        if letters < 25:
            continue
        score = letters
        if score > best_score:
            best, best_score = p, score
        if best_score >= 120:
            break
    text = best or (paras[0] if paras else "")
    text = re.sub(r"\s+", " ", text).strip()
    return text[:600]


def one(row: dict) -> dict:
    repo = row["repo"].strip()
    for name in NAMES:
        blob = get(f"https://raw.githubusercontent.com/{repo}/HEAD/{name}")
        if not blob:
            continue
        try:
            md = blob.decode("utf-8")
        except UnicodeDecodeError:
            md = blob.decode("utf-8", "replace")
        ex = excerpt(md)
        if ex:
            return {"id": row["id"], "repo": repo, "status": "ok", "excerpt": ex}
    return {"id": row["id"], "repo": repo, "status": "empty", "excerpt": ""}


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--tsv", required=True, help="待办清单，需含 id/repo 列")
    ap.add_argument("--out", required=True, help="输出 TSV")
    ap.add_argument("--workers", type=int, default=6)
    ap.add_argument("--limit", type=int, default=0)
    a = ap.parse_args()

    with open(a.tsv, encoding="utf-8", newline="") as f:
        rows = list(csv.DictReader(f, delimiter="\t"))
    if a.limit:
        rows = rows[: a.limit]
    print(f"待抓 {len(rows)} 个仓库", file=sys.stderr)

    done, lock = [], threading.Lock()

    def work(r):
        try:
            res = one(r)
        except Exception as e:  # noqa: BLE001
            res = {"id": r["id"], "repo": r["repo"], "status": f"err:{e}"[:40], "excerpt": ""}
        with lock:
            done.append(res)
            n = len(done)
        if n % 25 == 0:
            print(f"  {n}/{len(rows)}", file=sys.stderr)
        return res

    with ThreadPoolExecutor(max_workers=a.workers) as ex:
        for f in as_completed([ex.submit(work, r) for r in rows]):
            f.result()

    order = {r["id"]: i for i, r in enumerate(rows)}
    done.sort(key=lambda x: order.get(x["id"], 0))
    with open(a.out, "w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=["id", "repo", "status", "excerpt"],
                           delimiter="\t", lineterminator="\n")
        w.writeheader()
        w.writerows(done)
    ok = sum(1 for d in done if d["status"] == "ok")
    print(f"完成 {len(done)}，拿到描述 {ok}，空 {len(done) - ok}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
