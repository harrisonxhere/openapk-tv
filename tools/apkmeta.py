"""从 APK 里读出 package / versionName / versionCode —— 不依赖 aapt，也不依赖 Java。

为什么需要它：一个 Release 里可能同时挂多个**包名不同**的 APK（Aerial TV v2.23 就是
guard/lite/standard 三个包），而 GitHub API 只给文件名和大小。客户端按 ABI 挑包时
全是 `any`，永远取第一个，于是给 lite 用户装 guard 包，系统报
`INSTALL_FAILED_INVALID_APK: specified package`。

要按包名挑包，就得知道每个 APK 里的包名。AndroidManifest.xml 在 APK 里是二进制 AXML，
这里手写一个只认 `<manifest>` 元素的小解析器：比在 CI 里装 androguard 便宜得多，
而且没有第三方依赖。
"""

import io
import struct
import urllib.request
import zipfile
import zlib

UA = "OpenAPK-Index/1.1 (+https://github.com)"

RES_STRING_POOL = 0x0001
RES_XML_TYPE = 0x0003
RES_XML_START_ELEMENT = 0x0102

TYPE_STRING = 0x03
NO_INDEX = 0xFFFFFFFF


def _varint(data, p):
    """AXML 的 UTF-8 字符串长度前缀：7 位一字节，最高位是续位标志。"""
    v = data[p]
    if v & 0x80:
        return ((v & 0x7F) << 8) | data[p + 1], p + 2
    return v, p + 1


def _string_pool(data, off):
    """解析 ResStringPool chunk，返回字符串列表（下标即 AXML 里引用的索引）。"""
    header_size, size, count, _style_count, flags, strings_start = struct.unpack_from(
        "<HIIIII", data, off + 2
    )
    utf8 = bool(flags & (1 << 8))
    offsets = struct.unpack_from("<%dI" % count, data, off + header_size)
    base = off + strings_start
    out = []
    for o in offsets:
        p = base + o
        if utf8:
            _n16, p = _varint(data, p)          # UTF-16 字符数，用不上
            n8, p = _varint(data, p)            # UTF-8 字节数
            out.append(data[p:p + n8].decode("utf-8", "replace"))
        else:
            n = struct.unpack_from("<H", data, p)[0]
            p += 2
            out.append(data[p:p + n * 2].decode("utf-16-le", "replace"))
    return out


def _manifest_attrs(data):
    """扫到 <manifest> 和 <uses-sdk> 起始标签，把它们的属性读成 {元素名: dict}。

    只要这两个元素：包名/版本在 <manifest>，minSdkVersion 在 <uses-sdk>。
    遇到其它元素直接跳过 —— 这里不做通用 AXML 解析，够用就行。
    """
    if len(data) < 8 or struct.unpack_from("<H", data, 0)[0] != RES_XML_TYPE:
        raise ValueError("不是二进制 AXML")
    total = struct.unpack_from("<I", data, 4)[0]
    end = min(total, len(data))
    strings = []
    found = {}
    off = 8
    while off + 8 <= end:
        ctype, hsize, csize = struct.unpack_from("<HHI", data, off)
        if csize < 8:
            break
        if ctype == RES_STRING_POOL:
            strings = _string_pool(data, off)
        elif ctype == RES_XML_START_ELEMENT:
            # ResXMLTree_attrExt：ns / name / attributeStart / attributeSize / attributeCount …
            _ns, name, attr_start, attr_size, attr_count = struct.unpack_from(
                "<IIHHH", data, off + hsize
            )
            elem = strings[name] if name < len(strings) else ""
            if elem in ("manifest", "uses-sdk"):
                attrs = {}
                p = off + hsize + attr_start
                for _ in range(attr_count):
                    # ResXMLTree_attribute：ns / name / rawValue / typedValue{size,res0,type,data}
                    _ans, a_name, a_raw, _atsize, _res0, a_type, a_data = struct.unpack_from(
                        "<IIIHBBI", data, p
                    )
                    key = strings[a_name] if a_name < len(strings) else ""
                    if a_raw != NO_INDEX and a_raw < len(strings):
                        val = strings[a_raw]
                    elif a_type == TYPE_STRING and a_data < len(strings):
                        val = strings[a_data]
                    else:
                        val = a_data
                    if key:
                        attrs[key] = val
                    p += attr_size
                found.setdefault(elem, attrs)
                if "manifest" in found and "uses-sdk" in found:
                    break
        off += csize
    return found


def read_bytes(data):
    """AndroidManifest.xml 的原始字节 → {pkg, ver, code, sdk}。"""
    elems = _manifest_attrs(data)
    attrs = elems.get("manifest", {})
    sdk = elems.get("uses-sdk", {}).get("minSdkVersion")
    pkg = attrs.get("package")
    ver = attrs.get("versionName")
    code = attrs.get("versionCode")
    return {
        "pkg": pkg if isinstance(pkg, str) else "",
        "ver": ver if isinstance(ver, str) else "",
        "code": int(code) if isinstance(code, int) else 0,
        # minSdkVersion 可能是 int，也可能是字符串（"21"）；读不出来就 0，调用方当「不知道」处理
        "sdk": int(sdk) if isinstance(sdk, int) else (int(sdk) if isinstance(sdk, str) and sdk.isdigit() else 0),
    }


def read_apk(path_or_buf):
    """APK 文件路径或 bytes → {pkg, ver, code, sdk}。读不出来返回空 dict，调用方自己降级。"""
    try:
        src = io.BytesIO(path_or_buf) if isinstance(path_or_buf, (bytes, bytearray)) else path_or_buf
        with zipfile.ZipFile(src) as z:
            return read_bytes(z.read("AndroidManifest.xml"))
    except Exception:
        return {}


def _http_range(url, start, end, timeout=30):
    """只取远程文件的 [start, end] 字节。GitHub Release 资产支持 Range（206）。

    不下载整个 APK：多包 Release 里常有 4 档架构、每档 30–150MB，只为读
    30KB 的 AndroidManifest.xml 就整包拉下来，一轮全量能传几十 GB。"""
    req = urllib.request.Request(
        url, headers={"User-Agent": UA, "Range": "bytes=%d-%d" % (start, end)}
    )
    with urllib.request.urlopen(req, timeout=timeout) as r:
        if r.status != 206:
            raise ValueError("资产不支持 Range（HTTP %s）" % r.status)
        data = r.read()
    want = end - start + 1
    if len(data) > want:
        data = data[:want]
    return data


def read_apk_remote(url, size, timeout=30):
    """远程 APK → {pkg, ver, code, sdk}：Range 读 ZIP 目录 + manifest 条目。

    请求量固定 4 次小包（EOCD / 中央目录 / 本地头 / manifest 数据），总流量
    < 200KB，跟 APK 多大无关。读不出来抛异常，调用方决定是否回退整包下载。"""
    if not url or not size or size < 22:
        raise ValueError("缺少地址或大小")
    tail_len = min(size, 65557)  # EOCD 固定 22 字节 + 最长 65535 注释
    tail = _http_range(url, size - tail_len, size - 1, timeout)
    pos = tail.rfind(b"PK\x05\x06")
    if pos < 0 or len(tail) - pos < 22:
        raise ValueError("找不到 ZIP 目录结尾")
    (_sig, _disk, _cd_disk, _n_disk, _n_total, cd_size, cd_off, _clen) = struct.unpack_from(
        "<IHHHHIIH", tail, pos
    )
    if cd_off == 0xFFFFFFFF or cd_size == 0xFFFFFFFF:
        raise ValueError("ZIP64 暂不支持")
    cd = _http_range(url, cd_off, cd_off + cd_size - 1, timeout)
    target = b"AndroidManifest.xml"
    p = 0
    while p + 46 <= len(cd) and cd[p:p + 4] == b"PK\x01\x02":
        comp = struct.unpack_from("<H", cd, p + 10)[0]
        csize = struct.unpack_from("<I", cd, p + 20)[0]
        nlen, elen, clen = struct.unpack_from("<HHH", cd, p + 28)
        lho = struct.unpack_from("<I", cd, p + 42)[0]
        if cd[p + 46:p + 46 + nlen] == target:
            lh = _http_range(url, lho, lho + 29, timeout)
            lnlen, lelen = struct.unpack_from("<HH", lh, 26)
            data_off = lho + 30 + lnlen + lelen
            data = _http_range(url, data_off, data_off + csize - 1, timeout)
            if comp == 0:
                raw = data
            elif comp == 8:
                raw = zlib.decompress(data, -15)
            else:
                raise ValueError("manifest 压缩方式 %d 不支持" % comp)
            return read_bytes(raw)
        p += 46 + nlen + elen + clen
    raise ValueError("APK 里没有 AndroidManifest.xml")
