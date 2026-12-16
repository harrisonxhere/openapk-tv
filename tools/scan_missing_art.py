#!/usr/bin/env python3
"""对目录中横幅和图标都缺的应用批量运行 android-tv-banner-resolver。

为避免消耗 GitHub API 匿名额度，用 shallow partial clone 代替 API tree；
解析逻辑仍直接调用技能的 resolve()，只给 source 换成按需读 blob 的 GitSource。
结果逐条追加到 .tmp/banner-scan/results.jsonl，中断后可重跑跳过已完成项。
"""

import argparse
import concurrent.futures
import importlib.util
import io
import json
import os
import pathlib
import shutil
import subprocess
import sys
import urllib.parse

from PIL import Image

ROOT = pathlib.Path(__file__).resolve().parents[2]
SKILL = pathlib.Path(
    os.environ.get(
        "BANNER_RESOLVER",
        str(pathlib.Path.home() / ".workbuddy/skills/android-tv-banner-resolver/scripts/resolve_banner.py"),
    )
)
CATALOG = ROOT / "openapk-tv/app/src/main/assets/catalog.json"
WORK = ROOT / "openapk-tv/.tmp/banner-scan"
RESULTS = WORK / "results.jsonl"


def load_resolver():
    spec = importlib.util.spec_from_file_location("resolve_banner", SKILL)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


class GitSource:
    """给技能用的只读数据源：文件树来自 git ls-tree，内容按需 git show。"""

    def __init__(self, repo_dir):
        self.repo_dir = str(repo_dir)
        self._files = None
        self._cache = {}

    def _run(self, args, binary=False):
        env = dict(os.environ, GIT_TERMINAL_PROMPT="0", LC_ALL="C")
        p = subprocess.run(
            ["git", "-C", self.repo_dir] + args,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            env=env,
            timeout=180,
        )
        if p.returncode:
            raise RuntimeError(p.stderr.decode("utf-8", "replace").strip()[:300])
        return p.stdout if binary else p.stdout.decode("utf-8", "replace")

    def files(self):
        if self._files is None:
            self._files = [
                line
                for line in self._run(["ls-tree", "-r", "--name-only", "HEAD"]).splitlines()
                if line
            ]
        return self._files

    def read_text(self, path):
        if path not in self._cache:
            try:
                data = self._run(["show", "HEAD:" + path], binary=True)
                self._cache[path] = data.decode("utf-8", "replace")
            except Exception:
                self._cache[path] = None
        return self._cache[path]

    def read_bytes(self, path):
        return self._run(["show", "HEAD:" + path], binary=True)


def repo_dir_for(repo):
    # Windows 不允许目录名以点/空格结尾（有仓库名就叫 Ahmedvision.）
    return WORK / "repos" / repo.replace("/", "__").rstrip(". ")


def clone(repo):
    dest = repo_dir_for(repo)
    if (dest / ".git").is_dir():
        return dest
    dest.parent.mkdir(parents=True, exist_ok=True)
    last = ""
    # 系统代理在并发较高时会返回 502；重试并交替走代理/直连。
    for attempt in range(3):
        env = dict(os.environ, GIT_TERMINAL_PROMPT="0", LC_ALL="C")
        if attempt == 1:
            env.pop("HTTPS_PROXY", None)
            env.pop("HTTP_PROXY", None)
            env.pop("https_proxy", None)
            env.pop("http_proxy", None)
        shutil.rmtree(dest, ignore_errors=True)
        try:
            p = subprocess.run(
                [
                    "git", "clone", "--quiet", "--depth", "1", "--filter=blob:none",
                    "--no-checkout", "--single-branch",
                    "https://github.com/" + repo + ".git", str(dest),
                ],
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                env=env,
                timeout=240,
            )
        except subprocess.TimeoutExpired:
            last = "clone timeout"
            continue
        if p.returncode == 0:
            return dest
        last = p.stderr.decode("utf-8", "replace").strip()[:300]
    shutil.rmtree(dest, ignore_errors=True)
    raise RuntimeError(last)


def image_size(src, path):
    try:
        data = src.read_bytes(path)
        if len(data) > 12 * 1024 * 1024:
            return None
        with Image.open(io.BytesIO(data)) as im:
            return list(im.size)
    except Exception:
        return None


def process(app, resolver, reset=False):
    repo = app["repo"]
    out = {
        "id": app["id"], "name": app.get("name", ""), "repo": repo,
        "group": app.get("group", ""), "room": app.get("room", ""),
        "stars": app.get("stars", 0), "added": app.get("added", ""),
    }
    try:
        src = GitSource(clone(repo))
        r = resolver.resolve(src, repo)
        out.update(r)
        path = r.get("file_path")
        if path:
            out["candidate_url"] = "https://raw.githubusercontent.com/%s/HEAD/%s" % (
                repo, urllib.parse.quote(path, safe="/")
            )
            out["dims"] = image_size(src, path)
        else:
            out["candidate_url"] = None
            out["dims"] = None
    except Exception as e:
        out.update({
            "resolved_type": "error",
            "manifest_path": None,
            "declaration_scope": "none",
            "resource_ref": None,
            "file_path": None,
            "fallback_reason": str(e)[:300],
            "candidate_url": None,
            "dims": None,
        })
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--limit", type=int, default=0)
    ap.add_argument("--workers", type=int, default=5)
    ap.add_argument("--ids", help="逗号分隔的 app id，只跑指定条目")
    ap.add_argument("--reset", action="store_true", help="忽略已有结果重跑")
    ap.add_argument("--retry-errors", action="store_true", help="只重跑上次失败（error）的条目")
    args = ap.parse_args()

    WORK.mkdir(parents=True, exist_ok=True)
    apps = json.loads(CATALOG.read_text(encoding="utf-8"))["apps"]
    targets = [
        a for a in apps
        if not (a.get("art") or {}).get("banner") and not (a.get("art") or {}).get("icon")
    ]
    if args.ids:
        wanted = set(x.strip() for x in args.ids.split(",") if x.strip())
        targets = [a for a in targets if a["id"] in wanted]
    last_status = {}
    if RESULTS.exists() and not args.reset:
        for line in RESULTS.read_text(encoding="utf-8").splitlines():
            try:
                row = json.loads(line)
                last_status[row["id"]] = row.get("resolved_type")
            except Exception:
                pass
    if args.retry_errors:
        targets = [a for a in targets if last_status.get(a["id"]) == "error"]
    else:
        targets = [a for a in targets if a["id"] not in last_status]
    if args.limit:
        targets = targets[:args.limit]
    if not targets:
        print("nothing to do", file=sys.stderr)
        return

    resolver = load_resolver()
    print("targets=%d workers=%d" % (len(targets), args.workers), file=sys.stderr)
    with RESULTS.open("a", encoding="utf-8") as f:
        with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as pool:
            futures = {pool.submit(process, a, resolver, args.reset): a for a in targets}
            for n, fut in enumerate(concurrent.futures.as_completed(futures), 1):
                a = futures[fut]
                try:
                    out = fut.result()
                except Exception as e:  # 兜底，正常都在 process 内捕获
                    out = {
                        "id": a["id"], "name": a.get("name", ""), "repo": a["repo"],
                        "group": a.get("group", ""), "room": a.get("room", ""),
                        "stars": a.get("stars", 0), "added": a.get("added", ""),
                        "resolved_type": "error", "file_path": None,
                        "candidate_url": None, "dims": None,
                        "fallback_reason": str(e)[:300],
                    }
                f.write(json.dumps(out, ensure_ascii=False) + "\n")
                f.flush()
                print("[%d/%d] %s %s %s" % (
                    n, len(targets), a["id"], out.get("resolved_type"),
                    out.get("file_path") or out.get("fallback_reason", "")[:60],
                ), file=sys.stderr)


if __name__ == "__main__":
    main()
