#!/usr/bin/env python3
"""Официальные иконки JB VPN.

Единственный мастер — `official_icon_512.png`: чёрная скруглённая подложка,
неоновый щит и монограмма JB. Из него собираются:

  * legacy mipmap-*/ic_launcher.png;
  * legacy round mipmap-*/ic_launcher_round.png;
  * adaptive foreground mipmap-*/ic_launcher_fg.png;
  * play_store_512.png;
  * drawable-nodpi/logo_jb.webp;
  * preview_256.png.

Не рисует щит заново: официальный стиль project JB VPN должен совпадать
в ярлыке, кнопке подключения и на сайте.
"""
from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parent
RES = ROOT.parent / "app" / "src" / "main" / "res"
SRC = ROOT / "official_icon_512.png"

LEGACY = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
ADAPTIVE = {"mdpi": 108, "hdpi": 162, "xhdpi": 216, "xxhdpi": 324, "xxxhdpi": 432}
ADAPTIVE_SCALE = 0.96


def resize(master: Image.Image, size: int) -> Image.Image:
    return master.resize((size, size), Image.LANCZOS)


def circle_crop(image: Image.Image, size: int) -> Image.Image:
    # Supersampling убирает ступеньки на круглой маске.
    scale = 4
    mask = Image.new("L", (size * scale, size * scale), 0)
    ImageDraw.Draw(mask).ellipse((0, 0, size * scale - 1, size * scale - 1), fill=255)
    mask = mask.resize((size, size), Image.LANCZOS)
    out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    out.paste(image, (0, 0), mask)
    return out


def adaptive_foreground(master: Image.Image, size: int) -> Image.Image:
    inner_size = max(1, round(size * ADAPTIVE_SCALE))
    inner = resize(master, inner_size)
    out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    offset = (size - inner_size) // 2
    out.paste(inner, (offset, offset), inner)
    return out


def main() -> None:
    master = Image.open(SRC).convert("RGBA")
    if master.size != (512, 512):
        master = resize(master, 512)

    for density, size in LEGACY.items():
        d = RES / ("mipmap-" + density)
        d.mkdir(parents=True, exist_ok=True)
        image = resize(master, size)
        image.save(d / "ic_launcher.png")
        circle_crop(image, size).save(d / "ic_launcher_round.png")
        print("legacy", density, size)

    for density, size in ADAPTIVE.items():
        d = RES / ("mipmap-" + density)
        d.mkdir(parents=True, exist_ok=True)
        adaptive_foreground(master, size).save(d / "ic_launcher_fg.png")
        print("adaptive", density, size)

    master.resize((512, 512), Image.LANCZOS).save(ROOT / "play_store_512.png")
    master.resize((432, 432), Image.LANCZOS).save(
        RES / "drawable-nodpi" / "logo_jb.webp", lossless=True
    )
    master.resize((256, 256), Image.LANCZOS).save(ROOT / "preview_256.png")
    print("store + logo + preview ok")


if __name__ == "__main__":
    main()
