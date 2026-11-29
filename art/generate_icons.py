# -*- coding: utf-8 -*-
"""Generate the OpenAPK TV icon set.

Pipeline:
    art/logo.svg       --(Chrome headless, 一次性)-->  art/source/logo-1024.png
    art/logo-mark.svg  --(Chrome headless, 一次性)-->  art/source/logo-mark-1024.png

    logo-1024.png     --(本脚本, PIL)-->  mipmap-*/ic_launcher.png       （绿底徽标）
    logo-mark-1024.png --(本脚本, PIL)-->  drawable-*/banner.png          （标识 + 字标）
                                          art/source/banner-16x9-lockup.png

    两份 logo 是两份真源：launcher 用带绿圆底的徽标（桌面缩到 48dp 仍认得出），
    banner / 目录封面用顶栏那块白壳绿脸标识 + 「OpenAPK TV」字标，跟着首页左上角走。

Chrome 命令（改 svg 后重跑一次，透明底必须加 --default-background-color）：
    "/c/Program Files/Google/Chrome/Application/chrome.exe" --headless=new \
      --disable-gpu --hide-scrollbars --force-device-scale-factor=2 \
      --default-background-color=00000000 --window-size=620,542 \
      --screenshot="D:/tmp/logo-mark2x.png" \
      "file:///<repo>/art/logo-mark.svg"

Logo 是全彩渐变（#51D66C → #26C47E → #167F91），不再做单色化处理；
浅色主题下靠亮度对比也能看清，所以不再产出 mark.png / mark_dark.png。

Usage: python art/generate_icons.py
"""
from PIL import Image, ImageDraw, ImageFont
import os

ART = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(ART)
RES = os.path.join(ROOT, "app", "src", "main", "res")
SRC = os.path.join(ART, "source", "logo-1024.png")
MARK = os.path.join(ART, "source", "logo-mark-1024.png")   # 顶栏品牌块（白壳绿脸），banner 用这份
FONT = os.path.join(RES, "font", "geist.ttf")
PREVIEW = os.path.join(ART, "rebrand-preview")
os.makedirs(PREVIEW, exist_ok=True)

NAME = "OpenAPK TV"
ICON_BG = (10, 10, 12, 255)          # 启动器图标底色，沿用旧版的近黑
BANNER_TOP = (30, 39, 58, 255)       # banner 竖向渐变，与旧版一致
BANNER_BOTTOM = (19, 25, 36, 255)

LAUNCHER = [("mdpi", 80), ("hdpi", 120), ("xhdpi", 160),
            ("xxhdpi", 240), ("xxxhdpi", 320)]
BANNER = [("mdpi", 160, 90), ("hdpi", 240, 135), ("xhdpi", 320, 180),
          ("xxhdpi", 480, 270), ("xxxhdpi", 640, 360)]

def load_logo():
    """Trim the transparent padding so the mark is optically centred later."""
    im = Image.open(SRC).convert("RGBA")
    box = im.getchannel("A").getbbox()
    if not box:
        raise SystemExit("logo-1024.png 是全透明的，检查 Chrome 渲染参数")
    return im.crop(box)


def fit_square(img, size, bg, ratio=0.80):
    tw = th = int(size * ratio)
    scale = min(tw / img.width, th / img.height)
    nw, nh = max(1, int(img.width * scale)), max(1, int(img.height * scale))
    small = img.resize((nw, nh), Image.LANCZOS)
    canvas = Image.new("RGBA", (size, size), bg)
    canvas.paste(small, ((size - nw) // 2, (size - nh) // 2), small)
    return canvas


def load_mark():
    """顶栏 / 启动页那个品牌块（art/logo-mark.svg：白壳 + 屏内绿脸），
    和 launcher 的绿底徽标是两份真源，banner 要跟的是这一份。"""
    im = Image.open(MARK).convert("RGBA")
    box = im.getchannel("A").getbbox()
    if not box:
        raise SystemExit("logo-mark-1024.png 是全透明的，检查 Chrome 渲染参数")
    return im.crop(box)


def tight_text(draw, xy, text, font, tracking):
    """Geist 是可变字重，PIL 没有 letter-spacing：
    逐字画、每个字后面补一个负位移，模拟 App 里 T() 的 tight=true（-0.02em）。"""
    x, y = xy
    for ch in text:
        draw.text((x, y), ch, font=font, fill=(255, 255, 255, 255), anchor="lm")
        x += draw.textlength(ch, font=font) + tracking
    return x - tracking


def banner_bg(W, H):
    """竖向渐变底（#1E273A → #131924）：比 launcher 的近黑柔一档，
    深蓝底色在电视首页的深灰卡面上不会糊成一块死黑。"""
    canvas = Image.new("RGBA", (W, H))
    d = ImageDraw.Draw(canvas)
    for y in range(H):
        t = y / max(1, H - 1)
        d.line([(0, y), (W, y)], fill=tuple(
            int(a + (b - a) * t) for a, b in zip(BANNER_TOP, BANNER_BOTTOM)))
    return canvas


def icon_banner(img, W, H, ratio=0.42):
    """16:9 横版：与首页左上角那条品牌块同一套排法 —— 白壳绿脸标识 + 「OpenAPK TV」字标，
    标在左、字在右、整组水平居中，底色用 launcher 的近黑 ICON_BG。

    尺寸全按 banner 高度换算（k = H/180）：标识高 0.42H，字上限 0.54 倍标识高、
    间距 0.22 倍标识高 —— 比例取自顶栏（36dp 标识 / 10dp 间距 / 17sp 字）。
    顶栏那条是按 1152dp 宽排的，横版只有 16:9，照搬会顶出画布，
    所以字会按剩余宽度往下收，收到能整组居中为止。"""
    k = H / 180.0
    canvas = banner_bg(W, H)
    draw = ImageDraw.Draw(canvas)

    mark_h = int(ratio * H)
    scale = mark_h / img.height
    mark_w = max(1, int(img.width * scale))
    mark = img.resize((mark_w, mark_h), Image.LANCZOS)

    gap = int(mark_h * 0.22)
    avail = W - int(24 * k) * 2 - mark_w - gap
    size = max(8, int(mark_h * 0.54))
    while size > 8:
        font = ImageFont.truetype(FONT, size)
        font.set_variation_by_name("Bold")
        tracking = -size * 0.02
        text_w = sum(draw.textlength(c, font=font) for c in NAME) + tracking * (len(NAME) - 1)
        if text_w <= avail:
            break
        size -= 1

    # 字标先单独画到透明图层再按墨迹裁边：anchor 量出来的是行框（含 ascent/descent），
    # 直接对行框居中的话「OpenAPK TV」这种没有下伸的字会整体偏高，和标识不同心。
    pad = int(size * 0.6)
    layer = Image.new("RGBA", (int(text_w) + pad * 2, size * 3), (0, 0, 0, 0))
    tight_text(ImageDraw.Draw(layer), (pad, size * 1.5), NAME, font, tracking)
    ink = layer.crop(layer.getchannel("A").getbbox())

    total = mark_w + gap + ink.width
    left = max(int(12 * k), int((W - total) / 2))

    canvas.paste(mark, (left, (H - mark_h) // 2), mark)
    canvas.paste(ink, (left + mark_w + gap, (H - ink.height) // 2), ink)
    return canvas


def preview(logo, launcher, banner):
    W, H = 1000, 300
    out = Image.new("RGB", (W, H), (246, 246, 248))
    d = ImageDraw.Draw(out)
    d.text((20, 12), "OpenAPK TV icon set", font=ImageFont.truetype(FONT, 20), fill=(30, 30, 34))
    d.rounded_rectangle((20, 50, W - 20, 280), radius=12, fill=(20, 20, 22))
    x = 40
    for im, caption in ((banner.convert("RGBA"), "banner 320x180"),
                        (launcher, "launcher 320")):
        target_h = 130
        scale = target_h / im.height
        thumb = im.resize((int(im.width * scale), target_h), Image.LANCZOS)
        out.paste(thumb, (x, 80), thumb)
        d.text((x, 228), caption, font=ImageFont.truetype(FONT, 13), fill=(200, 200, 206))
        x += thumb.width + 40
    p = os.path.join(PREVIEW, "openapk-tv-icons.png")
    out.save(p)
    return p


def main():
    logo = load_logo()
    mark = load_mark()
    print("logo:", logo.size, "from", SRC)
    print("mark:", mark.size, "from", MARK)

    for density, size in LAUNCHER:
        folder = os.path.join(RES, "mipmap-" + density)
        os.makedirs(folder, exist_ok=True)
        fit_square(logo, size, ICON_BG).convert("RGB").save(
            os.path.join(folder, "ic_launcher.png"))

    # 桌面横幅与目录封面同一套排法：白壳绿脸标识 + 「OpenAPK TV」字标
    for density, W, H in BANNER:
        folder = os.path.join(RES, "drawable-" + density)
        os.makedirs(folder, exist_ok=True)
        icon_banner(mark, W, H).convert("RGB").save(
            os.path.join(folder, "banner.png"))

    # 16:9 横版（1280×720）：目录卡片 / 详情页封面用它。
    # 文件名带 lockup：App 的图片缓存按 URL 做 key，换图必须换名，否则老设备继续用旧图。
    hi = icon_banner(mark, 1280, 720).convert("RGB")
    hi.save(os.path.join(ART, "source", "banner-16x9-lockup.png"))
    print("16:9 banner:", hi.size)

    print("preview:", preview(mark, fit_square(logo, 320, ICON_BG),
                              icon_banner(mark, 320, 180)))
    print("generated: %d launchers + %d banners" % (len(LAUNCHER), len(BANNER)))


if __name__ == "__main__":
    main()
