#!/usr/bin/env python3
"""Draw ChillFy's icon and write launcher/chillfy.ico (plus launcher/chillfy.png, 256 px).

The art: Spotify's idea, a round badge with three sound-wave arcs, done ChillFy's way.
The badge is the lavender-to-ember sunset of the ChillFy palette, the arcs lean up
to the right instead of down, and a small crescent moon sits on the top arc.

    python launcher/make_icon.py                 write the icon
    python launcher/make_icon.py --preview OUT   also draw every variant on one sheet

Needs Pillow (pip install pillow). The .ico is checked in, so building ChillFy.exe
only needs this when the art changes.
"""
import io
import struct
import sys
from math import asin, cos, degrees, radians, sin
from pathlib import Path

from PIL import Image, ImageChops, ImageDraw, ImageFilter

HERE = Path(__file__).resolve().parent
SIZES = (16, 20, 24, 32, 40, 48, 64, 128, 256)
VARIANT = "sunset"

LAV = (179, 166, 255)     # #B3A6FF, ChillFy's accent
EMBER = (255, 138, 91)    # #FF8A5B
DEEP_LAV = (150, 128, 255)
CREAM = (255, 247, 236)
NIGHT = (24, 18, 48)
NIGHT_TOP = (52, 40, 108)


def vgrad(size, top, bottom):
    mask = Image.linear_gradient("L").resize(size)
    return Image.composite(Image.new("RGB", size, bottom), Image.new("RGB", size, top), mask)


def dgrad(size, a, b):
    """a at the top left, b at the bottom right."""
    S = size[0]
    mask = Image.linear_gradient("L").resize((S * 2, S * 2)).rotate(45, resample=Image.BICUBIC)
    mask = mask.crop((S // 2, S // 2, S // 2 + S, S // 2 + S))
    return Image.composite(Image.new("RGB", size, b), Image.new("RGB", size, a), mask)


def tinted(mask, fill):
    out = fill.convert("RGBA")
    out.putalpha(mask)
    return out


def arcs_mask(S, k, small, tilt):
    """Three arcs, longest on top, as a mask: each a slice of a circle whose centre sits
    below the badge, with round ends. The group is centred in the badge after the tilt.
    Also returns the top of the group (1024 units), for the moon above it."""
    m = Image.new("L", (S, S), 0)
    d = ImageDraw.Draw(m)
    grow = 1.22 if small else 1.0
    #        top y, chord, bulge, stroke
    specs = ((322, 700, 118, 94), (486, 560, 94, 78), (636, 420, 70, 64))
    for top_y, chord, bulge, stroke in specs:
        R = (chord * chord / 4.0 + bulge * bulge) / (2.0 * bulge)
        cx, cy = 512.0, top_y + R
        half = degrees(asin((chord / 2.0) / R))
        w = stroke * grow
        ro = (R + w / 2.0) * k
        d.arc([cx * k - ro, cy * k - ro, cx * k + ro, cy * k + ro], 270 - half, 270 + half, fill=255, width=int(round(w * k)))
        for a in (270 - half, 270 + half):
            ex, ey = (cx + R * cos(radians(a))), (cy + R * sin(radians(a)))
            r = w / 2.0
            d.ellipse([(ex - r) * k, (ey - r) * k, (ex + r) * k, (ey + r) * k], fill=255)
    m = m.rotate(tilt, resample=Image.BICUBIC, center=(512 * k, 512 * k))
    x0, y0, x1, y1 = m.getbbox()
    dx, dy = int(round(512 * k - (x0 + x1) / 2.0)), int(round(512 * k - (y0 + y1) / 2.0 - 8 * k))
    m = ImageChops.offset(m, dx, dy)
    return m, (y0 + dy) / k


def crescent_mask(S, k, cx, cy, r):
    m = Image.new("L", (S, S), 0)
    d = ImageDraw.Draw(m)
    d.ellipse([(cx - r) * k, (cy - r) * k, (cx + r) * k, (cy + r) * k], fill=255)
    ox, oy, orr = cx + r * 0.48, cy - r * 0.36, r * 0.82
    d.ellipse([(ox - orr) * k, (oy - orr) * k, (ox + orr) * k, (oy + orr) * k], fill=0)
    return m


def art(px, variant=VARIANT):
    small = px <= 24
    S = 1024 if px >= 256 else px * 8          # supersampled, then scaled down
    k = S / 1024.0
    pad = (14 if small else 30) * k
    badge = Image.new("L", (S, S), 0)
    ImageDraw.Draw(badge).ellipse([pad, pad, S - pad, S - pad], fill=255)
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    arcs, arcs_top = arcs_mask(S, k, small, 9)
    moon_at = (548, (pad / k + arcs_top) / 2.0 + 6)    # a moon rising over the waves

    if variant == "sunset":
        # Spotify's layout in ChillFy colours: dark arcs on a sunset badge
        img.paste(dgrad((S, S), DEEP_LAV, EMBER).convert("RGBA"), (0, 0), badge)
        sheen = ImageChops.multiply(badge, Image.linear_gradient("L").rotate(180).resize((S, S)).point(lambda v: int(v * 0.14)))
        img = Image.alpha_composite(img, tinted(sheen, Image.new("RGB", (S, S), CREAM)))
        img = Image.alpha_composite(img, tinted(arcs, Image.new("RGB", (S, S), NIGHT)))
        if px >= 64:
            img = Image.alpha_composite(img, tinted(crescent_mask(S, k, moon_at[0], moon_at[1], 58), Image.new("RGB", (S, S), NIGHT)))
    elif variant == "night":
        # glowing sunset arcs on a night badge
        img.paste(vgrad((S, S), NIGHT_TOP, NIGHT).convert("RGBA"), (0, 0), badge)
        halo = ImageChops.multiply(arcs.filter(ImageFilter.GaussianBlur(26 * k)).point(lambda v: int(v * 0.55)), badge)
        img = Image.alpha_composite(img, tinted(halo, Image.new("RGB", (S, S), LAV)))
        img = Image.alpha_composite(img, tinted(arcs, vgrad((S, S), LAV, EMBER)))
        if px >= 48:
            img = Image.alpha_composite(img, tinted(crescent_mask(S, k, moon_at[0], moon_at[1], 58), Image.new("RGB", (S, S), CREAM)))
    elif variant == "lavender":
        # closest to Spotify: one flat colour, dark arcs, no moon
        img.paste(Image.new("RGBA", (S, S), LAV + (255,)), (0, 0), badge)
        img = Image.alpha_composite(img, tinted(arcs, Image.new("RGB", (S, S), NIGHT)))
    else:
        raise SystemExit("unknown variant %r" % variant)
    return img.resize((px, px), Image.LANCZOS)


def bmp_entry(im):
    """32-bit DIB with an AND mask: what Windows expects for the small sizes."""
    w, h = im.size
    bgra = im.tobytes("raw", "BGRA")
    rows = [bgra[y * w * 4:(y + 1) * w * 4] for y in range(h)]
    alpha = im.getchannel("A").tobytes()
    stride = ((w + 31) // 32) * 4
    mask = bytearray()
    for y in range(h - 1, -1, -1):
        row = bytearray(stride)
        for x in range(w):
            if alpha[y * w + x] == 0:
                row[x // 8] |= 0x80 >> (x % 8)
        mask += row
    header = struct.pack("<IiiHHIIiiII", 40, w, h * 2, 1, 32, 0, len(bgra) + len(mask), 0, 0, 0, 0)
    return header + b"".join(reversed(rows)) + bytes(mask)


def png_entry(im):
    buf = io.BytesIO()
    im.save(buf, "PNG", optimize=True)
    return buf.getvalue()


def write_ico(path, images):
    blobs = [png_entry(im) if im.size[0] >= 128 else bmp_entry(im) for im in images]
    out = bytearray(struct.pack("<HHH", 0, 1, len(images)))
    offset = 6 + 16 * len(images)
    for im, blob in zip(images, blobs):
        w, h = im.size
        out += struct.pack("<BBBBHHII", w % 256, h % 256, 0, 0, 1, 32, len(blob), offset)
        offset += len(blob)
    for blob in blobs:
        out += blob
    Path(path).write_bytes(bytes(out))


def preview(out):
    """Every variant: 256 px, then 64/48/32/24/20/16 (the small ones also magnified), on dark and light."""
    variants = ("sunset", "night", "lavender")
    W, row = 1180, 330
    sheet = Image.new("RGBA", (W, row * len(variants) * 2), (255, 255, 255, 255))
    d = ImageDraw.Draw(sheet)
    y = 0
    for v in variants:
        frames = {s: art(s, v) for s in (256, 64, 48, 32, 24, 20, 16)}
        for bg in ((30, 30, 34, 255), (246, 246, 248, 255)):
            d.rectangle([0, y, W, y + row], fill=bg)
            d.text((16, y + 8), v, fill=(150, 150, 160, 255))
            sheet.alpha_composite(frames[256], (24, y + 40))
            x = 310
            for s in (64, 48, 32, 24, 20, 16):
                sheet.alpha_composite(frames[s], (x, y + 40))
                if s <= 32:
                    sheet.alpha_composite(frames[s].resize((s * 4, s * 4), Image.NEAREST), (x, y + 140))
                x += (s * 4 if s <= 32 else s) + 24
            y += row
    sheet.convert("RGB").save(out)
    print("preview:", out)


def main():
    if "--preview" in sys.argv:
        preview(sys.argv[sys.argv.index("--preview") + 1])
    images = [art(s) for s in SIZES]
    write_ico(HERE / "chillfy.ico", images)
    images[-1].save(HERE / "chillfy.png")
    print("wrote %s (%s, variant %s)" % (HERE / "chillfy.ico", ", ".join(str(s) for s in SIZES), VARIANT))


if __name__ == "__main__":
    main()
