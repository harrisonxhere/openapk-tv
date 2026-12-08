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
import os
import re
import xml.etree.ElementTree as ET

from PIL import Image, ImageDraw
import resvg_py

A = "{http://schemas.android.com/apk/res/android}"
DENSITY = ("xxxhdpi", "xxhdpi", "xhdpi", "hdpi", "mdpi", "ldpi", "nodpi", "anydpi")
DRAW_EXT = ("png", "webp", "jpg", "jpeg", "xml")
OUT_W, OUT_H = 640, 360

# @color/xxx 的解析范围：只读颜色定义文件，别把翻译串拖进来
COLOR_FILE = re.compile(r"/res/values[^/]*/(?:colors?|color_[^/]*)\.xml$", re.I)
MAX_COLOR_FILES = 12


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
        m = re.match(r"@(drawable|mipmap|raw)/", ref or "")
        if not m:
            return None
        kind = m.group(1)
        name = ref.split("/", 1)[1]
        hits = [p for p in self.paths
                if re.search(r"/res/%s(?:-[^/]+)?/%s\.(?:%s)$" %
                             (kind, re.escape(name), "|".join(DRAW_EXT)), p, re.I)]
        return sorted(hits, key=self._rank)[0] if hits else None

    def color(self, ref):
        if not ref:
            return None
        if ref.startswith("#"):
            return ref
        if ref.startswith("@android:color/"):
            return {"white": "#FFFFFFFF", "black": "#FF000000",
                    "transparent": "#00000000"}.get(ref.rsplit("/", 1)[-1])
        if not ref.startswith("@color/"):
            return None
        name = ref[len("@color/"):]
        if self._colors is None:
            self._colors = {}
            # 只认 values*/colors.xml 这类文件。**不能**扫 values-*/ 下的所有 xml：
            # strings_*.xml 有几百个翻译文件，逐个下载解析会让一个 @color/xxx 挂十几分钟
            # （2026-12-06 卡在 adaway 的 tv_banner.xml，20 分钟只走完 51 个仓库）。
            files = [p for p in self.paths if COLOR_FILE.search(p)]
            files.sort(key=lambda x: (0 if x.startswith(self.res_prefix) else 1,
                                      0 if "/res/values/" in x else 1, x))
            for p in files[:MAX_COLOR_FILES]:
                try:
                    root = ET.fromstring(self.read(p).decode("utf-8", "replace"))
                except Exception:
                    continue
                for node in root.iter():
                    if node.tag == "color" and node.get("name"):
                        self._colors[node.get("name")] = (node.text or "").strip()
        return self._colors.get(name)


def _inline_gradient(path_node, res, vw, vh, gid):
    """<path><aapt:attr name="android:fillColor"><gradient .../></aapt:attr></path> → SVG def。

    现代 adaptive icon 的背景几乎都用这种内联渐变，只读 android:fillColor 属性会拿到
    None，退成黑色 —— HydraVPN 那种「黑底黑图」就是这么来的。
    """
    grad = None
    for ch in path_node:
        # <aapt:attr name="..."> 的 name 是**不带命名空间**的属性，av() 读不到
        if ch.tag.split("}")[-1] != "attr" or (ch.get("name") or av(ch, "name")) != "android:fillColor":
            continue
        for g in ch:
            if g.tag.split("}")[-1] == "gradient":
                grad = g
                break
    if grad is None:
        return None

    stops = []
    for it in grad:
        if it.tag.split("}")[-1] != "item":
            continue
        try:
            off = float(av(it, "offset", "0"))
        except ValueError:
            off = 0.0
        stops.append((off, _svg_color(res.color(av(it, "color")) or "#000000")))
    if not stops:
        stops = [(0.0, _svg_color(res.color(av(grad, "startColor")) or "#000000")),
                 (1.0, _svg_color(res.color(av(grad, "endColor")) or "#ffffff"))]
    stop_svg = "".join('<stop offset="%g" stop-color="%s"/>' % (o, c) for o, c in stops)

    kind = av(grad, "type", "linear")
    ident = "g%d" % gid
    if kind == "radial":
        cx = float(av(grad, "centerX", vw / 2) or vw / 2)
        cy = float(av(grad, "centerY", vh / 2) or vh / 2)
        r = float(av(grad, "gradientRadius", max(vw, vh) / 2) or max(vw, vh) / 2)
        return ('<radialGradient id="%s" gradientUnits="userSpaceOnUse" cx="%g" cy="%g" r="%g">'
                '%s</radialGradient>' % (ident, cx, cy, r, stop_svg))
    if av(grad, "startX") is not None or av(grad, "endX") is not None:
        x1, y1 = float(av(grad, "startX", 0) or 0), float(av(grad, "startY", 0) or 0)
        x2, y2 = float(av(grad, "endX", vw) or vw), float(av(grad, "endY", 0) or 0)
    else:
        # 只给了 angle：Android 里 0=左→右、90=下→上，投影到视口对角线
        a = math.radians(float(av(grad, "angle", "0") or 0))
        dx, dy = math.cos(a), -math.sin(a)
        x1, y1 = vw / 2 - dx * vw / 2, vh / 2 - dy * vh / 2
        x2, y2 = vw / 2 + dx * vw / 2, vh / 2 + dy * vh / 2
    return ('<linearGradient id="%s" gradientUnits="userSpaceOnUse" x1="%g" y1="%g" x2="%g" y2="%g">'
            '%s</linearGradient>' % (ident, x1, y1, x2, y2, stop_svg))


def _svg_color(s):
    """Android 的 #AARRGGBB → SVG 认的 rgba()。

    resvg 按 SVG 规范把 8 位 hex 当 #RRGGBBAA，直接用 Android 的写法会得到
    「几乎全透明」——HydraVPN 图标背景就是这么消失的。
    """
    if not s or not str(s).startswith("#"):
        return s
    h = str(s)[1:]
    if len(h) == 8:
        a = int(h[0:2], 16) / 255.0
        return "rgba(%d,%d,%d,%.3f)" % (int(h[2:4], 16), int(h[4:6], 16), int(h[6:8], 16), a)
    if len(h) == 4:
        a = int(h[0], 16) / 15.0
        return "rgba(%d,%d,%d,%.3f)" % (int(h[1] * 2, 16), int(h[2] * 2, 16), int(h[3] * 2, 16), a)
    return s


def _svg_of(xml_bytes, res):
    """<vector> → SVG 字符串。只做属性映射，不重写 pathData。"""
    root = ET.fromstring(xml_bytes)
    vw = float(av(root, "viewportWidth") or re.sub(r"\D", "", av(root, "width", "320")) or 320)
    vh = float(av(root, "viewportHeight") or re.sub(r"\D", "", av(root, "height", "180")) or 180)
    defs = []
    out = []

    def walk(node):
        for child in node:
            tag = child.tag.split("}")[-1]
            if tag == "path":
                d = av(child, "pathData")
                if not d:
                    continue
                # Android 的 path 默认**不填充**；缺 fillColor 时当黑色会糊成一团
                # （HydraVPN 的图标就是这么变成黑圆块的）。
                fill = _svg_color(res.color(av(child, "fillColor"))) or "none"
                g = _inline_gradient(child, res, vw, vh, len(defs) + 1)
                if g:
                    defs.append(g)
                    fill = "url(#g%d)" % len(defs)
                alpha = av(child, "fillAlpha")
                extra = ' fill-opacity="%s"' % alpha if alpha else ""
                stroke = _svg_color(res.color(av(child, "strokeColor")))
                if stroke:
                    extra += ' stroke="%s" stroke-width="%s"' % (
                        stroke, av(child, "strokeWidth", "1"))
                out.append('<path d="%s" fill="%s"%s/>' % (d, fill, extra))
            elif tag == "group":
                # Android VectorDrawable 的 group 变换顺序（对应 matrix 乘法）：
                #   T(tx+px,ty+py) * R(rotate) * S(sx,sy) * T(-px,-py)
                # 即「先把 pivot 移到原点 → 缩放/旋转 → 移回 pivot 再平移」。
                # 忽略 pivot 会让以中心缩放的图标整体偏到左上（AirPlay Server 的
                # banner 内层 group pivot=480,480 就是这种情况）。
                px, py = dp(av(child, "pivotX", "0"), 1), dp(av(child, "pivotY", "0"), 1)
                tx, ty = dp(av(child, "translateX", "0"), 1), dp(av(child, "translateY", "0"), 1)
                sx, sy = av(child, "scaleX", "1"), av(child, "scaleY", "1")
                rot = av(child, "rotate", "0")
                tr = "translate(%s,%s)" % (tx + px, ty + py)
                if rot != "0":
                    tr += " rotate(%s)" % rot
                if sx != "1" or sy != "1":
                    tr += " scale(%s,%s)" % (sx, sy)
                if px or py:
                    tr += " translate(%s,%s)" % (-px, -py)
                out.append('<g transform="%s">' % tr)
                walk(child)
                out.append("</g>")
            elif tag in ("clip-path",):
                continue
            else:
                walk(child)

    walk(root)
    head = '<svg xmlns="http://www.w3.org/2000/svg" width="%g" height="%g" viewBox="0 0 %g %g">' % (
        vw, vh, vw, vh)
    if defs:
        head += "<defs>%s</defs>" % "".join(defs)
    return "\n".join([head] + out + ["</svg>"])


def _raster_of(xml_bytes, res, w, h):
    """<vector> → PIL 图，按目标框尺寸渲染（layer-list 的 item 会指定 w/h）。"""
    svg = _svg_of(xml_bytes, res)
    png = resvg_py.svg_to_bytes(svg_string=svg, width=w, height=h,
                                shape_rendering="geometric_precision")
    return Image.open(io.BytesIO(png)).convert("RGBA")


def _bitmap_of(path, res, w, h):
    raw = res.read(path)
    if path.lower().endswith(".xml"):
        # adaptive icon 的背景经常是 <shape>，不能一律当 vector 走 _svg_of（会得到空白）
        root = ET.fromstring(raw)
        tag = root.tag.split("}")[-1]
        if tag == "vector":
            return _raster_of(raw, res, w, h)
        if tag == "shape":
            return _shape_image(root, w, h, res, 2)
        if tag == "layer-list":
            img = _layer_list(root, res, 2)
            return img.resize((w, h), Image.LANCZOS) if img.size != (w, h) else img
        if tag == "bitmap":
            p = res.drawable(av(root, "src"))
            return _bitmap_of(p, res, w, h) if p else None
        raise ValueError("unsupported drawable root: %s" % tag)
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
        elif ref and ref.startswith("@color/"):
            # <item android:drawable="@color/xxx"/> 是「一块纯色」图层
            color = res.color(ref)
            layer = Image.new("RGBA", (iw, ih), _rgb(color) + (255,)) if color else None
        elif path:
            layer = _bitmap_of(path, res, iw, ih)
        else:
            continue
        if layer is None:
            continue
        # <shape android:shape="oval"> 是圆/椭圆，不是方框；带 <corners> 的矩形要切圆角。
        # 不处理的话 cleanmytv 那种「navy 底 + 红色圆点」会画成红色方块。
        if shape is not None:
            kind = av(shape, "shape", "rectangle")
            radius = 0
            corners = shape.find("corners")
            if corners is not None:
                radius = min(dp(av(corners, "radius"), scale, 0), min(iw, ih) // 2)
            if kind == "oval" or radius:
                mask = Image.new("L", (iw, ih), 0)
                d = ImageDraw.Draw(mask)
                if kind == "oval":
                    d.ellipse([0, 0, iw - 1, ih - 1], fill=255)
                else:
                    d.rounded_rectangle([0, 0, iw - 1, ih - 1], radius=radius, fill=255)
                layer.putalpha(mask)
        canvas.paste(layer, (x, y), layer)

    if (W, H) != (OUT_W, OUT_H):
        canvas = canvas.resize((OUT_W, OUT_H), Image.LANCZOS)
    return canvas


def _shape_image(shape_root, w, h, res, scale):
    """单个 <shape> → 图层。oval 是椭圆，带 <corners> 的矩形切圆角。"""
    solid = shape_root.find("solid")
    grad = shape_root.find("gradient")
    if grad is not None:
        img = _gradient_layer(w, h,
                              res.color(av(grad, "startColor")) or "#ffffff",
                              res.color(av(grad, "endColor")) or "#000000",
                              av(grad, "angle", "0"))
    elif solid is not None:
        c = res.color(av(solid, "color"))
        if not c:
            return None
        img = Image.new("RGBA", (w, h), _rgb(c) + (255,))
    else:
        return None
    kind = av(shape_root, "shape", "rectangle")
    radius = 0
    corners = shape_root.find("corners")
    if corners is not None:
        radius = min(dp(av(corners, "radius"), scale, 0), min(w, h) // 2)
    if kind == "oval" or radius:
        mask = Image.new("L", (w, h), 0)
        d = ImageDraw.Draw(mask)
        if kind == "oval":
            d.ellipse([0, 0, w - 1, h - 1], fill=255)
        else:
            d.rounded_rectangle([0, 0, w - 1, h - 1], radius=radius, fill=255)
        img.putalpha(mask)
    return img


def render_icon(paths, xml_path, fetch, out_path, size=256):
    """把矢量 launcher 图标渲染成 size×size 的 PNG。

    - `<adaptive-icon>`：背景 + 前景各画一层，再裁掉 108dp 画布四周 18dp 安全区
    - `<vector>`：直接按 viewport 比例渲染到目标尺寸（24dp 的小图标也能放大不糊）
    """
    prefix = xml_path.rpartition("/res/")[0]
    prefix = prefix + "/" if prefix else ""
    res = Resolver(set(paths), fetch, prefix)
    data = res.read(xml_path)
    root = ET.fromstring(data)
    tag = root.tag.split("}")[-1]

    if tag == "adaptive-icon":
        canvas = Image.new("RGBA", (108, 108), (0, 0, 0, 0))
        bg = root.find("background")
        fg = root.find("foreground")
        bref = av(bg, "drawable") if bg is not None else None
        if bref and bref.startswith("@color/"):
            c = res.color(bref)
            if c:
                canvas.paste(Image.new("RGBA", (108, 108), _rgb(c) + (255,)), (0, 0))
        elif bref:
            p = res.drawable(bref)
            if p:
                canvas.alpha_composite(_bitmap_of(p, res, 108, 108))
        fref = av(fg, "drawable") if fg is not None else None
        p = res.drawable(fref) if fref else None
        if p:
            canvas.alpha_composite(_bitmap_of(p, res, 108, 108))
        m = 18          # 108dp 画布里 72dp 是可见安全区
        canvas = canvas.crop((m, m, 108 - m, 108 - m))
    elif tag == "vector":
        canvas = _raster_of(data, res, size, size)
    elif tag == "layer-list":
        canvas = _layer_list(root, res, 2)
    elif tag == "bitmap":
        # mipmap-anydpi/ic_launcher.xml 常是 <bitmap android:src="@drawable/...">，
        # 本质还是位图，直接取 src 缩放
        p = res.drawable(av(root, "src"))
        if not p:
            raise ValueError("bitmap without src")
        canvas = _bitmap_of(p, res, size, size)
    elif tag == "animated-vector":
        p = res.drawable(av(root, "drawable"))
        if not p or not p.endswith(".xml"):
            raise ValueError("animated-vector without drawable")
        canvas = _raster_of(res.read(p), res, size, size)
    elif tag == "shape":
        canvas = _shape_image(root, size, size, res, 2)
    else:
        raise ValueError("unsupported icon root: %s" % tag)
    if canvas is None:
        raise ValueError("empty icon")
    if canvas.size != (size, size):
        canvas = canvas.resize((size, size), Image.LANCZOS)
    # 全透明 / 纯白等于没画出来：宁可不要图标，也别在列表里放一个白方块
    if canvas.split()[3].getextrema()[1] == 0:
        raise ValueError("blank transparent icon")
    rgb = canvas.convert("RGB")
    if all(lo == hi for lo, hi in rgb.getextrema()) and rgb.getextrema()[0][0] >= 240:
        raise ValueError("blank white icon")
    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    canvas.save(out_path, "PNG", optimize=True)
    return canvas.size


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
    elif tag == "shape":
        # 不少仓库的 tv_banner.xml 根节点直接就是 <shape>，没有 layer-list 包一层
        size = root.find("size")
        w = dp(av(size, "width"), scale, 0) if size is not None else 0
        h = dp(av(size, "height"), scale, 0) if size is not None else 0
        img = _shape_image(root, w or OUT_W, h or OUT_H, res, scale)
        if img is None:
            raise ValueError("empty shape banner")
    elif tag == "inset":
        # <inset> 只负责把子 drawable 缩进，横幅场景忽略缩进量、按整幅渲染
        child = next(iter(root), None)
        ct = child.tag.split("}")[-1] if child is not None else ""
        if ct == "shape":
            img = _shape_image(child, OUT_W, OUT_H, res, scale)
        elif ct == "vector":
            img = _raster_of(ET.tostring(child), res, OUT_W, OUT_H)
        else:
            raise ValueError("unsupported inset child: %s" % ct)
        if img is None:
            raise ValueError("empty inset banner")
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
