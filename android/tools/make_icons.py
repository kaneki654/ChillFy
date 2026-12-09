#!/usr/bin/env python3
"""Write the Android app's icons from the same art as ChillFy.exe's icon (launcher/make_icon.py).

The three arcs and the moon are turned into vector paths with the exact geometry of the
desktop icon, so the launcher icon stays sharp at every size:

    drawable/ic_launcher_background.xml   the sunset gradient (adaptive icon, Android 8+)
    drawable/ic_launcher_foreground.xml   arcs + moon, sized for the adaptive safe zone
    drawable/ic_launcher_monochrome.xml   the same in one colour, for themed icons (Android 13+)
    drawable/ic_logo.xml                  the round badge, used inside the app
    drawable/ic_stat_chillfy.xml          white arcs for the notification bar
    mipmap-anydpi-v26/ic_launcher(_round).xml
    mipmap-*dpi/ic_launcher(_round).png   the round badge as PNGs, for Android 7

    python android/tools/make_icons.py [--preview OUT.png]

Needs Pillow, like launcher/make_icon.py.
"""
import sys
from math import asin, atan2, cos, degrees, hypot, pi, radians, sin, sqrt
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
RES = HERE.parent / "app" / "src" / "main" / "res"
sys.path.insert(0, str(ROOT / "launcher"))
import make_icon  # noqa: E402  (the desktop icon: its colours and art() for the PNGs)

TILT = 9.0       # degrees, counter-clockwise, as in make_icon.arcs_mask
PAD = 30.0       # the badge's inset in make_icon.art (large sizes)
SPECS = ((322, 700, 118, 94), (486, 560, 94, 78), (636, 420, 70, 64))   # top y, chord, bulge, stroke
MOON_R = 58.0


def hexc(rgb, alpha=255):
    return "#%02X%02X%02X%02X" % ((alpha,) + tuple(rgb))


def lerp(a, b, t):
    return tuple(int(round(x + (y - x) * t)) for x, y in zip(a, b))


def rot(x, y, deg, cx=512.0, cy=512.0):
    """Counter-clockwise on screen (y points down), like PIL's Image.rotate."""
    t = radians(deg)
    dx, dy = x - cx, y - cy
    return cx + dx * cos(t) + dy * sin(t), cy - dx * sin(t) + dy * cos(t)


def geometry():
    """Arcs (centre, radius, end points, stroke) and the moon, in the desktop icon's 1024 units."""
    arcs = []
    for top_y, chord, bulge, stroke in SPECS:
        R = (chord * chord / 4.0 + bulge * bulge) / (2.0 * bulge)
        cx, cy = 512.0, top_y + R
        half = degrees(asin((chord / 2.0) / R))
        pts = []
        for i in range(41):
            a = radians(270 - half + 2 * half * i / 40.0)
            pts.append(rot(cx + R * cos(a), cy + R * sin(a), TILT))
        arcs.append({"c": rot(cx, cy, TILT), "R": R, "w": float(stroke), "pts": pts})
    # centre the group in the badge (8 units high), as make_icon does with the mask's bounding box
    xs = [p[0] for a in arcs for p in a["pts"]]
    ys = [p[1] for a in arcs for p in a["pts"]]
    x0 = min(x - a["w"] / 2 for a in arcs for x, _ in a["pts"])
    x1 = max(x + a["w"] / 2 for a in arcs for x, _ in a["pts"])
    y0 = min(y - a["w"] / 2 for a in arcs for _, y in a["pts"])
    y1 = max(y + a["w"] / 2 for a in arcs for _, y in a["pts"])
    dx, dy = 512 - (x0 + x1) / 2.0, 512 - (y0 + y1) / 2.0 - 8
    for a in arcs:
        a["c"] = (a["c"][0] + dx, a["c"][1] + dy)
        a["pts"] = [(x + dx, y + dy) for x, y in a["pts"]]
    top = y0 + dy
    moon = (548.0, (PAD + top) / 2.0 + 6, MOON_R)
    box = (x0 + dx, y0 + dy, x1 + dx, y1 + dy)
    return arcs, moon, box


def fmt(v):
    s = ("%.2f" % v).rstrip("0").rstrip(".")
    return "0" if s in ("-0", "") else s


def arc_path(a, T, k):
    (sx, sy), (ex, ey) = T(*a["pts"][0]), T(*a["pts"][-1])
    r = a["R"] * k
    return "M%s,%s A%s,%s 0 0,1 %s,%s" % (fmt(sx), fmt(sy), fmt(r), fmt(r), fmt(ex), fmt(ey))


def crescent_path(moon, T, k):
    """The circle minus the bite circle (make_icon.crescent_mask), as two arcs."""
    cx, cy, r = moon
    ox, oy, orr = cx + r * 0.48, cy - r * 0.36, r * 0.82
    d = hypot(ox - cx, oy - cy)
    a = (r * r - orr * orr + d * d) / (2 * d)
    h = sqrt(r * r - a * a)
    mx, my = cx + a * (ox - cx) / d, cy + a * (oy - cy) / d
    p1 = (mx + h * (oy - cy) / d, my - h * (ox - cx) / d)
    p2 = (mx - h * (oy - cy) / d, my + h * (ox - cx) / d)

    def flags(c, rad, s, e, want_inside, other_c, other_r):
        a1, a2 = atan2(s[1] - c[1], s[0] - c[0]), atan2(e[1] - c[1], e[0] - c[0])
        span = (a2 - a1) % (2 * pi)
        mid = a1 + span / 2
        mpx, mpy = c[0] + rad * cos(mid), c[1] + rad * sin(mid)
        inside = hypot(mpx - other_c[0], mpy - other_c[1]) < other_r
        if inside == want_inside:
            return (1 if span > pi else 0), 1
        return (1 if (2 * pi - span) > pi else 0), 0

    l1, s1 = flags((cx, cy), r, p1, p2, False, (ox, oy), orr)      # outer rim: outside the bite
    l2, s2 = flags((ox, oy), orr, p2, p1, True, (cx, cy), r)      # inner rim: the bite inside the moon
    (ax, ay), (bx, by) = T(*p1), T(*p2)
    return "M%s,%s A%s,%s 0 %d,%d %s,%s A%s,%s 0 %d,%d %s,%s Z" % (
        fmt(ax), fmt(ay), fmt(r * k), fmt(r * k), l1, s1, fmt(bx), fmt(by),
        fmt(orr * k), fmt(orr * k), l2, s2, fmt(ax), fmt(ay))


def shapes(T, k, color, moon_on=True):
    arcs, moon, _ = geometry()
    out = []
    for a in arcs:
        out.append('    <path android:pathData="%s" android:strokeColor="%s" android:strokeWidth="%s" '
                   'android:strokeLineCap="round" android:fillColor="#00000000" />' % (arc_path(a, T, k), color, fmt(a["w"] * k)))
    if moon_on:
        out.append('    <path android:pathData="%s" android:fillColor="%s" />' % (crescent_path(moon, T, k), color))
    return "\n".join(out)


def vector(size_dp, viewport, body, aapt=False):
    ns = ' xmlns:aapt="http://schemas.android.com/aapt"' if aapt else ""
    return ('<?xml version="1.0" encoding="utf-8"?>\n'
            '<!-- Generated by android/tools/make_icons.py from launcher/make_icon.py: edit those, not this. -->\n'
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"%s\n'
            '    android:width="%sdp" android:height="%sdp"\n'
            '    android:viewportWidth="%s" android:viewportHeight="%s">\n%s\n</vector>\n'
            % (ns, size_dp, size_dp, fmt(viewport), fmt(viewport), body))


def gradient_fill(path, x0, y0, x1, y1, stops, extra=""):
    items = "\n".join('                <item android:offset="%s" android:color="%s" />' % (fmt(o), c) for o, c in stops)
    return ('    <path android:pathData="%s"%s>\n'
            '        <aapt:attr name="android:fillColor">\n'
            '            <gradient android:type="linear" android:startX="%s" android:startY="%s" android:endX="%s" android:endY="%s">\n'
            '%s\n            </gradient>\n        </aapt:attr>\n    </path>'
            % (path, extra, fmt(x0), fmt(y0), fmt(x1), fmt(y1), items))


def circle(cx, cy, r):
    return "M%s,%s m-%s,0 a%s,%s 0 1,0 %s,0 a%s,%s 0 1,0 -%s,0 Z" % (
        fmt(cx), fmt(cy), fmt(r), fmt(r), fmt(r), fmt(2 * r), fmt(r), fmt(r), fmt(2 * r))


def main():
    night = hexc(make_icon.NIGHT)
    sunset = [(0, hexc(make_icon.DEEP_LAV)), (1, hexc(make_icon.EMBER))]
    sheen = [(0, hexc(make_icon.CREAM, int(255 * 0.14))), (1, hexc(make_icon.CREAM, 0))]
    draw = RES / "drawable"
    draw.mkdir(parents=True, exist_ok=True)

    # In-app logo: the desktop badge itself, in its own 1024 units.
    # make_icon's gradient spans 2048 units along the diagonal through the centre.
    g = 1024 / sqrt(2)
    logo = "\n".join([
        gradient_fill(circle(512, 512, 512 - PAD), 512 - g, 512 - g, 512 + g, 512 + g, sunset),
        gradient_fill(circle(512, 512, 512 - PAD), 512, 0, 512, 1024, sheen),
        shapes(lambda x, y: (x, y), 1.0, night)])
    (draw / "ic_logo.xml").write_text(vector(48, 1024, logo, aapt=True), encoding="utf-8")

    # Adaptive icon: the badge's circle becomes the launcher's 72dp visible area (centre 54 of 108).
    k = 36.0 / (512 - PAD)
    T = lambda x, y: (54 + (x - 512) * k, 54 + (y - 512) * k)
    gx = g * k
    bg = "\n".join([
        gradient_fill("M0,0h108v108h-108z", 54 - gx, 54 - gx, 54 + gx, 54 + gx, sunset),
        gradient_fill("M0,0h108v108h-108z", 54, 54 - 512 * k, 54, 54 + 512 * k, sheen)])
    (draw / "ic_launcher_background.xml").write_text(vector(108, 108, bg, aapt=True), encoding="utf-8")
    (draw / "ic_launcher_foreground.xml").write_text(vector(108, 108, shapes(T, k, night)), encoding="utf-8")
    (draw / "ic_launcher_monochrome.xml").write_text(vector(108, 108, shapes(T, k, "#FFFFFFFF")), encoding="utf-8")

    # Notification icon: white arcs filling a 24dp box (no moon: too small to read there).
    _, _, (x0, y0, x1, y1) = geometry()
    kn = 21.0 / max(x1 - x0, y1 - y0)
    Tn = lambda x, y: (12 + (x - (x0 + x1) / 2) * kn, 12 + (y - (y0 + y1) / 2) * kn)
    (draw / "ic_stat_chillfy.xml").write_text(vector(24, 24, shapes(Tn, kn, "#FFFFFFFF", moon_on=False)), encoding="utf-8")

    adaptive = ('<?xml version="1.0" encoding="utf-8"?>\n'
                '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
                '    <background android:drawable="@drawable/ic_launcher_background" />\n'
                '    <foreground android:drawable="@drawable/ic_launcher_foreground" />\n'
                '    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />\n'
                '</adaptive-icon>\n')
    any26 = RES / "mipmap-anydpi-v26"
    any26.mkdir(parents=True, exist_ok=True)
    for name in ("ic_launcher.xml", "ic_launcher_round.xml"):
        (any26 / name).write_text(adaptive, encoding="utf-8")

    for folder, px in (("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)):
        d = RES / ("mipmap-" + folder)
        d.mkdir(parents=True, exist_ok=True)
        im = make_icon.art(px)
        im.save(d / "ic_launcher.png")
        im.save(d / "ic_launcher_round.png")

    if "--preview" in sys.argv:
        preview(sys.argv[sys.argv.index("--preview") + 1], T, k)
    print("wrote the launcher, logo and notification icons under", RES)


def preview(out, T, k):
    """Rasterise the adaptive layers with PIL (same geometry) under a circle and a squircle mask."""
    from PIL import Image, ImageDraw
    S = 432
    s = S / 108.0
    arcs, moon, _ = geometry()
    bg = make_icon.dgrad((S, S), make_icon.DEEP_LAV, make_icon.EMBER).convert("RGBA")
    fg = Image.new("L", (S, S), 0)
    d = ImageDraw.Draw(fg)
    for a in arcs:
        w = a["w"] * k * s
        pts = [(T(x, y)[0] * s, T(x, y)[1] * s) for x, y in a["pts"]]
        d.line(pts, fill=255, width=int(round(w)), joint="curve")
        for px, py in (pts[0], pts[-1]):
            d.ellipse([px - w / 2, py - w / 2, px + w / 2, py + w / 2], fill=255)
    m = make_icon.crescent_mask(1024, 1.0, *moon).resize((int(1024 * k * s), int(1024 * k * s)))
    ox = int(T(0, 0)[0] * s)
    fg.paste(255, (ox, ox), m)
    icon = Image.alpha_composite(bg, make_icon.tinted(fg, Image.new("RGB", (S, S), make_icon.NIGHT)))
    sheet = Image.new("RGBA", (S * 2 + 60, S + 40), (40, 40, 46, 255))
    for i, shape in enumerate(("circle", "squircle")):
        mask = Image.new("L", (S, S), 0)
        md = ImageDraw.Draw(mask)
        inset = S * 18 / 108.0
        if shape == "circle":
            md.ellipse([inset, inset, S - inset, S - inset], fill=255)
        else:
            md.rounded_rectangle([inset, inset, S - inset, S - inset], radius=S * 0.12, fill=255)
        safe = ImageDraw.Draw(icon.copy())
        cell = Image.new("RGBA", (S, S), (0, 0, 0, 0))
        cell.paste(icon, (0, 0), mask)
        sheet.alpha_composite(cell, (20 + i * (S + 20), 20))
    sheet.convert("RGB").save(out)
    print("preview:", out)


if __name__ == "__main__":
    main()
