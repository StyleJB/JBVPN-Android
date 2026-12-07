#!/usr/bin/env python3
"""Генератор иконок JB VPN: неоновый щит с буквами JB.

Детерминированная отрисовка (PIL) — буквы всегда корректные.
Выход:
  mipmap-*/ic_launcher.png        (legacy, скруглённый квадрат)
  mipmap-*/ic_launcher_round.png  (legacy, круг)
  mipmap-*/ic_launcher_foreground.png (adaptive, 108dp, щит в safe-zone 66dp)
  mipmap-*/ic_launcher_background.png (adaptive, фон)
  play_store_512.png
"""
import math
import os
from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(os.path.dirname(ROOT), "app", "src", "main", "res")

VIOLET = (139, 0, 255)
PINK = (255, 73, 219)
BLUE = (37, 99, 235)
BG_DARK = (6, 9, 18)
FONT_BOLD = "/usr/share/fonts/truetype/liberation/LiberationSans-Bold.ttf"

# legacy icon sizes per density
LEGACY = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
# adaptive foreground/background sizes per density (108dp)
ADAPTIVE = {"mdpi": 108, "hdpi": 162, "xhdpi": 216, "xxhdpi": 324, "xxxhdpi": 432}

SS = 4  # supersampling


def shield_points(w, h, inset=0.0):
    """Классический щит: прямоугольный верх, сходящийся к нижнему острию."""
    L, R = 0.06 + inset, 0.94 - inset
    T = 0.07 + inset
    notch = 0.52          # где начинается сужение
    tip = (0.5 * w, (0.98 - inset) * h)
    pts = [(L * w, T * h), (R * w, T * h), (R * w, notch * h)]
    # правая дуга к острию
    cx, cy = R * w, (0.80 - inset) * h
    for i in range(1, 41):
        t = i / 40
        x = (1 - t) ** 2 * R * w + 2 * (1 - t) * t * cx + t ** 2 * tip[0]
        y = (1 - t) ** 2 * notch * h + 2 * (1 - t) * t * cy + t ** 2 * tip[1]
        pts.append((x, y))
    # левая дуга обратно вверх
    cx2, cy2 = L * w, (0.80 - inset) * h
    for i in range(1, 41):
        t = i / 40
        x = (1 - t) ** 2 * tip[0] + 2 * (1 - t) * t * cx2 + t ** 2 * L * w
        y = (1 - t) ** 2 * tip[1] + 2 * (1 - t) * t * cy2 + t ** 2 * notch * h
        pts.append((x, y))
    return pts


def gradient(size, c1, c2):
    """Диагональный градиент c1 -> c2."""
    w, h = size
    img = Image.new("RGB", (w, h))
    px = img.load()
    for y in range(h):
        for x in range(w):
            t = (x / max(w - 1, 1) * 0.55 + y / max(h - 1, 1) * 0.45)
            px[x, y] = (
                int(c1[0] + (c2[0] - c1[0]) * t),
                int(c1[1] + (c2[1] - c1[1]) * t),
                int(c1[2] + (c2[2] - c1[2]) * t),
            )
    return img


def draw_jb(img, box, fill=(255, 255, 255)):
    """Вписать жирные 'JB' в прямоугольник box=(x0,y0,x1,y1)."""
    d = ImageDraw.Draw(img)
    x0, y0, x1, y1 = box
    bw, bh = x1 - x0, y1 - y0
    size = 10
    font = ImageFont.truetype(FONT_BOLD, size)
    while True:
        l, t, r, b = d.textbbox((0, 0), "JB", font=font)
        if (r - l) > bw * 0.86 or (b - t) > bh * 0.42:
            break
        size += 2
        font = ImageFont.truetype(FONT_BOLD, size)
    l, t, r, b = d.textbbox((0, 0), "JB", font=font)
    d.text(((x0 + x1) / 2 - (l + r) / 2, (y0 + y1) / 2 - (t + b) / 2),
           "JB", font=font, fill=fill)


def make_shield_layer(size, scale=0.80, glow=True):
    """RGBA-слой: неоновый щит с градиентом и буквами."""
    S = size * SS
    mask = Image.new("L", (S, S), 0)
    w = h = S
    inset = (1 - scale) / 2
    ImageDraw.Draw(mask).polygon(shield_points(w, h, inset), fill=255)

    grad = gradient((S, S), VIOLET, PINK).convert("RGBA")
    shield = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    shield.paste(grad, (0, 0), mask)

    # неоновая обводка
    edge = mask.filter(ImageFilter.FIND_EDGES).point(lambda v: 255 if v > 40 else 0)
    edge = edge.filter(ImageFilter.GaussianBlur(S * 0.004))
    stroke = Image.new("RGBA", (S, S), (255, 255, 255, 0))
    stroke.paste(Image.new("RGBA", (S, S), (255, 255, 255, 255)), (0, 0), edge)
    shield = Image.alpha_composite(shield, stroke.point(lambda v: v))

    # внутреннее затемнение по краю (объём)
    inner = Image.new("L", (S, S), 0)
    ImageDraw.Draw(inner).polygon(
        shield_points(w, h, inset + 0.012 * (1 / scale)), fill=255)
    inner = inner.point(lambda v: 0 if v else 255)
    shade = Image.new("RGBA", (S, S), (0, 0, 0, 90))
    shield = Image.alpha_composite(shield, Image.composite(shade, Image.new("RGBA", (S, S), (0, 0, 0, 0)), inner))

    draw_jb(shield, (0.30 * S, 0.20 * S, 0.70 * S, 0.66 * S))

    out = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    if glow:
        g = Image.new("RGBA", (S, S), (0, 0, 0, 0))
        g.paste(Image.new("RGBA", (S, S), BLUE + (255,)), (0, 0), mask)
        g = g.filter(ImageFilter.GaussianBlur(S * 0.035))
        g.putalpha(g.getchannel("A").point(lambda v: int(v * 0.75)))
        out = Image.alpha_composite(out, g)
    out = Image.alpha_composite(out, shield)
    return out.resize((size, size), Image.LANCZOS)


def rounded_bg(size, radius_ratio=0.22, halo=True):
    S = size * SS
    bg = Image.new("RGBA", (S, S), BG_DARK + (255,))
    if halo:
        halo_img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
        d = ImageDraw.Draw(halo_img)
        d.ellipse((S * 0.10, S * 0.10, S * 0.90, S * 0.90), fill=VIOLET + (150,))
        halo_img = halo_img.filter(ImageFilter.GaussianBlur(S * 0.14))
        bg = Image.alpha_composite(bg, halo_img)
    mask = Image.new("L", (S, S), 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, S - 1, S - 1),
                                           radius=int(S * radius_ratio), fill=255)
    out = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    out.paste(bg, (0, 0), mask)
    return out.resize((size, size), Image.LANCZOS)


def main():
    for dens, px in LEGACY.items():
        folder = os.path.join(RES, f"mipmap-{dens}")
        os.makedirs(folder, exist_ok=True)
        bg = rounded_bg(px)
        shield = make_shield_layer(px, scale=0.86)
        icon = Image.alpha_composite(bg, shield)
        icon.save(os.path.join(folder, "ic_launcher.png"))
        rnd = Image.new("RGBA", (px * SS, px * SS), (0, 0, 0, 0))
        rnd.paste(bg.resize((px * SS, px * SS), Image.LANCZOS), (0, 0))
        rnd = Image.alpha_composite(rnd, shield.resize((px * SS, px * SS), Image.LANCZOS))
        m = Image.new("L", (px * SS, px * SS), 0)
        ImageDraw.Draw(m).ellipse((0, 0, px * SS - 1, px * SS - 1), fill=255)
        circ = Image.new("RGBA", (px * SS, px * SS), (0, 0, 0, 0))
        circ.paste(rnd, (0, 0), m)
        circ.resize((px, px), Image.LANCZOS).save(os.path.join(folder, "ic_launcher_round.png"))

    for dens, px in ADAPTIVE.items():
        folder = os.path.join(RES, f"mipmap-{dens}")
        os.makedirs(folder, exist_ok=True)
        bg = Image.new("RGBA", (px, px), BG_DARK + (255,))
        bg.save(os.path.join(folder, "ic_launcher_background.png"))
        # safe zone: 66/108 от полотна
        make_shield_layer(px, scale=0.61).save(
            os.path.join(folder, "ic_launcher_foreground.png"))

    # Play Store
    big = Image.alpha_composite(rounded_bg(512), make_shield_layer(512, scale=0.86))
    big.convert("RGB").save(os.path.join(ROOT, "play_store_512.png"))
    print("OK: иконки сгенерированы в", RES)


if __name__ == "__main__":
    main()
