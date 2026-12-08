#!/usr/bin/env python3
# DEPRECATED для релиза: официальные иконки собираются из
# icon_src/official_icon_512.png через gen_icon_official.py.
# Этот файл оставлен как история векторного мастера; не перезаписывайте им
# mipmap-* и play_store_512.png.
"""Иконки JB VPN v2: один и тот же щит с монограммой JB — векторно.

Дизайн задаётся один раз в SVG (1024x1024) и используется:
  * legacy-иконки  mipmap-*/ic_launcher(.png|_round.png)  — рендер из SVG;
  * adaptive-фон   drawable/ic_launcher_background.xml     — тот же градиент;
  * adaptive-щит   drawable/ic_shield_foreground.xml       — вектор (без пикселей);
  * логотип в UI   drawable-nodpi/logo_jb.webp             — 512 px из SVG;
  * play store     icon_src/play_store_512.png.

Кнопка подключения в приложении (ShieldButton.kt) рисует ТУ ЖЕ геометрию и те же
буквы (пути ниже печатаются в JB_PATH_DATA), поэтому иконка и кнопка совпадают.
"""
import os
from fontTools.ttLib import TTFont
from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from fontTools.pens.boundsPen import BoundsPen

ROOT = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(os.path.dirname(ROOT), "app", "src", "main", "res")
FONT = "/usr/share/fonts/truetype/liberation/LiberationSans-Bold.ttf"

CYAN = "#2BE4FF"
BLUE = "#38BDF8"
VIOLET = "#A855F7"
BG_TOP = "#070312"
BG_BOT = "#000000"

# --- щит: та же геометрия, что в ShieldButton.kt (доли от стороны) -----------
def shield_path(w=1024.0, h=1024.0, inset=0.0):
    L, R = (0.095 + inset) * w, (0.905 - inset) * w
    T, B = (0.085 + inset) * h, (0.955 - inset) * h
    c = 0.115 * w
    sh = 0.50 * h
    return (
        f"M{L:.1f},{T + c:.1f} "
        f"Q{L:.1f},{T:.1f} {L + c:.1f},{T:.1f} "
        f"L{R - c:.1f},{T:.1f} "
        f"Q{R:.1f},{T:.1f} {R:.1f},{T + c:.1f} "
        f"L{R:.1f},{sh:.1f} "
        f"C{R:.1f},{0.73 * h:.1f} {0.78 * w:.1f},{0.87 * h:.1f} {0.5 * w:.1f},{B:.1f} "
        f"C{0.22 * w:.1f},{0.87 * h:.1f} {L:.1f},{0.73 * h:.1f} {L:.1f},{sh:.1f} Z"
    )


def jb_path(target_h=392.0, cx=512.0, cy=470.0):
    """Монограмма JB одним path: буквы из LiberationSans-Bold, вписаны в target_h."""
    f = TTFont(FONT)
    gs = f.getGlyphSet()
    upm = f["head"].unitsPerEm
    cmap = f.getBestCmap()
    track = -0.02 * upm
    glyphs = []
    x = 0.0
    for ch in "JB":
        name = cmap[ord(ch)]
        bp = BoundsPen(gs)
        gs[name].draw(bp)
        (x0, y0, x1, y1) = bp.bounds
        glyphs.append((name, x, x0, y0, x1, y1))
        x += gs[name].width + track
    bx0 = min(g[1] + g[2] for g in glyphs)
    bx1 = max(g[1] + g[4] for g in glyphs)
    by0 = min(g[3] for g in glyphs)
    by1 = max(g[5] for g in glyphs)
    s = target_h / float(by1 - by0)
    offx = cx - (bx0 + bx1) / 2.0 * s
    offy = cy + (by0 + by1) / 2.0 * s
    parts = []
    for (name, dx, _x0, _y0, _x1, _y1) in glyphs:
        pen = SVGPathPen(gs)
        tp = TransformPen(pen, (s, 0, 0, -s, offx + dx * s, offy))
        gs[name].draw(tp)
        parts.append(pen.getCommands())
    return " ".join(parts)


SHIELD = shield_path()
JB = jb_path()

ICON_SVG = f'''<svg xmlns="http://www.w3.org/2000/svg" width="1024" height="1024" viewBox="0 0 1024 1024">
  <defs>
    <linearGradient id="bg" x1="0" y1="0" x2="0.7" y2="1">
      <stop offset="0" stop-color="#05020D"/><stop offset="1" stop-color="#000000"/>
    </linearGradient>
    <radialGradient id="aura" cx="512" cy="500" r="760" gradientUnits="userSpaceOnUse">
      <stop offset="0" stop-color="#6D28D9" stop-opacity="0.55"/>
      <stop offset="0.6" stop-color="#4C1D95" stop-opacity="0.32"/>
      <stop offset="1" stop-color="#4C1D95" stop-opacity="0"/>
    </radialGradient>
    <linearGradient id="rim" x1="120" y1="90" x2="900" y2="960" gradientUnits="userSpaceOnUse">
      <stop offset="0" stop-color="#2BE4FF"/><stop offset="0.48" stop-color="#38BDF8"/>
      <stop offset="1" stop-color="#A855F7"/>
    </linearGradient>
    <linearGradient id="fill" x1="512" y1="56" x2="512" y2="988" gradientUnits="userSpaceOnUse">
      <stop offset="0" stop-color="#221A8F"/><stop offset="0.52" stop-color="#171063"/>
      <stop offset="1" stop-color="#0D0838"/>
    </linearGradient>
    <linearGradient id="jb" x1="330" y1="330" x2="720" y2="650" gradientUnits="userSpaceOnUse">
      <stop offset="0" stop-color="#45D6F5"/><stop offset="0.45" stop-color="#6FA8FF"/>
      <stop offset="1" stop-color="#A78BFA"/>
    </linearGradient>
    <filter id="glowWide" x="-60%" y="-60%" width="220%" height="220%">
      <feGaussianBlur stdDeviation="42"/>
    </filter>
    <filter id="glowMid" x="-50%" y="-50%" width="200%" height="200%">
      <feGaussianBlur stdDeviation="18"/>
    </filter>
    <filter id="glowText" x="-40%" y="-40%" width="180%" height="180%">
      <feGaussianBlur stdDeviation="20"/>
    </filter>
  </defs>
  <rect width="1024" height="1024" fill="url(#bg)"/>
  <rect width="1024" height="1024" fill="url(#aura)"/>
  <g>
    <path d="{SHIELD}" fill="url(#fill)"/>
    <path d="{SHIELD}" fill="none" stroke="url(#rim)" stroke-width="42" filter="url(#glowWide)" opacity="0.95"/>
    <path d="{SHIELD}" fill="none" stroke="url(#rim)" stroke-width="15" filter="url(#glowMid)" opacity="0.90"/>
    <path d="{SHIELD}" fill="none" stroke="url(#rim)" stroke-width="8"/>
    <path d="{SHIELD}" fill="none" stroke="#FFFFFF" stroke-opacity="0.18" stroke-width="2.2"/>
    <path d="{JB}" fill="url(#jb)" filter="url(#glowText)" opacity="0.60"/>
    <path d="{JB}" fill="url(#jb)"/>
  </g>
</svg>
'''

# adaptive foreground: тот же рисунок в 108x108, щит в safe-zone (66 из 108)
FG_SVG = f'''<svg xmlns="http://www.w3.org/2000/svg" width="108" height="108" viewBox="0 0 1024 1024">
  <defs>
    <radialGradient id="aura" cx="512" cy="500" r="760" gradientUnits="userSpaceOnUse">
      <stop offset="0" stop-color="#6D28D9" stop-opacity="0.55"/>
      <stop offset="0.6" stop-color="#4C1D95" stop-opacity="0.32"/>
      <stop offset="1" stop-color="#4C1D95" stop-opacity="0"/>
    </radialGradient>
    <linearGradient id="rim" x1="120" y1="90" x2="900" y2="960" gradientUnits="userSpaceOnUse">
      <stop offset="0" stop-color="#2BE4FF"/><stop offset="0.48" stop-color="#38BDF8"/>
      <stop offset="1" stop-color="#A855F7"/>
    </linearGradient>
    <linearGradient id="fill" x1="512" y1="56" x2="512" y2="988" gradientUnits="userSpaceOnUse">
      <stop offset="0" stop-color="#221A8F"/><stop offset="0.52" stop-color="#171063"/>
      <stop offset="1" stop-color="#0D0838"/>
    </linearGradient>
    <linearGradient id="jb" x1="330" y1="330" x2="720" y2="650" gradientUnits="userSpaceOnUse">
      <stop offset="0" stop-color="#45D6F5"/><stop offset="0.45" stop-color="#6FA8FF"/>
      <stop offset="1" stop-color="#A78BFA"/>
    </linearGradient>
    <filter id="glowWide" x="-60%" y="-60%" width="220%" height="220%">
      <feGaussianBlur stdDeviation="38"/>
    </filter>
    <filter id="glowMid" x="-50%" y="-50%" width="200%" height="200%">
      <feGaussianBlur stdDeviation="16"/>
    </filter>
    <filter id="glowText" x="-40%" y="-40%" width="180%" height="180%">
      <feGaussianBlur stdDeviation="18"/>
    </filter>
  </defs>
  <g transform="translate(512,512) scale(0.70) translate(-512,-512)">
    <rect x="-200" y="-200" width="1424" height="1424" fill="url(#aura)"/>
    <path d="{SHIELD}" fill="url(#fill)"/>
    <path d="{SHIELD}" fill="none" stroke="url(#rim)" stroke-width="42" filter="url(#glowWide)" opacity="0.95"/>
    <path d="{SHIELD}" fill="none" stroke="url(#rim)" stroke-width="15" filter="url(#glowMid)" opacity="0.90"/>
    <path d="{SHIELD}" fill="none" stroke="url(#rim)" stroke-width="8"/>
    <path d="{SHIELD}" fill="none" stroke="#FFFFFF" stroke-opacity="0.18" stroke-width="2.2"/>
    <path d="{JB}" fill="url(#jb)" filter="url(#glowText)" opacity="0.60"/>
    <path d="{JB}" fill="url(#jb)"/>
  </g>
</svg>
'''

ADAPTIVE_BG_SVG = f'''<svg xmlns="http://www.w3.org/2000/svg" width="108" height="108" viewBox="0 0 108 108">
  <defs><linearGradient id="g" x1="0" y1="0" x2="0.7" y2="1">
    <stop offset="0" stop-color="{BG_TOP}"/><stop offset="1" stop-color="{BG_BOT}"/>
  </linearGradient></defs>
  <rect width="108" height="108" fill="url(#g)"/>
</svg>
'''

LEGACY = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
ADAPTIVE = {"mdpi": 108, "hdpi": 162, "xhdpi": 216, "xxhdpi": 324, "xxxhdpi": 432}


def render():
    import cairosvg
    from PIL import Image, ImageDraw
    import io

    def png(svg, px):
        buf = cairosvg.svg2png(bytestring=svg.encode(), output_width=px, output_height=px)
        return Image.open(io.BytesIO(buf)).convert("RGBA")

    # legacy-иконки: рендер из 1024-мастера → чистое уменьшение
    master = png(ICON_SVG, 1024)
    circle = Image.new("L", (1024, 1024), 0)
    ImageDraw.Draw(circle).ellipse((0, 0, 1023, 1023), fill=255)
    for dens, px in LEGACY.items():
        d = os.path.join(RES, "mipmap-" + dens)
        os.makedirs(d, exist_ok=True)
        im = master.resize((px, px), Image.LANCZOS)
        im.save(os.path.join(d, "ic_launcher.png"))
        rd = Image.new("RGBA", (px, px), (0, 0, 0, 0))
        rd.paste(im, (0, 0), circle.resize((px, px), Image.LANCZOS))
        rd.save(os.path.join(d, "ic_launcher_round.png"))
        print("legacy", dens, px)

    # adaptive foreground PNGs (прозрачные, щит в safe-zone)
    for dens, px in ADAPTIVE.items():
        d = os.path.join(RES, "mipmap-" + dens)
        os.makedirs(d, exist_ok=True)
        png(FG_SVG, px).save(os.path.join(d, "ic_launcher_fg.png"))
        print("fg", dens, px)

    logo = master.resize((432, 432), Image.LANCZOS)
    logo.save(os.path.join(RES, "drawable-nodpi", "logo_jb.webp"), lossless=True)
    master.resize((512, 512), Image.LANCZOS).save(os.path.join(ROOT, "play_store_512.png"))
    print("logo + store 512 ok")


def main():
    print("JB path:", JB[:80], "...")
    print("shield:", SHIELD[:80], "...")
    with open(os.path.join(ROOT, "icon_master.svg"), "w") as f:
        f.write(ICON_SVG)
    with open(os.path.join(ROOT, "foreground_master.svg"), "w") as f:
        f.write(FG_SVG)
    print("SVG written")
    render()


if __name__ == "__main__":
    main()
