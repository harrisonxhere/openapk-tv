#!/usr/bin/env python3
"""Refresh GitHub star counts in the catalog straight from GitHub.

The catalog snapshot copied from the upstream directory carries stale `stars`
values (frozen on the snapshot date). This tool asks GitHub directly instead,
so star counts stay current without depending on upstream data.

How it works:
    One GraphQL query with many aliases, each fetching only `stargazerCount`
    for one repository. There are no connections in the query, so the whole
    batch costs a single rate-limit point (measured: 50 aliases = 1 point).
    The full catalog (~3.8k repos) is 38 requests / ~38 points per run, safe
    for the 1,000 points/hour limit of GITHUB_TOKEN in Actions.

What gets updated:
    - `stars`       for every app with a `repo`
    - `parentStars` for every fork (`forkOf`) so the visibility threshold
                    (`stars >= 10 || parentStars >= 10`) stays accurate

Repos that cannot be resolved (renamed/deleted/private) keep their old value
and are reported; one failed batch never aborts the whole run.

Usage:
    python tools/fetch_stars.py --dry-run          # report changes only
    GITHUB_TOKEN=... python tools/fetch_stars.py   # write catalog.json
"""
import argparse
import json
import os
import sys
import time
import urllib.error
import urllib.request
from concurrent.futures import ThreadPoolExecutor, as_completed

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CATALOG = os.path.join(ROOT, "app", "src", "main", "assets", "catalog.json")
GRAPHQL = "https://api.github.com/graphql"
UA = "OpenAPK-Stars/1.0 (+https://github.com/harrisonxhere/openapk-tv)"


def graphql(token, query, timeout=60):
    body = json.dumps({"query": query}).encode("utf-8")
    req = urllib.request.Request(
        GRAPHQL,
        data=body,
        headers={
            "Authorization": "bearer " + token,
            "User-Agent": UA,
            "Content-Type": "application/json",
        },
    )
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read().decode("utf-8"))


def fetch_batch(token, batch):
    """Return {repo: stargazerCount} for the repos that resolved in this batch."""
    parts = []
    for i, repo in enumerate(batch):
        owner, _, name = repo.partition("/")
        # Repo names are restricted to [A-Za-z0-9_.-]; json.dumps handles any
        # future oddity in owner names (e.g. quotes) without breaking the query.
        parts.append(
            'r%d: repository(owner: %s, name: %s) { stargazerCount }'
            % (i, json.dumps(owner), json.dumps(name))
        )
    query = "query {\n%s\n}" % "\n".join(parts)
    last_err = None
    for attempt in (0, 1):
        try:
            data = graphql(token, query)
            if data.get("errors"):
                # NOT_FOUND for a single missing repo is expected; data still
                # holds the rest. Log only a short hint to keep CI output tidy.
                sample = "; ".join(e.get("message", "?") for e in data["errors"][:3])
                print("  ! graphql 部分错误: %s" % sample, file=sys.stderr)
            out = {}
            d = data.get("data") or {}
            for i, repo in enumerate(batch):
                node = d.get("r%d" % i)
                if isinstance(node, dict) and isinstance(node.get("stargazerCount"), int):
                    out[repo] = node["stargazerCount"]
            return out
        except urllib.error.HTTPError as e:
            last_err = e
            if e.code in (429, 502, 503, 504) and attempt == 0:
                time.sleep(2)
                continue
            detail = ""
            try:
                detail = e.read().decode("utf-8", "replace")[:200]
            except Exception:
                pass
            raise RuntimeError("HTTP %s %s" % (e.code, detail)) from e
        except Exception as e:  # network timeout etc.
            last_err = e
            if attempt == 0:
                time.sleep(2)
                continue
            raise
    raise RuntimeError(str(last_err))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--catalog", default=CATALOG, help="path to catalog.json")
    ap.add_argument("--batch", type=int, default=100, help="repos per GraphQL request")
    ap.add_argument("--workers", type=int, default=4, help="concurrent GraphQL batches")
    ap.add_argument("--dry-run", action="store_true", help="do not write catalog.json")
    ap.add_argument("--token", default=os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN") or "")
    args = ap.parse_args()

    if not args.token:
        print("! 没有 GITHUB_TOKEN，无法查询 GraphQL；本地可传 --token 或先 export GITHUB_TOKEN", file=sys.stderr)
        return 1

    with open(args.catalog, encoding="utf-8") as f:
        doc = json.load(f)
    apps = doc.get("apps") or []

    # repo -> [(field, app), ...]; parents of forks are fetched too so
    # parentStars stays in sync with the real parent repo.
    uses = {}
    for a in apps:
        repo = a.get("repo")
        if repo:
            uses.setdefault(repo, []).append(("stars", a))
        parent = a.get("forkOf")
        if parent:
            uses.setdefault(parent, []).append(("parentStars", a))

    repos = sorted(uses)
    if not repos:
        print("目录里没有带 repo 的条目，跳过")
        return 0

    print("查询 %d 个仓库的星标（%d 条应用，%d 批）" % (len(repos), len(apps), (len(repos) + args.batch - 1) // args.batch))
    values = {}
    errors = []
    batches = [repos[i : i + args.batch] for i in range(0, len(repos), args.batch)]
    done = 0
    with ThreadPoolExecutor(max_workers=max(1, args.workers)) as ex:
        futs = {ex.submit(fetch_batch, args.token, batch): (bi, batch) for bi, batch in enumerate(batches, 1)}
        for fut in as_completed(futs):
            bi, batch = futs[fut]
            done += 1
            try:
                values.update(fut.result())
            except Exception as e:
                errors.append("batch %d: %s" % (bi, e))
            if done % 10 == 0 or done == len(batches):
                print("  ... %d/%d 批，已解析 %d 个仓库" % (done, len(batches), len(values)))

    missing = [r for r in repos if r not in values]
    changes = []
    for repo in repos:
        if repo not in values:
            continue
        v = values[repo]
        for field, app in uses[repo]:
            old = app.get(field) or 0
            if old != v:
                changes.append((app.get("id"), field, old, v, repo))
                if not args.dry_run:
                    app[field] = v

    if missing:
        print("! %d 个仓库查不到（改名/私有/删除），保留旧值，样例：%s" % (len(missing), missing[:5]), file=sys.stderr)
    if errors:
        print("::warning::星标刷新有 %d/%d 批失败：%s" % (len(errors), len(batches), errors[:2]))
    changed_apps = {c[0] for c in changes}
    print("解析 %d/%d 个仓库；应用星标变化 %d 条（%d 款应用）" % (len(values), len(repos), len(changes), len(changed_apps)))
    for c in changes[:12]:
        print("  %s %s: %s -> %s (%s)" % (c[0], c[1], c[2], c[3], c[4]))
    if len(changes) > 12:
        print("  ... 其余 %d 条略" % (len(changes) - 12))

    if args.dry_run:
        print("dry-run：不写回 catalog.json")
        return 0
    if not changes:
        print("星标无变化，catalog.json 未改动")
        return 0

    # Same compact one-line format as the rest of the tooling (no trailing newline).
    with open(args.catalog, "w", encoding="utf-8") as f:
        json.dump(doc, f, ensure_ascii=False, separators=(",", ":"))
    print("已写回 %s" % args.catalog)
    return 0


if __name__ == "__main__":
    sys.exit(main())
