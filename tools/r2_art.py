#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""自托管配图同步到 Cloudflare R2（bucket: openapk-art），公开地址 https://art.openapktv.com/<key>（R2 自定义域直出，不经 Worker）。

背景：
    目录里 art 指向我们自己找/渲染的图，以前放在 openapk-tv 仓库里走 raw.githubusercontent.com。
    国内访问 raw 经常超时/被墙，仓库也被 16MB 配图拖大。现在统一放 R2：
        data/art/<file>              -> <file>                    -> art.openapktv.com/<file>
        art/apps/<id>/<file>         -> apps/<id>/<file>          -> art.openapktv.com/apps/<id>/<file>
        art/source/<file>            -> source/<file>             -> art.openapktv.com/source/<file>
        docs/screenshots/<path>      -> screenshots/<path>        -> art.openapktv.com/screenshots/<path>
    2026-12-19 起走 R2 自定义域 art.openapktv.com 直出（不经 Worker，不占请求额度）；
    旧 Worker 路由 /art/* 仍保留兼容旧客户端。

用法：
    python tools/r2_art.py --all                 # 把上面目录里的本地文件全部上传
    python tools/r2_art.py data/art/foo.png ...  # 上传指定仓库相对路径
    python tools/r2_art.py --key foo.png --file data/art/foo.png
    python tools/r2_art.py --dry-run --all       # 只打印映射，不上传

依赖：本机已 `wrangler login`（OAuth 凭据在 ~/.wrangler/config/default.toml），
      或 openapk-web/.env 里配了含 Cloudflare R2:Edit 权限的 CLOUDFLARE_API_TOKEN。
脚本会并发调用 wrangler r2 object put；单个文件约 2s，首次全量约 4~8 分钟。
"""
import argparse
import concurrent.futures
import mimetypes
import os
import posixpath
import subprocess
import sys
import urllib.parse

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BUCKET = "openapk-art"
BASE = "https://art.openapktv.com/"
WRANGLER = os.path.join(os.path.dirname(ROOT), "openapk-web", "node_modules", "wrangler", "bin", "wrangler.js")

PREFIX_MAP = (
    ("data/art/", ""),
    ("art/apps/", "apps/"),
    ("art/source/", "source/"),
    ("docs/screenshots/", "screenshots/"),
)
ALL_DIRS = ("data/art", "art/apps", "art/source", "docs/screenshots/current")
IMG_EXT = (".png", ".jpg", ".jpeg", ".webp", ".gif", ".avif", ".svg", ".ico")


def key_for(rel_path):
    """仓库相对路径 -> R2 key；不在约定目录里返回 None。"""
    rel = rel_path.replace("\\", "/").lstrip("./")
    for prefix, new_prefix in PREFIX_MAP:
        if rel.startswith(prefix):
            rest = rel[len(prefix):]
            if rest:
                return new_prefix + rest
    return None


def repo_path_for(key):
    """R2 key -> 仓库相对路径（反向映射，找不到返回 None）。"""
    key = key.replace("\\", "/").lstrip("/")
    if key.startswith("apps/"):
        return "art/apps/" + key[len("apps/"):]
    if key.startswith("source/"):
        return "art/source/" + key[len("source/"):]
    if key.startswith("screenshots/"):
        return "docs/screenshots/" + key[len("screenshots/"):]
    if "/" not in key:
        return "data/art/" + key
    return None


def url_for(rel_or_key):
    """仓库相对路径或 R2 key -> 公开 URL。"""
    key = key_for(rel_or_key) or rel_or_key.replace("\\", "/").lstrip("/")
    return BASE + urllib.parse.quote(key, safe="/")


def url_for_key(key):
    return BASE + urllib.parse.quote(key, safe="/")


def all_local_files(root=ROOT):
    out = []
    for d in ALL_DIRS:
        base = os.path.join(root, *d.split("/"))
        if not os.path.isdir(base):
            continue
        for dirpath, _dirs, files in os.walk(base):
            for name in sorted(files):
                if name.startswith(".") or not name.lower().endswith(IMG_EXT):
                    continue
                rel = os.path.relpath(os.path.join(dirpath, name), root).replace("\\", "/")
                if key_for(rel):
                    out.append(rel)
    return sorted(set(out))


def _env():
    env = dict(os.environ)
    for k in ("HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "http_proxy", "https_proxy", "all_proxy", "GLOBAL_AGENT_HTTP_PROXY"):
        env.pop(k, None)
    env["NO_PROXY"] = "*"
    env.setdefault("WRANGLER_SEND_METRICS", "false")
    # 子进程 cwd 在 openapk-web/node_modules/wrangler/bin，wrangler 读不到项目根目录的 .env；
    # 这里显式补进凭据，避免误用 ~/.wrangler/config/default.toml 里已过期的 OAuth token。
    dotenv = os.path.join(os.path.dirname(WRANGLER), "..", "..", "..", ".env")
    if os.path.isfile(dotenv):
        with open(dotenv, encoding="utf-8") as f:
            for line in f:
                line = line.strip()
                if not line or line.startswith("#") or "=" not in line:
                    continue
                k, v = line.split("=", 1)
                k, v = k.strip(), v.strip().strip('"').strip("'")
                if k.startswith(("CLOUDFLARE_", "CF_")) and not env.get(k):
                    env[k] = v
    return env


def upload_rel(rel_path, root=ROOT, dry_run=False, retries=2):
    key = key_for(rel_path)
    if not key:
        raise ValueError("不在 R2 配图目录约定内: %s" % rel_path)
    full = os.path.join(root, *rel_path.replace("\\", "/").split("/"))
    if not os.path.isfile(full):
        raise FileNotFoundError(full)
    if dry_run:
        return key, url_for_key(key), "dry-run"
    ctype = mimetypes.guess_type(full)[0] or "application/octet-stream"
    cmd = [
        "node", WRANGLER, "r2", "object", "put", "%s/%s" % (BUCKET, key),
        "--file=%s" % full,
        "--content-type=%s" % ctype,
        "--remote",
    ]
    last = ""
    for attempt in range(retries + 1):
        p = subprocess.run(cmd, cwd=os.path.dirname(WRANGLER), env=_env(),
                           stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
        out = (p.stdout or "").strip()
        if p.returncode == 0:
            return key, url_for_key(key), out.splitlines()[-1] if out else "ok"
        last = out[-400:]
    raise RuntimeError("上传失败 %s: %s" % (rel_path, last))


def upload_key(key, full_path, dry_run=False):
    if dry_run:
        return key, url_for_key(key), "dry-run"
    ctype = mimetypes.guess_type(full_path)[0] or "application/octet-stream"
    cmd = [
        "node", WRANGLER, "r2", "object", "put", "%s/%s" % (BUCKET, key),
        "--file=%s" % full_path,
        "--content-type=%s" % ctype,
        "--remote",
    ]
    p = subprocess.run(cmd, cwd=os.path.dirname(WRANGLER), env=_env(),
                       stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
    out = (p.stdout or "").strip()
    if p.returncode != 0:
        raise RuntimeError("上传失败 %s: %s" % (key, out[-400:]))
    return key, url_for_key(key), out.splitlines()[-1] if out else "ok"


def upload_many(rels, root=ROOT, workers=8, dry_run=False):
    rels = list(rels)
    ok, fail = [], []
    with concurrent.futures.ThreadPoolExecutor(max_workers=max(1, workers)) as ex:
        futs = {ex.submit(upload_rel, r, root, dry_run): r for r in rels}
        for fut in concurrent.futures.as_completed(futs):
            r = futs[fut]
            try:
                key, url, _ = fut.result()
                ok.append((r, key, url))
                if len(ok) % 50 == 0:
                    print("  已上传 %d/%d..." % (len(ok), len(rels)), file=sys.stderr, flush=True)
            except Exception as e:
                fail.append((r, str(e)))
                print("  ! %s: %s" % (r, e), file=sys.stderr, flush=True)
    return ok, fail


def main():
    ap = argparse.ArgumentParser(description="自托管配图同步到 R2（openapk-art）")
    ap.add_argument("paths", nargs="*", help="仓库相对路径，如 data/art/foo.png")
    ap.add_argument("--all", action="store_true", help="上传 data/art、art/apps、art/source、docs/screenshots/current 全部图片")
    ap.add_argument("--key", help="直接指定 R2 key（配合 --file）")
    ap.add_argument("--file", help="配合 --key 的本地文件路径")
    ap.add_argument("--workers", type=int, default=8)
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--list", action="store_true", help="列出会同步的本地文件与 key")
    args = ap.parse_args()

    if args.key:
        if not args.file:
            ap.error("--key 需要同时给 --file")
        key, url, msg = upload_key(args.key, os.path.abspath(args.file), args.dry_run)
        print("%s -> %s (%s)" % (args.key, url, msg))
        return

    rels = list(args.paths)
    if args.all:
        rels.extend(all_local_files())
    rels = sorted(set(rels))
    if args.list:
        for r in rels:
            print("%-70s -> %s" % (r, url_for(r)))
        print("共 %d 个" % len(rels))
        return
    if not rels:
        ap.print_help()
        return
    if not os.path.isfile(WRANGLER):
        print("找不到 wrangler: %s" % WRANGLER, file=sys.stderr)
        sys.exit(1)
    ok, fail = upload_many(rels, workers=args.workers, dry_run=args.dry_run)
    print("完成：成功 %d，失败 %d" % (len(ok), len(fail)))
    if fail:
        for r, e in fail[:10]:
            print("  ! %s: %s" % (r, e), file=sys.stderr)
        sys.exit(1)


if __name__ == "__main__":
    main()
