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
import re
import xml.etree.ElementTree as ET

from PIL import Image
import resvg_py

A = "{http://schemas.android.com/apk/res/android}"
DENSITY = ("xxxhdpi", "xxhdpi", "xhdpi", "hdpi", "mdpi", "ldpi", "nodpi", "anydpi")
DRAW_EXT = (".xml", ".png", ".webp", ".jpg", ".jpeg")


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


class Resolver:
    """在仓库的 tree 路径里解析 @drawable/xxx 与 @color/xxx。"""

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

    def drawable(self, ref):
        if not ref or not ref.startswith("@drawable/"):
            return None
        name = ref[len("@drawable/"):]
        base = self.res_prefix + "res/drawable"
        for d in DENSITY:
            for ext in DRAW_EXT:
                p = "%s-%s/%s%s" % (base, d, name, ext)
                if p in self.paths:
                    return p
        for ext in DRAW_EXT:
            p = "%s/%s%s" % (base, name, ext)
            if p in self.paths:
                return p
        return None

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
            for p in self.paths:
                if not re.match(re.escape(self.res_prefix) + r"res/values[^/]*/[^/]+\.xml$", p):
                    continue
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
    out = ['<svg xmlns="http://www.w3.org/2000/svg" width="%g" height="%g" viewBox="0 0 %g %g">' % (vw, vh, vw, vh)]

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
            elif tag in ("clip-path", "path"):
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


def _layer_list(root, res, scale):
    """<layer-list> → PIL 图。按 Android 的 width/height/top/bottom/gravity 摆位。"""
    W = dp(av(root, "width"), scale, 640)
    H = dp(av(root, "height"), scale, 360)
    items = root.findall("item")
    for it in items:
        shape = it.find("shape")
        if shape is not None:
            size = shape.find("size")
            if size is not None:
                W = dp(av(size, "width"), scale, W)
                H = dp(av(size, "height"), scale, H)
            break
    canvas = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    for it in items:
        ref = av(it, "drawable")
        shape = it.find("shape")
        color = None
        if shape is not None:
            solid = shape.find("solid")
            color = res.color(av(solid, "color")) if solid is not None else None
        path = res.drawable(ref)
        iw0 = dp(av(it, "width"), scale, 0)
        ih0 = dp(av(it, "height"), scale, 0)
        if not iw0 or not ih0:
            if path and path.endswith(".xml"):
                v = ET.fromstring(res.read(path))
                iw0 = iw0 or int(float(av(v, "viewportWidth", av(v, "width", "320"))) * scale)
                ih0 = ih0 or int(float(av(v, "viewportHeight", av(v, "height", "180"))) * scale)
            else:
                iw0, ih0 = iw0 or W, ih0 or H
        iw, ih = iw0, ih0
        grav = av(it, "gravity", "") or ""
        if "center_horizontal" in grav or "center" == grav:
            x = (W - iw) // 2
        else:
            x = dp(av(it, "left"), scale, 0)
        if "center_vertical" in grav or "center" == grav:
            y = (H - ih) // 2
        elif "bottom" in grav:
            y = H - ih - dp(av(it, "bottom"), scale, 0)
        else:
            y = dp(av(it, "top"), scale, 0)
        if color:
            layer = Image.new("RGBA", (iw, ih), color)
        elif path:
            layer = _bitmap_of(path, res, iw, ih)
        else:
            continue
        canvas.paste(layer, (x, y), layer)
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
