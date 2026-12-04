#!/usr/bin/env python3
"""给远程目录签名：产出 catalog.json.gz 与 catalog.json.gz.sig。

签的是 **gzip 原始字节**，不是解压后的 JSON —— 客户端在解压和解析之前验签，
这样攻击者连「让解析器读到什么」都决定不了。

用法（本地验证，私钥路径由参数给出）:
    python tools/sign_catalog.py --key /path/to/catalog-signing.key

CI 里私钥来自 secret CATALOG_SIGNING_KEY（内容是 PEM 私钥全文），没有就跳过：
目录照常上传，但客户端验签不过会自动回退内置目录 —— 宁可让新条目晚一轮生效，
也不要发一份没有签名保护的目录出去。
"""
from __future__ import annotations

import argparse
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CATALOG = ROOT / "app/src/main/assets/catalog.json"


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--key", help="私钥 PEM 文件路径；缺省读环境变量 CATALOG_SIGNING_KEY")
    ap.add_argument("--catalog", default=str(CATALOG))
    ap.add_argument("--out", default=str(ROOT / "data/updates"), help="输出目录")
    args = ap.parse_args()

    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    gz = out / "catalog.json.gz"
    sig = out / "catalog.json.gz.sig"

    src = Path(args.catalog)
    if not src.is_file():
        print(f"找不到目录文件：{src}", file=sys.stderr)
        return 1

    # -n 不写时间戳：同样的内容产出同样的字节，ETag 才稳定，客户端才能吃到 304
    with src.open("rb") as f, gz.open("wb") as g:
        subprocess.run(["gzip", "-9", "-n", "-c"], stdin=f, stdout=g, check=True)
    print(f"已压缩 {src.stat().st_size} → {gz.stat().st_size} 字节")

    key_pem = None
    if args.key:
        key_pem = Path(args.key).read_text(encoding="utf-8")
    elif os.environ.get("CATALOG_SIGNING_KEY"):
        key_pem = os.environ["CATALOG_SIGNING_KEY"]

    if not key_pem:
        print("没有私钥：只上传未签名的 catalog.json.gz，客户端会验签失败并回退内置目录", file=sys.stderr)
        if sig.exists():
            sig.unlink()
        return 2

    with tempfile.NamedTemporaryFile("w", suffix=".key", delete=False, encoding="utf-8") as tf:
        tf.write(key_pem)
        key_path = tf.name
    try:
        os.chmod(key_path, 0o600)
        subprocess.run(
            ["openssl", "dgst", "-sha256", "-sign", key_path, "-out", str(sig), str(gz)],
            check=True,
        )
    finally:
        os.unlink(key_path)

    # 自检：立刻用公钥验一遍，签名有问题就别往上传
    pub = ROOT / "tools/catalog-signing.pub"
    if pub.is_file():
        r = subprocess.run(
            ["openssl", "dgst", "-sha256", "-verify", str(pub), "-signature", str(sig), str(gz)],
            capture_output=True, text=True,
        )
        if r.returncode != 0:
            print(f"自检失败：{r.stderr.strip()}", file=sys.stderr)
            return 1
        print("自检通过（公钥验签 OK）")
    else:
        print(f"提示：没有 {pub}，跳过自检", file=sys.stderr)

    print(f"已签名 → {sig} ({sig.stat().st_size} 字节)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
