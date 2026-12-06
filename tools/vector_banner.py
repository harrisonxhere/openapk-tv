# -*- coding: utf-8 -*-
"""把 Android 的 vector drawable / layer-list 横幅渲染成 PNG。

为什么单独一个模块：
    catalog 的 `art` 只接受图片 URL，而 Leanback 横幅常常是 `res/drawable/tv_banner.xml`
    —— 要么是 `<vector>`（pathData 与 SVG 同源），要么是 `<layer-list>`（拼几层 drawable）。
    fetch_art.py 的位图白名单看不见它们，这里负责把它们栅格化后自托管。

用法：
    render_banner(repo, paths, xml_path, fetch, out_path)
    fetch(relpath) -> bytes，由调用方提供（raw.githubusercontent 的读取与重试）。
"""
import io
import math
import re
import xml.etree.ElementTree as ET

from PIL import Image
import resvg_py

A = "{http://schemas.android.com/apk/res/android}"
DENSITY = ("xxxhdpi", "xxhdpi", "xhdpi", "hdpi", "mdpi", "ldpi", "nodpi", "anydpi")
DRAW_EXT = ("png", "webp", "jpg", "jpeg", "xml")
OUT_W, OUT_H = 640, 360


def av(node, name, default=None):
    v = node.get(A + name)
    return v if v is not None else default


def dp(value, scale=2, default=0):
    """把 '104dp' / '12' 变成 px。scale=2 即 320×180dp 输出 640×360。"""
    if value is None:
        return default
    m = re.match(r"\s*(-?[\d.]+)", str(value))
    if not m:
        return default
    n = float(m.group(1))
    if str(value).strip().endswith("px"):
        return int(round(n))
    return int(round(n * scale))


def _rgb(s):
    """#RRGGBB / #AARRGGBB → (r,g,b)；非颜色值退化为白。"""
    if not s or not str(s).startswith("#"):
        return (255, 255, 255)
    h = str(s)[1:]
    if len(h) == 8:
        h = h[2:]
    if len(h) != 6:
        return (255, 255, 255)
    try:
        return tuple(int(h[i:i + 2], 16) for i in (0, 2, 4))
    except ValueError:
        return (255, 255, 255)


class Resolver:
    """在仓库的 tree 路径里解析 @drawable/xxx 与 @color/xxx。

    资源会跨 sourceSet 合并（tv_banner.xml 在 app/src/tv/，它引用的图可能在
    app/src/main/），所以先找同模块，再退回全仓库；密度高的优先。
    """

    def __init__(self, paths, fetch, res_prefix=""):
        self.paths = paths
        self.fetch = fetch
        self.res_prefix = res_prefix
        self._bytes = {}
        self._colors = None

    def read(self, path):
        if path not in self._bytes:
            self._bytes[path] = self.fetch(path)
        return self._bytes[path]

    def _rank(self, p):
        # 同模块的优先，其次按密度从高到低
        same = 0 if p.startswith(self.res_prefix) else 1
        m = re.search(r"res/drawable-([^/]+)/", p)
        dens = DENSITY.index(m.group(1)) if m and m.group(1) in DENSITY else len(DENSITY)
        return (same, dens, p)

    def drawable(self, ref):
        if not ref or not ref.startswith("@drawable/"):
            return None
        name = ref[len("@drawable/"):]
        hits = [p for p in self.paths
                if re.search(r"/res/drawable(?:-[^/]+)?/%s\.(?:%s)$" %
                             (re.escape(name), "|".join(DRAW_EXT)), p, re.I)]
        return sorted(hits, key=self._rank)[0] if hits else None

    def color(self, ref):
        if not ref:
            return None
        if ref.startswith("#"):
            return ref
        if not ref.startswith("@color/"):
            return None
        name = ref[len("@color/"):]
        if self._colors is None:
            self._colors = {}
            files = [p for p in self.paths
                     if re.search(r"/res/values[^/]*/[^/]+\.xml$", p)]
            for p in sorted(files, key=lambda x: 0 if x.startswith(self.res_prefix) else 1):
                try:
                    root = ET.fromstring(self.read(p).decode("utf-8", "replace"))
                except Exception:
                    continue
                for node in root.iter():
                    if node.tag == "color" and node.get("name"):
                        self._colors[node.get("name")] = (node.text or "").strip()
        return self._colors.get(name)


def _svg_of(xml_bytes, res):
    """<vector> → SVG 字符串。只做属性映射，不重写 pathData。"""
    root = ET.fromstring(xml_bytes)
    vw = float(av(root, "viewportWidth") or re.sub(r"\D", "", av(root, "width", "320")) or 320)
    vh = float(av(root, "viewportHeight") or re.sub(r"\D", "", av(root, "height", "180")) or 180)
    out = ['<svg xmlns="http://www.w3.org/2000/svg" width="%g" height="%g" viewBox="0 0 %g %g">' %
           (vw, vh, vw, vh)]

    def walk(node):
        for child in node:
            tag = child.tag.split("}")[-1]
            if tag == "path":
                d = av(child, "pathData")
                if not d:
                    continue
                fill = res.color(av(child, "fillColor", "#000000")) or "#000000"
                alpha = av(child, "fillAlpha")
                extra = ' fill-opacity="%s"' % alpha if alpha else ""
                out.append('<path d="%s" fill="%s"%s/>' % (d, fill, extra))
            elif tag == "group":
                tx, ty = dp(av(child, "translateX", "0"), 1), dp(av(child, "translateY", "0"), 1)
                sx, sy = av(child, "scaleX", "1"), av(child, "scaleY", "1")
                tr = "translate(%s,%s)" % (tx, ty)
                if sx != "1" or sy != "1":
                    tr += " scale(%s,%s)" % (sx, sy)
                out.append('<g transform="%s">' % tr)
                walk(child)
                out.append("</g>")
            elif tag in ("clip-path",):
                continue
            else:
                walk(child)

    walk(root)
    out.append("</svg>")
    return "\n".join(out)


def _raster_of(xml_bytes, res, w, h):
    """<vector> → PIL 图，按目标框尺寸渲染（layer-list 的 item 会指定 w/h）。"""
    svg = _svg_of(xml_bytes, res)
    png = resvg_py.svg_to_bytes(svg_string=svg, width=w, height=h,
                                shape_rendering="geometric_precision")
    return Image.open(io.BytesIO(png)).convert("RGBA")


def _bitmap_of(path, res, w, h):
    raw = res.read(path)
    if path.lower().endswith(".xml"):
        return _raster_of(raw, res, w, h)
    im = Image.open(io.BytesIO(raw)).convert("RGBA")
    return im.resize((w, h), Image.LANCZOS) if im.size != (w, h) else im


def _gradient_layer(w, h, start, end, angle):
    """线性渐变。Android 的 angle：0=左→右，90=下→上。"""
    a = math.radians(float(angle or 0))
    dx, dy = math.cos(a), -math.sin(a)
    c0, c1 = _rgb(start), _rgb(end)
    buf = bytearray(w * h * 4)
    for y in range(h):
        ny = (y / (h - 1) - 0.5) if h > 1 else 0.0
        base = y * w * 4
        for x in range(w):
            nx = (x / (w - 1) - 0.5) if w > 1 else 0.0
            t = nx * dx + ny * dy + 0.5
            if t < 0:
                t = 0.0
            elif t > 1:
                t = 1.0
            i = base + x * 4
            for k in range(3):
                buf[i + k] = int(c0[k] + (c1[k] - c0[k]) * t + 0.5)
            buf[i + 3] = 255
    return Image.frombytes("RGBA", (w, h), bytes(buf))


def _layer_list(root, res, scale):
    """<layer-list> → PIL 图。按 Android 的 width/height/top/bottom/gravity 摆位。"""
    W = dp(av(root, "width"), scale, 0)
    H = dp(av(root, "height"), scale, 0)
    items = root.findall("item")

    # 根没写尺寸时，从 shape 的 <size> 或第一个带尺寸的 item 推断画布，
    # 否则 mornye 那种 160×90dp 的背景只铺了 1/4 画布。
    if not (W and H):
        for it in items:
            sh = it.find("shape")
            if sh is not None:
                size = sh.find("size")
                if size is not None:
                    W = W or dp(av(size, "width"), scale, 0)
                    H = H or dp(av(size, "height"), scale, 0)
            if not W:
                W = dp(av(it, "width"), scale, 0)
            if not H:
                H = dp(av(it, "height"), scale, 0)
            if W and H:
                break
    W, H = W or OUT_W, H or OUT_H
    canvas = Image.new("RGBA", (W, H), (0, 0, 0, 0))

    for it in items:
        shape = it.find("shape")
        bitmap = it.find("bitmap")
        ref = av(it, "drawable")
        if bitmap is not None:
            ref = ref or av(bitmap, "src")
        solid = grad = None
        if shape is not None:
            solid = shape.find("solid")
            grad = shape.find("gradient")

        left = dp(av(it, "left"), scale, 0)
        right = dp(av(it, "right"), scale, 0)
        top = dp(av(it, "top"), scale, 0)
        bottom = dp(av(it, "bottom"), scale, 0)
        iw0 = dp(av(it, "width"), scale, 0)
        ih0 = dp(av(it, "height"), scale, 0)
        path = res.drawable(ref)
        if not iw0 and (left or right):
            iw0 = W - left - right
        if not ih0 and (top or bottom):
            ih0 = H - top - bottom
        if not iw0 or not ih0:
            if path and path.endswith(".xml"):
                try:
                    v = ET.fromstring(res.read(path))
                    iw0 = iw0 or int(float(av(v, "viewportWidth", av(v, "width", "320"))) * scale)
                    ih0 = ih0 or int(float(av(v, "viewportHeight", av(v, "height", "180"))) * scale)
                except Exception:
                    pass
            iw0, ih0 = iw0 or W, ih0 or H
        iw, ih = iw0, ih0

        grav = av(it, "gravity", "") or ""
        if bitmap is not None and not grav:
            grav = av(bitmap, "gravity", "") or ""
        # 精确匹配：center_horizontal 只管水平，别让它把垂直也居中（Lantern 图标在上、文字在下）
        if "center_horizontal" in grav or grav == "center":
            x = (W - iw) // 2
        else:
            x = left
        if "center_vertical" in grav or grav == "center":
            y = (H - ih) // 2
        elif "bottom" in grav:
            y = H - ih - bottom
        else:
            y = top

        if grad is not None:
            layer = _gradient_layer(iw, ih,
                                    res.color(av(grad, "startColor")) or "#ffffff",
                                    res.color(av(grad, "endColor")) or "#000000",
                                    av(grad, "angle", "0"))
        elif solid is not None:
            color = res.color(av(solid, "color"))
            layer = Image.new("RGBA", (iw, ih), _rgb(color) + (255,)) if color else None
        elif path:
            layer = _bitmap_of(path, res, iw, ih)
        else:
            continue
        if layer is None:
            continue
        canvas.paste(layer, (x, y), layer)

    if (W, H) != (OUT_W, OUT_H):
        canvas = canvas.resize((OUT_W, OUT_H), Image.LANCZOS)
    return canvas


def render_banner(paths, xml_path, fetch, out_path, scale=2):
    """渲染一个 Leanback 横幅；返回输出 PNG 的 (宽, 高)。"""
    prefix = xml_path.rpartition("/res/")[0]
    prefix = prefix + "/" if prefix else ""
    res = Resolver(set(paths), fetch, prefix)
    data = res.read(xml_path)
    root = ET.fromstring(data)
    tag = root.tag.split("}")[-1]
    if tag == "vector":
        # vector 的 viewport 单位已经是 xhdpi 像素（160dp ↔ 320 单位），
        # 要输出 2x xhdpi 就按 viewport×scale，而不是按 width(dp)×scale。
        W = int(float(av(root, "viewportWidth", 320)) * scale)
        H = int(float(av(root, "viewportHeight", 180)) * scale)
        img = _raster_of(data, res, W, H)
    elif tag == "layer-list":
        img = _layer_list(root, res, scale)
    else:
        raise ValueError("unsupported banner root: %s" % tag)
    if img.mode == "RGBA":
        bg = Image.new("RGB", img.size, (255, 255, 255))
        bg.paste(img, mask=img.split()[3])
        img = bg
    import os
    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    img.save(out_path, optimize=True)
    return img.size
