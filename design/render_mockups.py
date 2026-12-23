# -*- coding: utf-8 -*-
"""
Fuji Monitor v0.2.1 redesign - mockup renderer (Pillow only, no external assets).

Renders the design mockups into this folder:
  monitor_photo_landscape.png            1920x864   (1062x478 dp)
  monitor_video_recording_landscape.png  1920x864
  monitor_tools_landscape.png            1920x864
  monitor_clean_landscape.png            1920x864
  monitor_photo_portrait.png             720x1560   (480x1040 dp)
  start_screen_portrait.png              720x1560
  monitor_tools_unavailable_landscape.png  1920x864 (bonus: scrolled Tools while camera recording)
  monitor_video_recording_portrait.png     720x1560 (bonus)
  start_screen_landscape.png               1920x864 (bonus)

All coordinates below are logical dp. Fonts: Segoe UI / Consolas (stand-ins for the system
sans-serif / monospace that the app uses on Android). The 640x480 preview frames are
procedurally generated stand-in scenes, not real camera captures.

Usage:  python render_mockups.py [name ...]
"""
import math
import os
import random
import sys

from PIL import Image, ImageDraw, ImageFilter, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
FONT_DIR = r"C:\Windows\Fonts"
FONT_FILES = {
    "reg": "segoeui.ttf",
    "med": "seguisb.ttf",
    "bold": "segoeuib.ttf",
    "black": "seguibl.ttf",
    "mono": "consola.ttf",
    "monob": "consolab.ttf",
}

# ---------------------------------------------------------------------------
# Design tokens (keep in sync with DESIGN-v0.2.1.md)
# ---------------------------------------------------------------------------
BG = "#0A0C0F"
SURFACE_1 = "#11151B"
SURFACE_2 = "#181E26"
SURFACE_3 = "#222A35"
SURFACE_4 = "#2B3440"
STROKE_1 = "#222934"
STROKE_2 = "#333D4B"
TEXT_1 = "#F4F6F9"
TEXT_2 = "#A6B0BF"
TEXT_3 = "#77818F"
ACCENT = "#FF6A3D"
ACCENT_DEEP = "#E9532A"
ACCENT_PRESSED = "#CC4521"
ACCENT_TEXT = "#FF8F66"
SUCCESS = "#4ADE80"
WARN = "#FFB224"
WARN_TEXT = "#FFD27A"
ERROR = "#FF6B6B"
DANGER_FILL = "#E5483D"
REC = "#FF453A"
REC_FILL = "#E2342B"
REC_PRESSED = "#C22A22"
REC_ACTIVE_FILL = "#7A1A16"
REC_INFLIGHT_FILL = "#4D1512"
REC_UNCONFIRMED_FILL = "#8A1B15"
BACKUP = "#3FD6E8"
BACKUP_FILL = "#0E8FA8"
BACKUP_DEEP = "#0A5F70"
BACKUP_STROKE = "#67E8F9"

# HUD glass
G1 = (12, 15, 20, 204)        # 0.80
G2 = (14, 18, 24, 224)        # 0.88
G3 = (28, 35, 46, 220)        # 0.86 secondary buttons on glass
G_SHEET = (17, 21, 27, 250)
G_STROKE = (255, 255, 255, 31)       # 0.12
G_STROKE_SOFT = (255, 255, 255, 20)  # 0.08
ON_G_1 = (255, 255, 255, 255)
ON_G_2 = (255, 255, 255, 186)        # 0.73
ON_G_3 = (255, 255, 255, 140)        # 0.55


def C(h, a=1.0):
    """Hex or tuple -> RGBA tuple with alpha 0..1."""
    if isinstance(h, tuple):
        if len(h) == 4:
            return (h[0], h[1], h[2], int(round(h[3] * a)) if a != 1.0 else h[3])
        return (h[0], h[1], h[2], int(round(255 * a)))
    h = h.lstrip("#")
    return (int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16), int(round(255 * a)))


def mix(c1, c2, t):
    a = C(c1) if not isinstance(c1, tuple) else c1
    b = C(c2) if not isinstance(c2, tuple) else c2
    return tuple(int(round(a[i] + (b[i] - a[i]) * t)) for i in range(4))


# ---------------------------------------------------------------------------
# Fonts / text
# ---------------------------------------------------------------------------
_fonts = {}


def _font(weight, px):
    key = (weight, px)
    f = _fonts.get(key)
    if f is None:
        f = ImageFont.truetype(os.path.join(FONT_DIR, FONT_FILES[weight]), px)
        _fonts[key] = f
    return f


class Canvas:
    def __init__(self, w_dp, h_dp, px_w, px_h, ss=2, bg=BG):
        self.w_dp = w_dp
        self.h_dp = h_dp
        self.k = (px_w / float(w_dp)) * ss  # working px per dp
        self.out = (px_w, px_h)
        self.W = int(round(w_dp * self.k))
        self.H = int(round(h_dp * self.k))
        self.img = Image.new("RGB", (self.W, self.H), C(bg)[:3])
        self.d = ImageDraw.Draw(self.img, "RGBA")

    def finish(self):
        return self.img.resize(self.out, Image.LANCZOS)


def tw(c, s, sp, weight="reg", tracking=0.0):
    """Text width in dp."""
    f = _font(weight, max(1, int(round(sp * c.k))))
    if not tracking:
        return f.getlength(s) / c.k
    tr = tracking * sp * c.k
    return (sum(f.getlength(ch) for ch in s) + tr * (len(s) - 1)) / c.k


def text(c, x, y, s, sp, color, weight="reg", anchor="lm", tracking=0.0):
    """Draw text. x,y in dp. anchor: <l|m|r><a|m> (a = top of ascent, m = visual middle)."""
    color = C(color) if not isinstance(color, tuple) else color
    f = _font(weight, max(1, int(round(sp * c.k))))
    if not tracking:
        c.d.text((x * c.k, y * c.k), s, font=f, fill=color, anchor=anchor)
        return
    tr = tracking * sp * c.k
    total = sum(f.getlength(ch) for ch in s) + tr * (len(s) - 1)
    ascent, descent = f.getmetrics()
    if anchor[0] == "l":
        cur = x * c.k
    elif anchor[0] == "m":
        cur = x * c.k - total / 2.0
    else:
        cur = x * c.k - total
    if anchor[1] == "a":
        baseline = y * c.k + ascent
    else:
        baseline = y * c.k + (ascent - descent) / 2.0
    for ch in s:
        c.d.text((cur, baseline), ch, font=f, fill=color, anchor="ls")
        cur += f.getlength(ch) + tr


# ---------------------------------------------------------------------------
# Primitives (coordinates in dp)
# ---------------------------------------------------------------------------
def rr(c, x, y, w, h, r, fill=None, outline=None, ow=0.0):
    box = [x * c.k, y * c.k, (x + w) * c.k, (y + h) * c.k]
    rad = max(0.0, min(r, min(w, h) / 2.0)) * c.k
    if fill is not None:
        c.d.rounded_rectangle(box, radius=rad, fill=fill if isinstance(fill, tuple) and len(fill) == 4 else C(fill))
    if outline is not None and ow > 0:
        oc = outline if isinstance(outline, tuple) and len(outline) == 4 else C(outline)
        c.d.rounded_rectangle(box, radius=rad, outline=oc, width=max(1, int(round(ow * c.k))))


def ellipse(c, cx, cy, rx, ry=None, fill=None, outline=None, ow=0.0):
    ry = rx if ry is None else ry
    box = [(cx - rx) * c.k, (cy - ry) * c.k, (cx + rx) * c.k, (cy + ry) * c.k]
    if fill is not None:
        c.d.ellipse(box, fill=C(fill) if not isinstance(fill, tuple) else fill)
    if outline is not None and ow > 0:
        c.d.ellipse(box, outline=C(outline) if not isinstance(outline, tuple) else outline,
                    width=max(1, int(round(ow * c.k))))


def line(c, x1, y1, x2, y2, color, w=1.0, cap=False):
    col = C(color) if not isinstance(color, tuple) else color
    wpx = max(1, int(round(w * c.k)))
    c.d.line([(x1 * c.k, y1 * c.k), (x2 * c.k, y2 * c.k)], fill=col, width=wpx)
    if cap and w > 0:
        r = wpx / 2.0
        for (px, py) in ((x1 * c.k, y1 * c.k), (x2 * c.k, y2 * c.k)):
            c.d.ellipse([px - r, py - r, px + r, py + r], fill=col)


def poly(c, pts, color, w=1.0, closed=False):
    col = C(color) if not isinstance(color, tuple) else color
    pix = [(x * c.k, y * c.k) for x, y in pts]
    if closed:
        pix = pix + [pix[0]]
    wpx = max(1, int(round(w * c.k)))
    c.d.line(pix, fill=col, width=wpx, joint="curve")
    r = wpx / 2.0
    for (px, py) in pix:
        c.d.ellipse([px - r, py - r, px + r, py + r], fill=col)


def paste_rgba(c, layer, px, py):
    x0 = max(0, px)
    y0 = max(0, py)
    x1 = min(c.W, px + layer.width)
    y1 = min(c.H, py + layer.height)
    if x1 <= x0 or y1 <= y0:
        return
    crop = layer.crop((x0 - px, y0 - py, x1 - px, y1 - py))
    c.img.paste(crop, (x0, y0), crop)


def shadow(c, x, y, w, h, r, blur=10.0, dy=5.0, color=(0, 0, 0, 110), spread=0.0, dx=0.0):
    pad = blur * 3.0
    lw = int(round((w + 2 * pad + 2 * spread) * c.k))
    lh = int(round((h + 2 * pad + 2 * spread) * c.k))
    layer = Image.new("RGBA", (max(1, lw), max(1, lh)), (0, 0, 0, 0))
    ld = ImageDraw.Draw(layer)
    ld.rounded_rectangle(
        [(pad - spread) * c.k, (pad - spread) * c.k, (pad + w + spread) * c.k, (pad + h + spread) * c.k],
        radius=max(0.0, r + spread) * c.k, fill=color)
    layer = layer.filter(ImageFilter.GaussianBlur(blur * c.k))
    paste_rgba(c, layer, int(round((x - pad + dx) * c.k)), int(round((y - pad + dy) * c.k)))


def shadow_circle(c, cx, cy, radius, blur=10.0, dy=4.0, color=(0, 0, 0, 100)):
    pad = blur * 3.0
    size = int(round((radius * 2 + 2 * pad) * c.k))
    layer = Image.new("RGBA", (max(1, size), max(1, size)), (0, 0, 0, 0))
    ld = ImageDraw.Draw(layer)
    ld.ellipse([pad * c.k, pad * c.k, (pad + radius * 2) * c.k, (pad + radius * 2) * c.k], fill=color)
    layer = layer.filter(ImageFilter.GaussianBlur(blur * c.k))
    paste_rgba(c, layer, int(round((cx - radius - pad) * c.k)), int(round((cy - radius - pad + dy) * c.k)))


def _grad_row(stops, n):
    """stops: [(pos, rgba)], returns list of n RGBA tuples."""
    stops = sorted(stops, key=lambda s: s[0])
    out = []
    for i in range(n):
        t = i / float(max(1, n - 1))
        if t <= stops[0][0]:
            out.append(stops[0][1])
            continue
        if t >= stops[-1][0]:
            out.append(stops[-1][1])
            continue
        for j in range(len(stops) - 1):
            p0, c0 = stops[j]
            p1, c1 = stops[j + 1]
            if p0 <= t <= p1:
                u = 0.0 if p1 == p0 else (t - p0) / (p1 - p0)
                out.append(tuple(int(round(c0[k] + (c1[k] - c0[k]) * u)) for k in range(4)))
                break
    return out


def vgrad(c, x, y, w, h, stops):
    """Vertical gradient rectangle. stops: [(pos 0..1, RGBA)]."""
    x0, y0 = int(round(x * c.k)), int(round(y * c.k))
    wpx, hpx = int(round(w * c.k)), int(round(h * c.k))
    x0c, y0c = max(0, x0), max(0, y0)
    x1c, y1c = min(c.W, x0 + wpx), min(c.H, y0 + hpx)
    if x1c <= x0c or y1c <= y0c:
        return
    rows = _grad_row(stops, hpx)
    # crop rows for clip
    rows = rows[y0c - y0: y1c - y0]
    row_img = Image.new("RGBA", (1, len(rows)))
    row_img.putdata(rows)
    layer = row_img.resize((x1c - x0c, len(rows)), Image.BILINEAR)
    paste_rgba(c, layer, x0c, y0c)


def hgrad(c, x, y, w, h, stops):
    x0, y0 = int(round(x * c.k)), int(round(y * c.k))
    wpx, hpx = int(round(w * c.k)), int(round(h * c.k))
    x0c, y0c = max(0, x0), max(0, y0)
    x1c, y1c = min(c.W, x0 + wpx), min(c.H, y0 + hpx)
    if x1c <= x0c or y1c <= y0c:
        return
    cols = _grad_row(stops, wpx)
    cols = cols[x0c - x0: x1c - x0]
    col_img = Image.new("RGBA", (len(cols), 1))
    col_img.putdata(cols)
    layer = col_img.resize((len(cols), y1c - y0c), Image.BILINEAR)
    paste_rgba(c, layer, x0c, y0c)


_radial_cache = {}


def radial_glow(c, cx, cy, radius, color, alpha=0.3, power=2.0, core=0.0):
    """Soft radial glow. color hex/rgb; alpha at center."""
    rgb = C(color) if not isinstance(color, tuple) else color[:3]
    key = (rgb, power, core)
    if key not in _radial_cache:
        n = 128
        img = Image.new("RGBA", (n, n), (0, 0, 0, 0))
        px = img.load()
        for j in range(n):
            for i in range(n):
                dx = (i + 0.5) / n * 2 - 1
                dy = (j + 0.5) / n * 2 - 1
                d = math.hypot(dx, dy)
                if d >= 1.0:
                    a = 0.0
                elif d <= core:
                    a = 1.0
                else:
                    t = (d - core) / max(1e-6, 1.0 - core)
                    a = (1.0 - t) ** power
                px[i, j] = (rgb[0], rgb[1], rgb[2], int(round(255 * a)))
        _radial_cache[key] = img
    base = _radial_cache[key]
    size = int(round(radius * 2 * c.k))
    if size <= 0:
        return
    layer = base.resize((size, size), Image.BICUBIC)
    if alpha < 0.999:
        a = layer.getchannel("A").point(lambda v: int(round(v * alpha)))
        layer.putalpha(a)
    paste_rgba(c, layer, int(round(cx * c.k - size / 2)), int(round(cy * c.k - size / 2)))


# ---------------------------------------------------------------------------
# Vector-style icons on a 24x24 grid (stroke drawing, round caps)
# ---------------------------------------------------------------------------
def _bez(p0, p1, p2, p3, n=14):
    pts = []
    for i in range(n + 1):
        t = i / float(n)
        mt = 1 - t
        x = mt ** 3 * p0[0] + 3 * mt * mt * t * p1[0] + 3 * mt * t * t * p2[0] + t ** 3 * p3[0]
        y = mt ** 3 * p0[1] + 3 * mt * mt * t * p1[1] + 3 * mt * t * t * p2[1] + t ** 3 * p3[1]
        pts.append((x, y))
    return pts


def icon(c, name, cx, cy, size, color, sw=2.0):
    col = C(color) if not isinstance(color, tuple) else color
    s = size / 24.0
    ox, oy = cx - size / 2.0, cy - size / 2.0
    swd = sw * s

    def P(u, v):
        return (ox + u * s, oy + v * s)

    def L(pts, closed=False, w=sw):
        poly(c, [P(u, v) for u, v in pts], col, wd(w), closed=closed)

    def wd(w):
        return w * s

    def Circ(u, v, r, w=sw, filled=False):
        if filled:
            ellipse(c, ox + u * s, oy + v * s, r * s, fill=col)
        else:
            ellipse(c, ox + u * s, oy + v * s, r * s, outline=col, ow=w * s)

    def Rect(u0, v0, u1, v1, r=0.0, w=sw, filled=False):
        if filled:
            rr(c, ox + u0 * s, oy + v0 * s, (u1 - u0) * s, (v1 - v0) * s, r * s, fill=col)
        else:
            rr(c, ox + u0 * s, oy + v0 * s, (u1 - u0) * s, (v1 - v0) * s, r * s, outline=col, ow=w * s)

    def Dot(u, v, r=1.3):
        ellipse(c, ox + u * s, oy + v * s, r * s, fill=col)

    # stroke width helper: wd(w) is in dp when called from L(); Circ uses w*s directly

    if name == "ic_photo":
        Rect(3, 7, 21, 20, r=2.6)
        L([(7.3, 7), (9.0, 4.4), (15.0, 4.4), (16.7, 7)])
        Circ(12, 13.4, 3.4)
    elif name == "ic_video":
        Rect(3, 6.5, 15.5, 17.5, r=2.6)
        L([(15.5, 10.4), (21, 7.2), (21, 16.8), (15.5, 13.6)], closed=True)
    elif name == "ic_timer":
        Circ(12, 13.4, 8.2)
        L([(9.6, 2.8), (14.4, 2.8)])
        L([(12, 2.8), (12, 5.2)])
        L([(12, 13.4), (12, 8.8)])
        L([(12, 13.4), (15.3, 15.2)])
        L([(18.6, 6.6), (20.1, 5.1)])
    elif name == "ic_tools":
        L([(4, 6.5), (6.6, 6.5)])
        L([(11.4, 6.5), (20, 6.5)])
        Circ(9, 6.5, 2.4)
        L([(4, 12), (13.1, 12)])
        L([(17.9, 12), (20, 12)])
        Circ(15.5, 12, 2.4)
        L([(4, 17.5), (5.1, 17.5)])
        L([(9.9, 17.5), (20, 17.5)])
        Circ(7.5, 17.5, 2.4)
    elif name == "ic_shutter":
        Circ(12, 12, 8.6, w=2.1)
        Circ(12, 12, 4.0, filled=True)
    elif name == "ic_record":
        Dot(12, 12, 5.0)
    elif name == "ic_stop":
        Rect(6.3, 6.3, 17.7, 17.7, r=2.0, filled=True)
    elif name == "ic_eye_off":
        low = _bez((2.6, 12), (5.6, 16.8), (8.8, 18.2), (12, 18.2), 14) + \
              _bez((12, 18.2), (15.2, 18.2), (18.4, 16.8), (21.4, 12), 14)[1:]
        up = _bez((21.4, 12), (18.4, 7.2), (15.2, 5.8), (12, 5.8), 14) + \
             _bez((12, 5.8), (8.8, 5.8), (5.6, 7.2), (2.6, 12), 14)[1:]
        L(low)
        L(up)
        Circ(12, 12, 2.7)
        L([(4.2, 4.2), (19.8, 19.8)])
    elif name == "ic_exit":
        L([(9.5, 4.2), (6.6, 4.2), (5.6, 5.2), (5.6, 18.8), (6.6, 19.8), (9.5, 19.8)])
        L([(10.6, 12), (20, 12)])
        L([(15.8, 7.8), (20, 12), (15.8, 16.2)])
    elif name == "ic_af":
        L([(4, 9), (4, 5.6), (5.6, 4), (9, 4)])
        L([(15, 4), (18.4, 4), (20, 5.6), (20, 9)])
        L([(20, 15), (20, 18.4), (18.4, 20), (15, 20)])
        L([(9, 20), (5.6, 20), (4, 18.4), (4, 15)])
        Dot(12, 12, 1.8)
    elif name == "ic_frame":
        L([(4, 9), (4, 5.4), (5.4, 4), (9, 4)])
        L([(15, 4), (18.6, 4), (20, 5.4), (20, 9)])
        L([(20, 15), (20, 18.6), (18.6, 20), (15, 20)])
        L([(9, 20), (5.4, 20), (4, 18.6), (4, 15)])
    elif name == "ic_save":
        L([(12, 3.8), (12, 14)])
        L([(8, 10.2), (12, 14.2), (16, 10.2)])
        L([(4.6, 15.4), (4.6, 18.8), (5.8, 20), (18.2, 20), (19.4, 18.8), (19.4, 15.4)])
    elif name == "ic_log":
        Rect(5, 3.2, 19, 20.8, r=2.4)
        L([(8.6, 8.2), (15.4, 8.2)])
        L([(8.6, 12.2), (15.4, 12.2)])
        L([(8.6, 16.2), (12.8, 16.2)])
    elif name == "ic_close":
        L([(6.2, 6.2), (17.8, 17.8)])
        L([(17.8, 6.2), (6.2, 17.8)])
    elif name == "ic_back":
        L([(14.6, 5.4), (8, 12), (14.6, 18.6)])
    elif name == "ic_chevron":
        L([(9.4, 5.4), (16, 12), (9.4, 18.6)])
    elif name == "ic_arrow_right":
        L([(4.5, 12), (19, 12)])
        L([(14.2, 7.2), (19, 12), (14.2, 16.8)])
    elif name == "ic_wifi":
        Dot(12, 18.2, 1.5)
        for r in (5.2, 10.2):
            c.d.arc([(ox + (12 - r) * s) * c.k, (oy + (18.2 - r) * s) * c.k, (ox + (12 + r) * s) * c.k, (oy + (18.2 + r) * s) * c.k],
                    start=228, end=312, fill=col, width=max(1, int(round(wd(2.0) * c.k))))
    elif name == "ic_share":
        for (u, v) in ((17.6, 5.4), (6.4, 12), (17.6, 18.6)):
            Dot(u, v, 2.3)
        L([(8.5, 10.9), (15.5, 6.5)])
        L([(8.5, 13.1), (15.5, 17.5)])
    elif name == "ic_trash":
        L([(4.5, 7), (19.5, 7)])
        L([(9.5, 7), (9.5, 5.2), (10.3, 4.4), (13.7, 4.4), (14.5, 5.2), (14.5, 7)])
        L([(6.6, 7), (7.5, 18.8), (8.6, 19.7), (15.4, 19.7), (16.5, 18.8), (17.4, 7)])
        L([(10.2, 10.6), (10.2, 16.4)])
        L([(13.8, 10.6), (13.8, 16.4)])
    elif name == "ic_lock":
        Rect(5, 10.6, 19, 20, r=2.6)
        L([(8, 10.6), (8, 8.2)] + _bez((8, 8.2), (8, 5.6), (9.9, 4.2), (12, 4.2), 8)[1:] +
          _bez((12, 4.2), (14.1, 4.2), (16, 5.6), (16, 8.2), 8)[1:] + [(16, 10.6)])
        Dot(12, 15.2, 1.4)
    elif name == "ic_alert":
        L([(12, 3.8), (21.4, 19.4), (2.6, 19.4)], closed=True)
        L([(12, 9.4), (12, 14.0)])
        Dot(12, 16.8, 1.25)
    elif name == "ic_error":
        Circ(12, 12, 8.6)
        L([(12, 7.4), (12, 12.8)])
        Dot(12, 16.4, 1.3)
    elif name == "ic_check_circle":
        Circ(12, 12, 8.6)
        L([(7.9, 12.2), (10.9, 15.2), (16.2, 9.5)])
    elif name == "ic_info":
        Circ(12, 12, 8.6)
        L([(12, 11.0), (12, 16.2)])
        Dot(12, 7.8, 1.3)
    elif name == "ic_grid":
        Rect(4, 4, 20, 20, r=2.4)
        L([(9.33, 4), (9.33, 20)])
        L([(14.67, 4), (14.67, 20)])
        L([(4, 9.33), (20, 9.33)])
        L([(4, 14.67), (20, 14.67)])
    elif name == "ic_peaking":
        L([(12, 3.6), (14.3, 9.7), (20.4, 12), (14.3, 14.3), (12, 20.4), (9.7, 14.3), (3.6, 12), (9.7, 9.7)],
          closed=True)
        Dot(18.8, 5.4, 1.1)
    elif name == "ic_zebra":
        Rect(4, 4, 20, 20, r=2.6)
        L([(7.6, 16.4), (16.4, 7.6)])
        L([(5.4, 12.0), (12.0, 5.4)])
        L([(12.0, 18.6), (18.6, 12.0)])
    elif name == "ic_histogram":
        L([(4.5, 20), (19.5, 20)])
        Rect(6.0, 12.6, 8.9, 20, r=1.0, filled=True)
        Rect(10.5, 7.6, 13.4, 20, r=1.0, filled=True)
        Rect(15.0, 10.6, 17.9, 20, r=1.0, filled=True)
    elif name == "ic_phone":
        Rect(6.6, 2.8, 17.4, 21.2, r=2.8)
        Dot(12, 17.9, 1.35)
    elif name == "ic_batt":
        Rect(2.5, 7.5, 18.5, 16.5, r=2.8)
        L([(21, 10.4), (21, 13.6)])
    elif name == "ic_check":
        L([(5.4, 12.5), (10.0, 17.0), (18.8, 7.4)])
    elif name == "ic_dots":
        Dot(6, 12, 1.6)
        Dot(12, 12, 1.6)
        Dot(18, 12, 1.6)
    elif name == "ic_logo":
        L([(5, 10.5), (5, 6.8), (6.8, 5), (10.5, 5)])
        L([(13.5, 5), (17.2, 5), (19, 6.8), (19, 10.5)])
        L([(19, 13.5), (19, 17.2), (17.2, 19), (13.5, 19)])
        L([(10.5, 19), (6.8, 19), (5, 17.2), (5, 13.5)])
        Dot(12, 12, 2.5)
    elif name == "ic_expand":
        L([(14, 10), (20, 4)])
        L([(15, 4), (20, 4), (20, 9)])
        L([(10, 14), (4, 20)])
        L([(9, 20), (4, 20), (4, 15)])
    elif name == "ic_reset":
        # circular arrow, open on the right, arrow head at the upper-right end
        c.d.arc([(ox + 4.4 * s) * c.k, (oy + 4.4 * s) * c.k, (ox + 19.6 * s) * c.k, (oy + 19.6 * s) * c.k],
                start=55, end=322, fill=col, width=max(1, int(round(wd(2.0) * c.k))))
        L([(13.8, 6.4), (17.9, 7.0), (16.9, 2.9)])
    elif name == "ic_burst":
        Rect(4, 4, 12.5, 12.5, r=2.0)
        L([(15.5, 8), (20, 8), (20, 20), (8, 20), (8, 15.5)])
    elif name == "ic_chevron_down":
        L([(5.4, 9.4), (12, 16), (18.6, 9.4)])
    elif name == "ic_check_small":
        L([(5.4, 12.5), (10.0, 17.0), (18.8, 7.4)])
    else:
        raise KeyError("unknown icon " + name)


# ---------------------------------------------------------------------------
# Procedural 640x480 stand-in "live view" scenes
# ---------------------------------------------------------------------------
def _clamp(v, a=0.0, b=1.0):
    return a if v < a else (b if v > b else v)


def _sstep(e0, e1, x):
    t = _clamp((x - e0) / (e1 - e0))
    return t * t * (3 - 2 * t)


def _mixc(a, b, t):
    return (a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t)


_scene_cache = {}


def make_sunset_scene():
    if "sunset" in _scene_cache:
        return _scene_cache["sunset"].copy()
    W, H = 640, 480
    rnd = random.Random(7)
    img = Image.new("RGB", (W, H))
    px = img.load()
    # sky stops (y 0..300)
    sky = [(0.0, (13, 20, 42)), (0.30, (34, 40, 84)), (0.55, (96, 58, 108)),
           (0.76, (206, 96, 92)), (0.90, (250, 146, 92)), (1.0, (255, 190, 124))]
    def skycol(t):
        t = _clamp(t)
        for i in range(len(sky) - 1):
            if sky[i][0] <= t <= sky[i + 1][0]:
                u = (t - sky[i][0]) / (sky[i + 1][0] - sky[i][0])
                return _mixc(sky[i][1], sky[i + 1][1], u)
        return sky[-1][1]

    sunx, suny = 424.0, 246.0
    hor = 302
    # ridges (computed per x)
    def ridge_far(x):
        return 281 + 17 * math.sin(x * 0.0092 + 0.6) + 8 * math.sin(x * 0.027 + 1.9) + 3.2 * math.sin(x * 0.061 + 0.4)
    def ridge_mid(x):
        return 296 + 13 * math.sin(x * 0.0068 + 2.4) + 6 * math.sin(x * 0.022 + 0.2) + 2.2 * math.sin(x * 0.05 + 1.0)
    def ridge_left(x):
        # headland on the left, slopes down to the bottom-left corner (no vertical cut)
        if x > 304:
            return 900.0
        t = _sstep(236, 28, x)
        return 302 + 50 * t + max(0.0, 304 - x) * 1.45 + 3.5 * math.sin(x * 0.07)
    def ridge_right(x):
        if x < 548:
            return 900.0
        t = _sstep(548, 640, x)
        return 306 + 28 * t + max(0.0, x - 600) * 1.6 + 3 * math.sin(x * 0.09)

    for y in range(H):
        for x in range(W):
            if y < hor:
                t = y / float(hor - 60)
                col = skycol(t)
                # streaky clouds
                cl = (0.55 * math.sin(x * 0.013 + 1.4 * math.sin(y * 0.055 + 0.6) + y * 0.021) +
                      0.30 * math.sin(x * 0.031 - y * 0.085 + 2.1) +
                      0.15 * math.sin(x * 0.07 + y * 0.13 + 0.3))
                band = _sstep(0.45, 0.9, cl) * _sstep(16, 70, y) * (1.0 - _sstep(150, 250, y))
                warm = _sstep(60, 250, y)
                cloud_col = _mixc((74, 62, 106), (255, 150, 112), warm)
                col = _mixc(col, cloud_col, band * 0.62)
                # sun glow
                d = math.hypot(x - sunx, (y - suny) * 1.02)
                glow = math.exp(-(d / 96.0) ** 2) * 0.62 + math.exp(-(d / 34.0) ** 2) * 0.55
                col = _mixc(col, (255, 214, 150), _clamp(glow))
                # sun disc + blown core
                disc = _sstep(18.5, 15.5, d)
                col = _mixc(col, (255, 250, 236), disc)
                core = _sstep(13.0, 11.0, d)
                col = _mixc(col, (255, 255, 251), core)
                # haze near horizon
                hz = _sstep(250, 302, y)
                col = _mixc(col, (255, 168, 108), hz * 0.22)
            else:
                # water: mirror sky
                depth = y - hor
                my = hor - depth * 1.25 - 18
                col = skycol(my / float(hor - 60)) if my > 0 else (40, 36, 70)
                dark = 0.74 - 0.20 * _sstep(0, 150, depth)
                col = (col[0] * dark + 6, col[1] * dark + 5, col[2] * dark + 14)
                # horizontal ripples
                rip = 0.5 + 0.5 * math.sin(y * 0.92 + 2.4 * math.sin(x * 0.018 + depth * 0.012) +
                                           0.9 * math.sin(x * 0.055 - y * 0.21))
                col = _mixc(col, (255, 190, 140), 0.15 * _sstep(0.60, 0.98, rip) * (0.35 + 0.65 * (1 - _sstep(60, 170, depth))))
                # sun reflection path
                path_c = sunx + 0.10 * depth + 10 * math.sin(depth * 0.16)
                path_w = 20 + depth * 0.5
                sp = math.exp(-((x - path_c) / path_w) ** 2)
                shimmer = 0.5 + 0.5 * math.sin(y * 1.35 + math.sin(x * 0.06 + y * 0.2) * 2.4 + x * 0.02)
                k = sp * _sstep(0.30, 0.95, shimmer) * math.exp(-(depth / 150.0) ** 2)
                col = _mixc(col, (255, 224, 182), _clamp(k * 0.92))
                # blown specular sparks along the sun path
                spark = sp * _sstep(0.86, 0.99, shimmer) * (1.0 - _sstep(42, 105, depth))
                col = _mixc(col, (255, 255, 250), _clamp(spark * 1.15))
            # mountains (in front of sky/water)
            rf = ridge_far(x)
            if y > rf and y < hor + 6:
                hz = _sstep(0, 30, y - rf)
                mcol = _mixc((150, 104, 128), (70, 68, 118), hz)
                col = _mixc(col, mcol, 1.0)
            rm = ridge_mid(x)
            if y > rm and y < hor + 12:
                hz = _sstep(0, 24, y - rm)
                mcol = _mixc((112, 82, 122), (44, 42, 86), hz)
                col = _mixc(col, mcol, 1.0)
            rl = ridge_left(x)
            if y > rl:
                t = _sstep(0, 46, y - rl)
                col = _mixc((58, 46, 78), (16, 18, 36), t)
            rrg = ridge_right(x)
            if y > rrg:
                t = _sstep(0, 30, y - rrg)
                col = _mixc((52, 42, 74), (18, 18, 36), t)
            # vignette
            dx = (x - W * 0.5) / (W * 0.5)
            dy = (y - H * 0.5) / (H * 0.5)
            vg = 1.0 - 0.26 * _clamp((dx * dx + dy * dy) * 0.62) ** 1.2
            col = (col[0] * vg, col[1] * vg, col[2] * vg)
            g = rnd.randint(-3, 3)
            px[x, y] = (int(_clamp(col[0] + g, 0, 255)), int(_clamp(col[1] + g, 0, 255)),
                        int(_clamp(col[2] + g, 0, 255)))

    d = ImageDraw.Draw(img, "RGBA")
    # boat silhouette
    bx, by = 322, 350
    d.polygon([(bx - 26, by), (bx + 30, by), (bx + 22, by + 7), (bx - 19, by + 7)], fill=(22, 20, 40, 255))
    d.line([(bx + 2, by), (bx + 2, by - 28)], fill=(22, 20, 40, 255), width=2)
    d.polygon([(bx + 4, by - 26), (bx + 4, by - 2), (bx + 25, by - 2)], fill=(30, 24, 48, 255))
    d.ellipse([bx + 0, by - 34, bx + 6, by - 28], fill=(255, 196, 110, 255))
    # reflection of the boat
    for i in range(5):
        yy = by + 11 + i * 5
        wdt = 22 - i * 3
        d.line([(bx - wdt, yy), (bx + wdt, yy + 1)], fill=(14, 14, 30, 150 - i * 24), width=2)
    # birds
    for (bx2, by2, sc) in ((300, 128, 1.0), (322, 118, 0.75), (283, 112, 0.62), (346, 104, 0.55), (262, 132, 0.5)):
        d.line([(bx2 - 7 * sc, by2 - 3 * sc), (bx2, by2 + sc), (bx2 + 7 * sc, by2 - 3 * sc)],
               fill=(30, 26, 46, 220), width=max(1, int(round(2 * sc))))
    # reeds bottom-left foreground
    for i in range(16):
        x0 = -8 + i * 6.8
        h = 52 + (i * 37) % 46
        bend = 10 + (i * 13) % 18
        pts = [(x0 + bend * (t ** 2) + 2.2 * math.sin(t * 4 + i), H + 4 - h * t) for t in [k / 8.0 for k in range(9)]]
        d.line(pts, fill=(10, 12, 24, 255), width=3 if i % 3 == 0 else 2)
    # light sharpen / final grade
    img = img.filter(ImageFilter.UnsharpMask(radius=1.2, percent=45, threshold=2))
    _scene_cache["sunset"] = img.copy()
    return img


def make_city_scene():
    if "city" in _scene_cache:
        return _scene_cache["city"].copy()
    W, H = 640, 480
    rnd = random.Random(21)
    img = Image.new("RGB", (W, H))
    px = img.load()
    # sky stops
    sky = [(0.0, (8, 10, 30)), (0.35, (24, 20, 62)), (0.62, (78, 38, 96)),
           (0.84, (176, 68, 100)), (1.0, (255, 126, 92))]
    def skycol(t):
        t = _clamp(t)
        for i in range(len(sky) - 1):
            if sky[i][0] <= t <= sky[i + 1][0]:
                u = (t - sky[i][0]) / (sky[i + 1][0] - sky[i][0])
                return _mixc(sky[i][1], sky[i + 1][1], u)
        return sky[-1][1]
    glowx, glowy = 486.0, 322.0
    hor = 330
    for y in range(H):
        for x in range(W):
            if y < hor + 40:
                t = y / float(hor + 20)
                col = skycol(t)
                d = math.hypot((x - glowx) * 0.8, (y - glowy) * 1.25)
                col = _mixc(col, (255, 150, 100), _clamp(math.exp(-(d / 130.0) ** 2) * 0.55) * (1 - _sstep(hor - 10, hor + 40, y)))
            else:
                col = (12, 13, 30)
            dx = (x - W * 0.5) / (W * 0.5)
            dy = (y - H * 0.5) / (H * 0.5)
            vg = 1.0 - 0.22 * _clamp((dx * dx + dy * dy) * 0.6)
            col = (col[0] * vg, col[1] * vg, col[2] * vg)
            g = rnd.randint(-2, 2)
            px[x, y] = (int(_clamp(col[0] + g, 0, 255)), int(_clamp(col[1] + g, 0, 255)),
                        int(_clamp(col[2] + g, 0, 255)))
    d = ImageDraw.Draw(img, "RGBA")

    # --- far skyline (hazy)
    x = -10
    while x < W + 10:
        w = rnd.randint(22, 46)
        top = rnd.randint(214, 286)
        d.rectangle([x, top, x + w, hor + 30], fill=(34, 30, 70, 255))
        if rnd.random() < 0.5:
            d.rectangle([x + w * 0.3, top - 12, x + w * 0.3 + 3, top], fill=(34, 30, 70, 255))
        for _ in range(rnd.randint(1, 4)):
            wx = rnd.randint(x + 3, x + w - 6)
            wy = rnd.randint(top + 6, hor - 6)
            d.rectangle([wx, wy, wx + 3, wy + 4], fill=rnd.choice([(255, 196, 120, 210), (255, 150, 110, 180)]))
        x += w + rnd.randint(0, 5)

    # --- mid buildings (darker, with windows and neon)
    x = -14
    mid = []
    while x < W + 10:
        w = rnd.randint(44, 84)
        top = rnd.randint(150, 282)
        mid.append((x, top, w))
        d.rectangle([x, top, x + w, H], fill=(17, 17, 38, 255))
        d.rectangle([x, top, x + 3, H], fill=(26, 24, 54, 255))
        # roof details
        if rnd.random() < 0.6:
            rx = x + rnd.randint(6, max(7, w - 14))
            d.rectangle([rx, top - 16, rx + 4, top], fill=(17, 17, 38, 255))
            d.ellipse([rx - 2, top - 22, rx + 6, top - 14], fill=(255, 70, 70, 255))
            d.ellipse([rx - 8, top - 30, rx + 12, top - 10], fill=(255, 70, 70, 45))
        # windows
        cols_n = max(2, w // 14)
        rows_n = max(3, (H - top - 60) // 16)
        for r in range(rows_n):
            for q in range(cols_n):
                if rnd.random() < 0.42:
                    wx = x + 6 + q * ((w - 10) / cols_n) + 2
                    wy = top + 12 + r * 16
                    if wy < 372:
                        wc = rnd.choice([(255, 206, 130, 235), (255, 182, 106, 215), (255, 228, 170, 230),
                                         (120, 226, 240, 220), (255, 128, 168, 210)])
                        d.rectangle([wx, wy, wx + 7, wy + 8], fill=wc)
        x += w + rnd.randint(-4, 10)

    # neon signs on some buildings
    neon = [(58, 236, 250, 44, 18, (120, 232, 245)),
            (150, 262, 276, 46, 20, (255, 120, 170)),
            (520, 216, 574, 236, 18, (255, 190, 110))]
    for (x0, y0, x1, y1, hh, col) in neon:
        d.rounded_rectangle([x0, y0, x1, y0 + hh], radius=4, fill=(col[0], col[1], col[2], 240))

    # --- road / plaza with reflections (y > 372)
    d.rectangle([0, 372, W, H], fill=(13, 13, 28, 255))
    d.rectangle([0, 368, W, 380], fill=(8, 8, 18, 255))
    # lamp posts + warm lamps
    lamps = [(96, 352, 8), (252, 346, 9), (414, 350, 9), (566, 344, 8)]
    for (lx, ly, lr) in lamps:
        d.rectangle([lx - 2, ly, lx + 2, 438], fill=(6, 6, 14, 255))
        d.rounded_rectangle([lx - 14, ly - 4, lx + 14, ly + 2], radius=3, fill=(10, 10, 22, 255))
    # wet reflections: vertical soft streaks below lights
    refl = [(96, (255, 190, 110)), (252, (255, 190, 110)), (414, (255, 190, 110)), (566, (255, 190, 110)),
            (60, (120, 232, 245)), (208, (255, 120, 170)), (546, (255, 190, 110)), (330, (255, 140, 110))]
    for (rx, col) in refl:
        for i in range(26):
            yy = 376 + i * 4
            wdt = 8 + i * 0.9 * (0.7 + 0.3 * math.sin(i * 1.7 + rx))
            a = int(88 * (1 - i / 26.0) ** 1.3 * (0.6 + 0.4 * math.sin(i * 2.1 + rx)))
            if a > 4:
                d.line([(rx - wdt, yy), (rx + wdt, yy)], fill=(col[0], col[1], col[2], a), width=3)
    # person with umbrella silhouette
    ux, uy = 318, 300
    d.pieslice([ux - 54, uy - 40, ux + 54, uy + 62], start=180, end=360, fill=(8, 8, 18, 255))
    d.rectangle([ux - 2, uy + 4, ux + 2, uy + 54], fill=(8, 8, 18, 255))
    d.rounded_rectangle([ux - 15, uy + 40, ux + 13, uy + 96], radius=9, fill=(8, 8, 18, 255))
    d.rectangle([ux - 11, uy + 92, ux - 3, uy + 148], fill=(8, 8, 18, 255))
    d.rectangle([ux + 2, uy + 92, ux + 10, uy + 146], fill=(8, 8, 18, 255))
    # umbrella highlight rim from neon
    d.arc([ux - 54, uy - 40, ux + 54, uy + 62], start=205, end=262, fill=(255, 130, 170, 160), width=3)

    # foreground railing (gives strong edges for peaking)
    rail = (8, 8, 16, 255)
    d.rectangle([0, 402, W, 408], fill=rail)
    d.rectangle([0, 448, W, 452], fill=rail)
    for xx in range(20, W, 86):
        d.rectangle([xx, 402, xx + 6, H], fill=rail)

    # --- bokeh (out of focus lights)
    bokeh = [(70, 318, 20, (255, 180, 110), 70), (132, 336, 12, (255, 140, 120), 60),
             (190, 312, 16, (120, 225, 240), 52), (244, 328, 11, (255, 200, 130), 70),
             (392, 322, 14, (255, 170, 110), 62), (452, 338, 10, (255, 120, 160), 55),
             (506, 316, 19, (120, 225, 240), 48), (588, 330, 15, (255, 190, 120), 66),
             (36, 342, 10, (255, 150, 170), 48), (476, 300, 8, (255, 220, 160), 70)]
    for (bx, by, br, col, a) in bokeh:
        d.ellipse([bx - br * 1.9, by - br * 1.9, bx + br * 1.9, by + br * 1.9], fill=(col[0], col[1], col[2], int(a * 0.16)))
        d.ellipse([bx - br, by - br, bx + br, by + br], fill=(col[0], col[1], col[2], int(a * 0.40)),
                  outline=(col[0], col[1], col[2], int(a * 0.85)), width=2)
    # lamp cores
    for (lx, ly, lr) in lamps:
        for k in range(4, 0, -1):
            rad = lr * k / 1.4
            d.ellipse([lx - rad, ly - rad, lx + rad, ly + rad], fill=(255, 226, 170, 40 if k > 1 else 150))
        d.ellipse([lx - 4, ly - 4, lx + 4, ly + 4], fill=(255, 244, 224, 255))

    img = img.filter(ImageFilter.UnsharpMask(radius=1.1, percent=40, threshold=2))
    _scene_cache["city"] = img.copy()
    return img


def scene_luma(img):
    g = img.convert("L")
    return g


def scene_histogram(img):
    g = img.resize((320, 240), Image.BILINEAR).convert("L")
    data = g.tobytes()
    hist = [0] * 256
    for v in data:
        hist[v] += 1
    n = float(len(data))
    low = 100.0 * (hist[0] + hist[1] + hist[2]) / n
    high = 100.0 * (hist[253] + hist[254] + hist[255]) / n
    return hist, max(hist), low, high


def zebra_mask(scene):
    """RGBA overlay (640x480) with dark diagonal stripes on luma >= 235."""
    g = scene.convert("L")
    data = g.tobytes()
    ov = Image.new("RGBA", scene.size, (0, 0, 0, 0))
    px = ov.load()
    W, H = scene.size
    for y in range(H):
        row = y * W
        for x in range(W):
            if data[row + x] >= 235 and ((x + y) & 7) < 3:
                px[x, y] = (0, 0, 0, 184)
    return ov


def peaking_mask(scene, threshold=150):
    """RGBA overlay (640x480) with red edges (|Gx|+|Gy| > threshold)."""
    g = scene.convert("L")
    lum = g.tobytes()
    W, H = scene.size
    ov = Image.new("RGBA", scene.size, (0, 0, 0, 0))
    px = ov.load()
    for y in range(1, H - 1):
        r = y * W
        ru = r - W
        rd = r + W
        for x in range(1, W - 1):
            gx = (lum[ru + x + 1] + 2 * lum[r + x + 1] + lum[rd + x + 1]) - (lum[ru + x - 1] + 2 * lum[r + x - 1] + lum[rd + x - 1])
            gy = (lum[rd + x - 1] + 2 * lum[rd + x] + lum[rd + x + 1]) - (lum[ru + x - 1] + 2 * lum[ru + x] + lum[ru + x + 1])
            mag = abs(gx) + abs(gy)
            if mag > threshold:
                a = 255 if mag > threshold * 2 else 204
                px[x, y] = (255, 59, 48, a)
    return ov

# ===========================================================================
# v0.2.1 "pro monitor, no overlays" - components and layouts
# ===========================================================================
RAIL_BG = "#0B0E12"
TILE_BG = "#151A21"
TILE_BG_DIS = "#10141A"
TILE_BORDER = "#28303D"
TILE_BORDER_DIS = "#1D2530"
TILE_ON_BG = "#2A1812"
TILE_ON_BORDER = "#FF6A3D"
LED_OFF = "#3D4756"
VAL_OFF = "#8A94A3"
VAL_WHITE = "#E9EEF5"
PANEL_DIV = "#1A212B"
TXT_1 = (233, 238, 245, 255)
TXT_2 = (150, 160, 176, 255)
TXT_3 = (116, 127, 143, 255)


class Layer:
    """Transparent RGBA drawing layer positioned over a base Canvas (working px aligned)."""

    def __init__(self, base, x, y, w, h):
        self.k = base.k
        self.W = int(round(w * base.k))
        self.H = int(round(h * base.k))
        self.ox, self.oy = x, y
        self.img = Image.new("RGBA", (self.W, self.H), (0, 0, 0, 0))
        self.d = ImageDraw.Draw(self.img, "RGBA")

    def commit(self, base):
        paste_rgba(base, self.img, int(round(self.ox * base.k)), int(round(self.oy * base.k)))


def _col(c, a=1.0):
    return C(c, a) if not (isinstance(c, tuple) and len(c) == 4) else c


def spinner(c, cx, cy, r, color, w=1.8, start=40, extent=270, track=None):
    k = c.k
    if track is not None:
        c.d.arc([(cx - r) * k, (cy - r) * k, (cx + r) * k, (cy + r) * k], start=0, end=360,
                fill=track, width=max(1, int(round(w * k))))
    c.d.arc([(cx - r) * k, (cy - r) * k, (cx + r) * k, (cy + r) * k], start=start, end=start + extent,
            fill=_col(color), width=max(1, int(round(w * k))))


# ---------------------------------------------------------------------------
# Status primitives (plain text / icons on opaque rail, no plates)
# ---------------------------------------------------------------------------
def battery_icon(c, x, cy, pct, col=(226, 232, 240, 255)):
    rr(c, x, cy - 5.0, 19.0, 10.0, 2.6, outline=col, ow=1.3)
    rr(c, x + 20.3, cy - 2.0, 2.2, 4.0, 1.0, fill=col)
    lvl = max(1.6, 14.4 * pct / 100.0)
    rr(c, x + 2.3, cy - 2.6, lvl, 5.2, 1.0, fill=col)


def _sep_dot(c, x, cy, r=1.6, col=(255, 255, 255, 70)):
    ellipse(c, x, cy, r, fill=col)


def status_line1(c, x, cy, live=True, waiting=False, fps="59.4", res="640x480", fs=13.0, maxw=None):
    cur = x
    if waiting:
        radial_glow(c, cur + 4, cy, 10, WARN, alpha=0.30)
        ellipse(c, cur + 4, cy, 4.0, fill=C(WARN))
        cur += 8 + 7
        text(c, cur, cy, "ожидание кадров…", fs, TXT_1, "med", "lm")
        return cur + tw(c, "ожидание кадров…", fs, "med")
    radial_glow(c, cur + 4, cy, 10, SUCCESS, alpha=0.28)
    ellipse(c, cur + 4, cy, 4.0, fill=C(SUCCESS))
    cur += 8 + 7
    s_fps = str(fps)
    text(c, cur, cy, s_fps, fs, TXT_1, "med", "lm")
    cur += tw(c, s_fps, fs, "med")
    unit = " к/с"
    text(c, cur, cy, unit, fs - 0.5, TXT_2, "reg", "lm")
    cur += tw(c, unit, fs - 0.5, "reg")
    cur += 8
    _sep_dot(c, cur, cy)
    cur += 8
    text(c, cur, cy, res.replace("x", "×"), fs, TXT_1, "med", "lm")
    cur += tw(c, res.replace("x", "×"), fs, "med")
    return cur


def status_line2(c, x, cy, batt=82, free=None, fs=13.0):
    cur = x
    battery_icon(c, cur, cy, batt)
    cur += 26.5
    sb = "%d%%" % batt
    text(c, cur, cy, sb, fs, TXT_1, "med", "lm")
    cur += tw(c, sb, fs, "med")
    if free:
        cur += 8
        _sep_dot(c, cur, cy)
        cur += 8
        a = "своб. "
        text(c, cur, cy, a, fs - 0.5, TXT_2, "reg", "lm")
        cur += tw(c, a, fs - 0.5, "reg")
        text(c, cur, cy, free, fs, TXT_1, "med", "lm")
        cur += tw(c, free, fs, "med")
    return cur


# ---------------------------------------------------------------------------
# Controls
# ---------------------------------------------------------------------------
def header_btn(c, x, y, w, h, ic, label, tone="neutral"):
    rr(c, x, y, w, h, 12, fill=TILE_BG, outline=TILE_BORDER, ow=1)
    if tone == "danger":
        icon(c, ic, x + w / 2, y + 17.5, 17, (255, 190, 182, 240), sw=2.0)
        text(c, x + w / 2, y + 37.5, label, 8.5, (255, 176, 168, 235), "med", "mm", tracking=0.05)
    else:
        icon(c, ic, x + w / 2, y + 17.5, 17, (226, 232, 240, 240), sw=2.0)
        text(c, x + w / 2, y + 37.5, label, 8.5, TXT_2, "med", "mm", tracking=0.05)


def tabs_capsule(c, x, y, w, h, active, locked=False, fs=13.5):
    rr(c, x, y, w, h, 12, fill="#0F1419", outline=TILE_BORDER, ow=1)
    pad = 4.0
    lock_w = 20.0 if locked else 0.0
    seg_w = (w - 2 * pad - lock_w) / 2.0
    items = [("ic_photo", "Фото"), ("ic_video", "Видео")]
    for i, (ic, label) in enumerate(items):
        sx = x + pad + i * seg_w
        sy = y + pad
        sh = h - 2 * pad
        is_act = (i == active)
        if is_act:
            rr(c, sx, sy, seg_w - (2 if locked else 0), sh, 9, fill=C(ACCENT_DEEP, 0.95 if locked else 1.0),
               outline=(255, 255, 255, 34), ow=1)
            col = (255, 255, 255, 255 if not locked else 235)
        else:
            col = (150, 160, 176, 255) if not locked else (120, 130, 146, 120)
        wtxt = tw(c, label, fs, "med")
        total = 16 + 5 + wtxt
        cx0 = sx + (seg_w - total) / 2.0
        icon(c, ic, cx0 + 8, y + h / 2, 16, col, sw=2.0)
        text(c, cx0 + 16 + 5, y + h / 2, label, fs, col, "med", "lm")
    if locked:
        icon(c, "ic_lock", x + w - 13, y + h / 2, 13, (255, 255, 255, 170), sw=2.2)


def tile(c, x, y, w, h, ic, label, value, on=False, disabled=False, unavailable=False, led=True, fs_val=12.5):
    """Camera-style function tile. Square (2-col grid) or wide (w >= 140)."""
    if disabled:
        fill, border, bw = "#10141A", TILE_BORDER_DIS, 1.0
        c_ic, c_lab, c_val = (90, 100, 114, 255), (96, 106, 120, 255), (110, 120, 134, 255)
    elif unavailable:
        fill, border, bw = "#13161A", "#3A3428", 1.0
        c_ic, c_lab, c_val = (120, 128, 140, 255), (116, 124, 136, 255), C(WARN_TEXT)
    elif on:
        fill, border, bw = TILE_ON_BG, TILE_ON_BORDER, 1.5
        c_ic, c_lab, c_val = C(ACCENT), (255, 166, 136, 235), C(ACCENT_TEXT)
    else:
        fill, border, bw = TILE_BG, TILE_BORDER, 1.0
        c_ic, c_lab, c_val = (166, 176, 191, 255), TXT_3, VAL_WHITE
    rr(c, x, y, w, h, 12, fill=fill, outline=border, ow=bw)
    if w >= 140:
        icon(c, ic, x + 24, y + h / 2, 18, c_ic, sw=2.0)
        tx = x + 44
        text(c, tx, y + 21.5, label, 9.5, c_lab, "med", "lm", tracking=0.05)
        text(c, tx, y + 39.5, value, fs_val + 0.5, c_val, "med", "lm")
        bx = x + w - 17
        by = y + 18
    else:
        icon(c, ic, x + 18, y + 15, 16, c_ic, sw=2.0)
        text(c, x + 10, y + 31, label, 8.8, c_lab, "med", "lm", tracking=0.04)
        text(c, x + 10, y + 46, value, fs_val, c_val, "med", "lm")
        bx = x + w - 13.5
        by = y + 15
    if unavailable:
        icon(c, "ic_lock", bx, by, 12, C(WARN), sw=2.2)
    elif led and not disabled:
        if on:
            radial_glow(c, bx, by, 9, ACCENT, alpha=0.38)
            ellipse(c, bx, by, 3.4, fill=C(ACCENT))
        else:
            ellipse(c, bx, by, 3.4, fill=LED_OFF)


def _led(c, x, y, on, r=3.5):
    if on:
        radial_glow(c, x, y, 10, ACCENT, alpha=0.38)
        ellipse(c, x, y, r, fill=C(ACCENT))
    else:
        ellipse(c, x, y, r, fill=LED_OFF)


def toggle_chip(c, x, y, ic, label, on, fs=13.0, h=48.0, disabled=False):
    pad = 11.0
    w = pad + 16 + 5 + tw(c, label, fs, "med") + 6 + 7 + pad
    if disabled:
        rr(c, x, y, w, h, 12, fill="#10141A", outline=TILE_BORDER_DIS, ow=1)
        icon(c, ic, x + pad + 8, y + h / 2, 16, (90, 100, 114, 255), sw=2.0)
        text(c, x + pad + 21, y + h / 2, label, fs, (96, 106, 120, 255), "med", "lm")
        _led(c, x + w - pad - 3.5, y + h / 2, False)
        return w
    if on:
        rr(c, x, y, w, h, 12, fill=TILE_ON_BG, outline=TILE_ON_BORDER, ow=1.5)
        icon(c, ic, x + pad + 8, y + h / 2, 16, C(ACCENT), sw=2.0)
        text(c, x + pad + 21, y + h / 2, label, fs, (255, 255, 255, 255), "med", "lm")
    else:
        rr(c, x, y, w, h, 12, fill=TILE_BG, outline=TILE_BORDER, ow=1)
        icon(c, ic, x + pad + 8, y + h / 2, 16, (166, 176, 191, 255), sw=2.0)
        text(c, x + pad + 21, y + h / 2, label, fs, (206, 214, 224, 240), "med", "lm")
    _led(c, x + w - pad - 3.5, y + h / 2, on)
    return w


def choice_chip(c, x, y, label, selected, fs=13.5, h=48.0):
    pad = 14.0
    w = pad + tw(c, label, fs, "med") + pad
    if selected:
        rr(c, x, y, w, h, 12, fill=TILE_ON_BG, outline=TILE_ON_BORDER, ow=1.5)
        text(c, x + w / 2, y + h / 2, label, fs, (255, 255, 255, 255), "med", "mm")
    else:
        rr(c, x, y, w, h, 12, fill=TILE_BG, outline=TILE_BORDER, ow=1)
        text(c, x + w / 2, y + h / 2, label, fs, (198, 207, 218, 240), "med", "mm")
    return w


def action_chip(c, x, y, ic, label, value=None, on=False, disabled=False, fs=13.0, h=48.0):
    pad = 11.0
    w = pad + 16 + 5 + tw(c, label, fs, "med")
    if value is not None:
        w += 6 + tw(c, value, fs, "med")
    w += pad
    if disabled:
        rr(c, x, y, w, h, 12, fill="#10141A", outline=TILE_BORDER_DIS, ow=1)
        icon(c, ic, x + pad + 8, y + h / 2, 16, (90, 100, 114, 255), sw=2.0)
        text(c, x + pad + 21, y + h / 2, label, fs, (96, 106, 120, 255), "med", "lm")
        if value is not None:
            text(c, x + w - pad, y + h / 2, value, fs, (110, 120, 134, 255), "med", "rm")
        return w
    rr(c, x, y, w, h, 12, fill=TILE_BG, outline=TILE_BORDER, ow=1)
    icon(c, ic, x + pad + 8, y + h / 2, 16, (166, 176, 191, 255), sw=2.0)
    text(c, x + pad + 21, y + h / 2, label, fs, (218, 225, 234, 245), "med", "lm")
    if value is not None:
        text(c, x + w - pad, y + h / 2, value, fs, C(ACCENT_TEXT) if on else (198, 207, 218, 245), "med", "rm")
    return w


def lock_hint_chip(c, x, y, label, hint, h=48.0, fs=13.0):
    pad = 11.0
    w = pad + 14 + 6 + tw(c, label, fs, "med") + 6 + tw(c, "·", fs, "med") + 6 + tw(c, hint, fs - 0.5, "med") + pad
    rr(c, x, y, w, h, 12, fill="#17150F", outline=(255, 178, 36, 110), ow=1)
    icon(c, "ic_lock", x + pad + 7, y + h / 2, 14, C(WARN), sw=2.2)
    tx = x + pad + 14 + 6
    text(c, tx, y + h / 2, label, fs, (206, 214, 224, 235), "med", "lm")
    tx += tw(c, label, fs, "med") + 6
    text(c, tx, y + h / 2, "·", fs, C(WARN_TEXT), "med", "lm")
    tx += tw(c, "·", fs, "med") + 6
    text(c, tx, y + h / 2, hint, fs - 0.5, C(WARN_TEXT), "med", "lm")
    return w


def segmented(c, x, y, w, h, items, selected, fs=14.0):
    rr(c, x, y, w, h, 12, fill="#0F1419", outline=TILE_BORDER, ow=1)
    pad = 4.0
    sw = (w - 2 * pad) / len(items)
    for i, label in enumerate(items):
        sx = x + pad + i * sw
        if i == selected:
            rr(c, sx, y + pad, sw, h - 2 * pad, 9, fill=C(ACCENT_DEEP), outline=(255, 255, 255, 30), ow=1)
            col = (255, 255, 255, 255)
        else:
            col = (150, 160, 176, 255)
        text(c, sx + sw / 2, y + h / 2, label, fs, col, "med", "mm")


def rec_bar(c, x, y, w, h, kind, label, time_s=None, state="normal"):
    """Full-width recording status bar for the landscape rail (opaque, 30 dp)."""
    if state == "finishing":
        rr(c, x, y, w, h, 8, fill="#0B3F4C", outline=(46, 147, 163, 255), ow=1)
        spinner(c, x + 15, y + h / 2, 5.2, C(BACKUP_STROKE), w=1.8, start=30, extent=250, track=(63, 214, 232, 70))
        text(c, x + 27, y + h / 2, "Сохранение…", 12.0, (207, 240, 247, 245), "med", "lm")
        return
    if kind == "cam" and state == "warn":
        fill, border, c_txt, c_ic = "#3B2909", C(WARN), C(WARN_TEXT), C(WARN)
    elif kind == "cam":
        fill, border, c_txt, c_ic = REC_FILL, (255, 255, 255, 38), (255, 255, 255, 255), (255, 255, 255, 235)
    else:
        fill, border, c_txt, c_ic = BACKUP_FILL, (103, 232, 249, 110), (255, 255, 255, 250), (255, 255, 255, 235)
    rr(c, x, y, w, h, 8, fill=fill, outline=border, ow=1.2 if state == "warn" else 1.0)
    if state == "warn":
        icon(c, "ic_alert", x + 15, y + h / 2, 12, c_ic, sw=2.3)
    else:
        ellipse(c, x + 15, y + h / 2, 3.6, fill=c_ic)
    text(c, x + 25, y + h / 2, label, 11.5, c_txt, "med", "lm", tracking=0.05)
    if time_s:
        text(c, x + w - 11, y + h / 2, time_s, 12.5, c_txt, "med", "rm")


def rec_chip(c, x, y, kind, label, time_s=None, state="normal", h=34.0):
    """Compact pill chip for the portrait record strip."""
    if state == "finishing":
        w = 11 + 12 + 6 + tw(c, "Сохранение…", 12.5, "med") + 11
        rr(c, x, y, w, h, 8, fill="#0B3F4C", outline=(46, 147, 163, 255), ow=1)
        spinner(c, x + 17, y + h / 2, 5.0, C(BACKUP_STROKE), w=1.8, start=30, extent=250, track=(63, 214, 232, 70))
        text(c, x + 29, y + h / 2, "Сохранение…", 12.5, (207, 240, 247, 245), "med", "lm")
        return w
    if kind == "cam" and state == "warn":
        fill, border, c_txt, c_ic = "#3B2909", C(WARN), C(WARN_TEXT), C(WARN)
    elif kind == "cam":
        fill, border, c_txt, c_ic = REC_FILL, (255, 255, 255, 38), (255, 255, 255, 255), (255, 255, 255, 235)
    else:
        fill, border, c_txt, c_ic = BACKUP_FILL, (103, 232, 249, 110), (255, 255, 255, 250), (255, 255, 255, 235)
    w = 11 + 12 + 6 + tw(c, label, 12.5, "med", 0.04) + 6 + tw(c, time_s or "00:00", 12.5, "med") + 11
    rr(c, x, y, w, h, 8, fill=fill, outline=border, ow=1.2 if state == "warn" else 1.0)
    if state == "warn":
        icon(c, "ic_alert", x + 17, y + h / 2, 12, c_ic, sw=2.3)
    else:
        ellipse(c, x + 17, y + h / 2, 3.7, fill=c_ic)
    text(c, x + 27, y + h / 2, label, 12.5, c_txt, "med", "lm", tracking=0.04)
    text(c, x + w - 11, y + h / 2, time_s or "00:00", 12.5, c_txt, "med", "rm")
    return w


def primary_btn(c, x, y, w, h, style="accent", label="СПУСК", icon_name=None, r=16.0):
    k = c.k
    fills = {
        "accent": (ACCENT_DEEP, (255, 255, 255, 34), 1.0, (233, 83, 42, 95)),
        "rec": (REC_FILL, (255, 255, 255, 34), 1.0, (255, 69, 58, 90)),
        "rec_active": (REC_ACTIVE_FILL, C(REC), 2.0, (255, 69, 58, 85)),
        "rec_warn": (REC_UNCONFIRMED_FILL, C(WARN), 2.5, (255, 178, 36, 100)),
        "inflight": (REC_INFLIGHT_FILL, (255, 69, 58, 80), 1.0, None),
        "cancel": ("#2F3845", (255, 255, 255, 34), 1.0, None),
        "disabled": (TILE_BG, TILE_BORDER, 1.0, None),
    }
    fill, border, bw, glow = fills[style]
    if glow:
        shadow(c, x + 2, y + 2, w - 4, h - 4, r - 2, blur=10, dy=4, color=glow, spread=-2)
    rr(c, x, y, w, h, r, fill=fill, outline=border, ow=bw)
    # top inner highlight (hardware key feel)
    if style in ("accent", "rec", "rec_active", "rec_warn"):
        line(c, x + r, y + 1.4, x + w - r, y + 1.4, (255, 255, 255, 36), w=1.2)
    if style == "disabled":
        col = (116, 127, 143, 255)
    elif style == "inflight":
        col = (255, 255, 255, 225)
    else:
        col = (255, 255, 255, 255)
    cy = y + h / 2.0
    if style == "inflight":
        tw_l = tw(c, label, 16.5, "med")
        total = 16 + 9 + tw_l
        sx = x + (w - total) / 2.0
        spinner(c, sx + 8, cy, 7.0, col, w=2.2, start=30, extent=260, track=(255, 255, 255, 50))
        text(c, sx + 16 + 9, cy, label, 16.5, col, "med", "lm")
        return
    is_caps = label.upper() == label and any(ch.isalpha() for ch in label)
    fs = 18.0 if is_caps else 16.5
    tracking = 0.06 if is_caps else 0.01
    lw = tw(c, label, fs, "med", tracking)
    iw = 0.0
    if icon_name == "ic_record":
        iw = 13.0
    elif icon_name == "ic_stop":
        iw = 15.0
    elif icon_name:
        iw = 22.0
    gap = 9.0 if icon_name else 0.0
    total = iw + gap + lw
    sx = x + (w - total) / 2.0
    if icon_name:
        if icon_name == "ic_record":
            ellipse(c, sx + iw / 2, cy, 5.2, fill=col)
        elif icon_name == "ic_stop":
            rr(c, sx + 0.5, cy - 6.5, 13.5, 13.5, 2.2, fill=col)
        else:
            icon(c, icon_name, sx + iw / 2, cy, iw, col, sw=2.1)
    text(c, sx + iw + gap, cy, label, fs, col, "med", "lm", tracking=tracking)


def deck_timer_btn(c, x, y, w, h, timer_sec, disabled=False, r=14.0):
    active = timer_sec and timer_sec > 0
    if disabled:
        rr(c, x, y, w, h, r, fill="#10141A", outline=TILE_BORDER_DIS, ow=1)
        icon(c, "ic_timer", x + 14 + 10, y + h / 2, 20, (90, 100, 114, 255), sw=2.0)
        text(c, x + 14 + 20 + 8, y + h / 2, "Таймер", 13.5, (96, 106, 120, 255), "med", "lm")
        text(c, x + w - 14, y + h / 2, timer_value(timer_sec), 14.5, (110, 120, 134, 255), "med", "rm")
        return
    rr(c, x, y, w, h, r, fill=TILE_ON_BG if active else TILE_BG, outline=TILE_ON_BORDER if active else TILE_BORDER,
       ow=1.5 if active else 1.0)
    icon(c, "ic_timer", x + 14 + 10, y + h / 2, 20, C(ACCENT) if active else (176, 186, 200, 255), sw=2.0)
    text(c, x + 14 + 20 + 8, y + h / 2, "Таймер", 13.5, (222, 228, 236, 240) if not active else (255, 205, 186, 245), "med", "lm")
    text(c, x + w - 14, y + h / 2, timer_value(timer_sec), 14.5, (255, 255, 255, 255) if active else (205, 213, 223, 240), "med", "rm")


def timer_value(sec):
    return "Выкл" if not sec else ("%d с" % sec)


def deck_phone_btn(c, x, y, w, h, mode="idle", r=14.0, disabled=False):
    """mode: idle | rec | finishing."""
    cy = y + h / 2
    if mode == "finishing":
        rr(c, x, y, w, h, r, fill="#0B3F4C", outline=(46, 147, 163, 255), ow=1)
        s = "Сохранение…"
        total = 13 + 7 + tw(c, s, 14.0, "med")
        sx = x + (w - total) / 2.0
        spinner(c, sx + 6.5, cy, 6.0, (190, 240, 248, 235), w=2.0, start=30, extent=250, track=(63, 214, 232, 70))
        text(c, sx + 13 + 7, cy, s, 14.0, (207, 240, 247, 235), "med", "lm")
        return
    if mode == "rec":
        if not disabled:
            shadow(c, x + 2, y + 2, w - 4, h - 4, r - 2, blur=9, dy=3, color=(14, 143, 168, 80), spread=-2)
        rr(c, x, y, w, h, r, fill=BACKUP_FILL if not disabled else "#0C5565", outline=(103, 232, 249, 150), ow=1.2)
        col = (255, 255, 255, 255) if not disabled else (255, 255, 255, 170)
        s = "СТОП ТЕЛ."
        lw = tw(c, s, 14.5, "med", 0.03)
        total = 12 + 7 + lw
        sx = x + (w - total) / 2.0
        rr(c, sx + 0.5, cy - 5.5, 11.0, 11.0, 1.8, fill=col)
        text(c, sx + 12 + 7, cy, s, 14.5, col, "med", "lm", tracking=0.03)
        return
    # idle
    rr(c, x, y, w, h, r, fill="#0C222A", outline=(63, 214, 232, 150), ow=1.2)
    col = C(BACKUP)
    s = "REC ТЕЛ."
    lw = tw(c, s, 14.5, "med", 0.03)
    total = 12 + 7 + lw
    sx = x + (w - total) / 2.0
    ellipse(c, sx + 6, cy, 4.4, fill=col)
    text(c, sx + 12 + 7, cy, s, 14.5, (196, 244, 250, 250), "med", "lm", tracking=0.03)


# ---------------------------------------------------------------------------
# Histogram in a dedicated zone (borderless, no plate)
# ---------------------------------------------------------------------------
_hist_cache = {}


def hist_data(scene):
    key = id(scene)
    if key in _hist_cache:
        return _hist_cache[key]
    g = scene.resize((320, 240), Image.BILINEAR).convert("L")
    data = g.tobytes()
    bins = [0] * 64
    low = high = 0
    n = float(len(data))
    for v in data:
        bins[v >> 2] += 1
        if v <= 2:
            low += 1
        if v >= 253:
            high += 1
    res = (bins, max(bins), 100.0 * low / n, 100.0 * high / n)
    _hist_cache[key] = res
    return res


def hist_view(c, x, y, w, h, scene, header_h=15.0, fs_title=9.0, fs_clip=10.0):
    bins, mx, low, high = hist_data(scene)
    cy = y + header_h / 2.0
    text(c, x, cy, "ГИСТОГРАММА", fs_title, TXT_3, "med", "lm", tracking=0.07)
    clip_txt = "света: %.1f%%" % high
    ccol = C(ERROR) if high > 1.0 else (170, 180, 194, 255)
    text(c, x + w, cy, clip_txt, fs_clip, ccol, "med", "rm")
    gy0 = y + header_h + 1.0
    gy1 = y + h
    gh = gy1 - gy0
    gw = w
    k = c.k
    # guides
    for f in (0.25, 0.5, 0.75):
        c.d.line([(x + gw * f) * k, gy0 * k, (x + gw * f) * k, gy1 * k], fill=(255, 255, 255, 14), width=1)
    c.d.line([x * k, gy1 * k, (x + gw) * k, gy1 * k], fill=(255, 255, 255, 46), width=max(1, int(round(1.0 * k))))
    pts = [(x, gy1)]
    for i, v in enumerate(bins):
        px = x + gw * i / 63.0
        py = gy1 - gh * math.sqrt(v / float(mx)) if mx > 0 else gy1
        pts.append((px, py))
    pts.append((x + gw, gy1))
    # fill + line
    lw = max(1, int(round(1.4 * k)))
    c.d.polygon([(px * k, py * k) for px, py in pts], fill=C(ACCENT, 0.26))
    line_pts = [(px * k, py * k) for px, py in pts[1:-1]]
    c.d.line(line_pts, fill=C("#FF8A5E"), width=lw, joint="curve")


# ---------------------------------------------------------------------------
# Viewport: 640x480 stand-in scene + allowed in-frame overlays only
# ---------------------------------------------------------------------------
_mask_cache = {}


def _get_mask(scene, kind, thr=190):
    key = (id(scene), kind, thr)
    if key not in _mask_cache:
        _mask_cache[key] = zebra_mask(scene) if kind == "zebra" else peaking_mask(scene, thr)
    return _mask_cache[key]


def _guide_rect(ir, aspect):
    x, y, w, h = ir
    gw, gh = w, w / aspect
    if gh > h:
        gh = h
        gw = gh * aspect
    return (x + (w - gw) / 2.0, y + (h - gh) / 2.0, gw, gh)


def _ov_grid(layer, ir, mode):
    x, y, w, h = ir
    k = layer.k
    under = (0, 0, 0, 105)
    main = (255, 255, 255, 172)

    def ln(x1, y1, x2, y2, col, wd):
        layer.d.line([(x1 * k, y1 * k), (x2 * k, y2 * k)], fill=col, width=max(1, int(round(wd * k))))

    def both(x1, y1, x2, y2):
        ln(x1, y1, x2, y2, under, 2.4)
        ln(x1, y1, x2, y2, main, 1.0)

    if mode == 1:
        for i in (1, 2):
            gx = x + w * i / 3.0
            gy = y + h * i / 3.0
            both(gx, y, gx, y + h)
            both(x, gy, x + w, gy)
    elif mode == 2:
        for f in (0.382, 0.618):
            gx = x + w * f
            gy = y + h * f
            both(gx, y, gx, y + h)
            both(x, gy, x + w, gy)
    if mode in (1, 2, 3):
        cx, cy = x + w / 2.0, y + h / 2.0
        arm = min(w, h) * 0.038
        gap = arm * 0.30
        for (x1, y1, x2, y2) in ((cx - arm, cy, cx - gap, cy), (cx + gap, cy, cx + arm, cy),
                                 (cx, cy - arm, cx, cy - gap), (cx, cy + gap, cx, cy + arm)):
            ln(x1, y1, x2, y2, under, 2.2)
            ln(x1, y1, x2, y2, main, 1.0)
    if mode == 3:
        cx, cy = x + w / 2.0, y + h / 2.0
        rad = min(w, h) * 0.16
        c.d.ellipse([(cx - rad) * k, (cy - rad) * k, (cx + rad) * k, (cy + rad) * k],
                    outline=under, width=max(1, int(round(2.4 * k))))
        c.d.ellipse([(cx - rad) * k, (cy - rad) * k, (cx + rad) * k, (cy + rad) * k],
                    outline=main, width=max(1, int(round(1.0 * k))))
        both(cx - rad * 1.35, cy, cx + rad * 1.35, cy)
        both(cx, cy - rad * 1.35, cx, cy + rad * 1.35)


def _ov_guide(layer, ir, aspect):
    x, y, w, h = ir
    gx0, gy0, gw, gh = _guide_rect(ir, aspect)
    gx1, gy1 = gx0 + gw, gy0 + gh
    k = layer.k
    dim = (0, 0, 0, 128)
    layer.d.rectangle([x * k, y * k, (x + w) * k, gy0 * k], fill=dim)
    layer.d.rectangle([x * k, gy1 * k, (x + w) * k, (y + h) * k], fill=dim)
    layer.d.rectangle([x * k, gy0 * k, gx0 * k, gy1 * k], fill=dim)
    layer.d.rectangle([gx1 * k, gy0 * k, (x + w) * k, gy1 * k], fill=dim)
    for col, wd in (((0, 0, 0, 130), 2.8), (C(WARN), 1.25)):
        layer.d.rectangle([gx0 * k, gy0 * k, gx1 * k, gy1 * k], outline=col, width=max(1, int(round(wd * k))))
    arm = min(22.0, gw * 0.09, gh * 0.14)
    for (px, py, sx, sy) in ((gx0, gy0, 1, 1), (gx1, gy0, -1, 1), (gx1, gy1, -1, -1), (gx0, gy1, 1, -1)):
        pts = [(px + sx * arm, py), (px, py), (px, py + sy * arm)]
        poly(layer, pts, (0, 0, 0, 140), 4.6)
        poly(layer, pts, C(WARN), 2.6)


def _ov_af(layer, cx, cy, state):
    col = {"pending": (255, 255, 255, 255), "ok": C(SUCCESS), "fail": C(ERROR)}[state]
    half, arm = 28.0, 14.0
    for (px, py, sx, sy) in ((cx - half, cy - half, 1, 1), (cx + half, cy - half, -1, 1),
                             (cx + half, cy + half, -1, -1), (cx - half, cy + half, 1, -1)):
        pts = [(px + sx * arm, py), (px, py), (px, py + sy * arm)]
        poly(layer, pts, (0, 0, 0, 150), 4.6)
        poly(layer, pts, col, 2.6)
    ellipse(layer, cx, cy, 2.2, fill=col)


def _ov_countdown(layer, vw, vh, remaining, total):
    rr(layer, 0, 0, vw, vh, 0, fill=(4, 6, 9, 92))
    cx, cy = vw / 2.0, vh / 2.0 - 6
    R = 86.0
    k = layer.k
    layer.d.ellipse([(cx - R) * k, (cy - R) * k, (cx + R) * k, (cy + R) * k], outline=(255, 255, 255, 52),
                    width=max(1, int(round(4.5 * k))))
    frac = max(0.0, min(1.0, remaining / float(total)))
    if frac > 0.002:
        start, end = -90.0, -90.0 + 360.0 * frac
        layer.d.arc([(cx - R) * k, (cy - R) * k, (cx + R) * k, (cy + R) * k], start=start, end=end,
                    fill=C(ACCENT), width=max(1, int(round(4.5 * k))))
        a = math.radians(end)
        ellipse(layer, cx + R * math.cos(a), cy + R * math.sin(a), 2.6, fill=C(ACCENT))
    num = str(remaining)
    fsz = 92
    text(layer, cx, cy + 5, num, fsz, (0, 0, 0, 110), "black", "mm")
    text(layer, cx, cy + 3, num, fsz, (255, 255, 255, 255), "black", "mm")
    cap = "Спуск через %d с" % remaining
    text(layer, cx, cy + R + 30, cap, 15, (0, 0, 0, 120), "med", "mm")
    text(layer, cx, cy + R + 28, cap, 15, (255, 255, 255, 240), "med", "mm")


def draw_viewport(c, vx, vy, vw, vh, scene, fill_mode=False, zoom=1.0, grid=0, guide=None, zebra=False,
                  peaking=False, peaking_thr=190, af=None, countdown=None, overlays=True):
    """Draws scene + allowed in-frame overlays inside the viewport rectangle (dp). Returns image rect."""
    k = c.k
    c.d.rectangle([vx * k, vy * k, (vx + vw) * k, (vy + vh) * k], fill=(0, 0, 0, 255))
    sw, sh = scene.size
    scale = (max(vw / float(sw), vh / float(sh)) if fill_mode else min(vw / float(sw), vh / float(sh))) * zoom
    iw, ih = sw * scale, sh * scale
    ix, iy = vx + (vw - iw) / 2.0, vy + (vh - ih) / 2.0
    cx0, cy0 = max(vx, ix), max(vy, iy)
    cx1, cy1 = min(vx + vw, ix + iw), min(vy + vh, iy + ih)
    if cx1 > cx0 and cy1 > cy0:
        sx0 = max(0.0, (cx0 - ix) / scale)
        sy0 = max(0.0, (cy0 - iy) / scale)
        sx1 = min(float(sw), (cx1 - ix) / scale)
        sy1 = min(float(sh), (cy1 - iy) / scale)
        box = (int(math.floor(sx0)), int(math.floor(sy0)), int(math.ceil(sx1)), int(math.ceil(sy1)))
        px0, py0 = int(round(cx0 * k)), int(round(cy0 * k))
        px1, py1 = int(round(cx1 * k)), int(round(cy1 * k))
        pw, ph = max(1, px1 - px0), max(1, py1 - py0)
        layer = scene.crop(box).resize((pw, ph), Image.LANCZOS)
        layer = layer.filter(ImageFilter.UnsharpMask(radius=1.0, percent=35, threshold=2))
        c.img.paste(layer, (px0, py0))
        for flag, kind in ((zebra, "zebra"), (peaking, "peaking")):
            if flag:
                m = _get_mask(scene, kind, peaking_thr).crop(box).resize((pw, ph), Image.BILINEAR)
                paste_rgba(c, m, px0, py0)
    if overlays and (grid or guide or af or countdown):
        layer = Layer(c, vx, vy, vw, vh)
        ir = (ix - vx, iy - vy, iw, ih)
        if guide:
            _ov_guide(layer, ir, guide)
        if grid:
            _ov_grid(layer, ir, grid)
        if af:
            nx, ny, state = af
            fx = max(vx + 36, min(vx + vw - 36, ix + nx * iw)) - vx
            fy = max(vy + 36, min(vy + vh - 36, iy + ny * ih)) - vy
            _ov_af(layer, fx, fy, state)
        if countdown:
            _ov_countdown(layer, vw, vh, countdown[0], countdown[1])
        layer.commit(c)
    return (ix, iy, iw, ih)


if __name__ == "__main__":
    import render_screens
    render_screens.main(sys.argv[1:])
