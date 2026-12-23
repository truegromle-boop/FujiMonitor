# -*- coding: utf-8 -*-
"""
Fuji Monitor v0.2.2 mockup renderer - "real camera HUD, bare glyphs only".
No tiles, no chips, no cards, no backgrounds behind buttons. Everything in the monitor is a
bare glyph (with a thin dark halo for readability) plus short text with a shadow.

Renders into design/v0.2.2/:
  monitor_photo_landscape.png            photo, default idle HUD
  monitor_photo_assist_landscape.png     photo with grid/guide/zebra/histogram/AF/timer + OSD
  monitor_video_idle_landscape.png       video tab, idle
  monitor_video_recording_landscape.png  camera REC + auto-backup, blocked tap focus + OSD
  monitor_countdown_landscape.png        photo self-timer countdown with bare "x" cancel icon
  monitor_clean_landscape.png            clean screen (frame only + tiny REC/backup timers)
  monitor_log_landscape.png              camera-menu style full-screen journal
  monitor_exit_landscape.png             (bonus) camera-menu style exit confirmation
  monitor_photo_portrait.png             portrait photo
  monitor_video_recording_portrait.png   portrait video REC + backup
  start_screen_portrait.png / start_screen_landscape.png
  overview.png (built by make_overview_v022.py)

Run:  python render_v022.py [name ...]
"""
import math
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
DESIGN_DIR = os.path.dirname(HERE)
sys.path.insert(0, DESIGN_DIR)

from render_mockups import *  # noqa: F401,F403
import render_mockups as B

# Logical screen sizes (dp) and output pixel sizes
W_L, H_L = 1062, 478
W_P, H_P = 480, 1040

# ---------------------------------------------------------------------------
# HUD palette (bare glyphs over the live frame)
# ---------------------------------------------------------------------------
ACC = "#FF6A3D"
ACC_TXT = "#FF8F66"
RED = "#FF453A"
TEAL = "#3FD6E8"
AMBER = "#FFB224"
AMBER_TXT = "#FFD27A"
GREEN = "#4ADE80"
W100 = (255, 255, 255, 255)
W9 = (255, 255, 255, 232)
W8 = (255, 255, 255, 205)
W7 = (255, 255, 255, 175)
WDIM = (255, 255, 255, 128)
WDIS = (255, 255, 255, 105)


def CA(hexcol, a=1.0):
    return B.C(hexcol, a)


def fade(col, a):
    if not isinstance(col, tuple):
        col = B.C(col)
    return (col[0], col[1], col[2], int(round(col[3] * a)))


# ---------------------------------------------------------------------------
# Glyphs with a thin dark halo (the halo is part of the icon, not a plate)
# ---------------------------------------------------------------------------
HALO_OFFS = ((0, 1.35), (0.95, 0.95), (-0.95, 0.95), (0.95, 0), (-0.95, 0),
             (0.7, -0.75), (-0.7, -0.75), (0, -0.7))


def _custom_glyph(c, name, cx, cy, size, col, sw):
    s = size / 24.0
    ox, oy = cx - size / 2.0, cy - size / 2.0

    def P(u, v):
        return (ox + u * s, oy + v * s)

    def L(pts):
        B.poly(c, [P(u, v) for u, v in pts], col, sw * s)

    def wpx():
        return max(1, int(round(sw * s * c.k)))

    if name == "ic_fit":
        # arrows pointing inward
        L([(4, 4), (9.2, 9.2)])
        L([(9.2, 5.8), (9.2, 9.2), (5.8, 9.2)])
        L([(20, 20), (14.8, 14.8)])
        L([(14.8, 18.2), (14.8, 14.8), (18.2, 14.8)])
    elif name == "ic_fill":
        # arrows pointing outward
        L([(9.4, 9.4), (4, 4)])
        L([(4, 8.2), (4, 4), (8.2, 4)])
        L([(14.6, 14.6), (20, 20)])
        L([(20, 15.8), (20, 20), (15.8, 20)])
    elif name == "ic_autobackup":
        # phone outline + circular "auto" arrow inside
        B.rr(c, ox + 6.4 * s, oy + 2.6 * s, 11.2 * s, 18.8 * s, 2.8 * s, outline=col, ow=sw * s)
        c.d.arc([(ox + 9.0 * s) * c.k, (oy + 7.4 * s) * c.k, (ox + 15.0 * s) * c.k, (oy + 13.4 * s) * c.k],
                start=35, end=322, fill=col, width=wpx())
        L([(10.7, 7.6), (14.3, 8.6), (14.2, 4.8)])
        B.ellipse(c, ox + 12 * s, oy + 18.3 * s, 1.25 * s, fill=col)
    elif name == "ic_rec_tel":
        # smaller phone on the left + record dot top-right
        B.rr(c, ox + 4.2 * s, oy + 4.4 * s, 10.0 * s, 16.6 * s, 2.4 * s, outline=col, ow=sw * s)
        B.ellipse(c, ox + 9.2 * s, oy + 17.8 * s, 1.15 * s, fill=col)
        B.ellipse(c, ox + 18.4 * s, oy + 6.8 * s, 2.7 * s, fill=col)
    elif name == "ic_auto_on":
        # phone + circular arrow (used for "auto-backup armed")
        B.rr(c, ox + 6.4 * s, oy + 2.6 * s, 11.2 * s, 18.8 * s, 2.8 * s, outline=col, ow=sw * s)
        c.d.arc([(ox + 9.0 * s) * c.k, (oy + 7.4 * s) * c.k, (ox + 15.0 * s) * c.k, (oy + 13.4 * s) * c.k],
                start=35, end=322, fill=col, width=wpx())
        L([(10.7, 7.6), (14.3, 8.6), (14.2, 4.8)])
        B.ellipse(c, ox + 12 * s, oy + 18.3 * s, 1.25 * s, fill=col)
    else:
        raise KeyError(name)


def _glyph(c, name, cx, cy, size, col, sw=2.0):
    if name in ("ic_fit", "ic_fill", "ic_autobackup", "ic_rec_tel", "ic_auto_on"):
        _custom_glyph(c, name, cx, cy, size, col, sw)
    else:
        B.icon(c, name, cx, cy, size, col, sw=sw)


def g22(c, name, cx, cy, size=26.0, color=W9, sw=2.0, halo=True, ha=150, hoff=1.2):
    col = color if isinstance(color, tuple) else CA(color)
    if halo:
        dark = (0, 0, 0, ha)
        for dx, dy in ((0, hoff), (hoff * 0.72, hoff * 0.72), (-hoff * 0.72, hoff * 0.72),
                       (hoff * 0.72, 0), (-hoff * 0.72, 0), (0, -hoff * 0.6)):
            _glyph(c, name, cx + dx, cy + dy, size, dark, sw)
    _glyph(c, name, cx, cy, size, col, sw)


def stext(c, x, y, s, sp, color, weight="med", anchor="lm", tracking=0.0, halo=True, ha=175, hoff=1.15):
    col = color if isinstance(color, tuple) else CA(color)
    if halo:
        dark = (0, 0, 0, ha)
        for dx, dy in ((0, hoff), (hoff * 0.72, hoff * 0.72), (-hoff * 0.72, hoff * 0.72),
                       (hoff * 0.72, 0), (-hoff * 0.72, 0), (0, -hoff * 0.6)):
            B.text(c, x + dx, y + dy, s, sp, dark, weight, anchor, tracking)
    B.text(c, x, y, s, sp, col, weight, anchor, tracking)


def badge_dot(c, x, y, col=ACC, r=3.2):
    B.ellipse(c, x + 0.5, y + 0.9, r + 1.3, fill=(0, 0, 0, 130))
    B.ellipse(c, x, y, r, fill=CA(col))


def badge_lock(c, x, y, col=AMBER, size=12.0):
    g22(c, "ic_lock", x, y, size + 2.6, (0, 0, 0, 165), sw=2.4, halo=False)
    g22(c, "ic_lock", x, y, size, col, sw=2.4, halo=False)


def icon_value(c, name, cx, cy, color, value, dot=False, lock=False, size=26.0, vsp=9.6):
    g22(c, name, cx, cy - 6.5, size, color)
    col = color if isinstance(color, tuple) else CA(color)
    stext(c, cx, cy + 16.6, value, vsp, col, "med", "mm", tracking=0.0, ha=150, hoff=0.9)
    if dot:
        badge_dot(c, cx + 11.5, cy - 11.5)
    if lock:
        badge_lock(c, cx + 12.5, cy + 13.0)


def icon_plain(c, name, cx, cy, color, dot=False, lock=False, size=26.0):
    g22(c, name, cx, cy, size, color)
    if dot:
        badge_dot(c, cx + 11.5, cy - 11.5)
    if lock:
        badge_lock(c, cx + 12.5, cy + 13.0)


# ---------------------------------------------------------------------------
# Primary ring buttons: photo shutter ring, video REC ring + red circle / square
# ---------------------------------------------------------------------------
def _ring(c, cx, cy, R, stroke, color, halo=True, ha=155):
    if halo:
        for dx, dy in HALO_OFFS[:6]:
            B.ellipse(c, cx + dx * 0.9, cy + dy * 0.9, R, outline=(0, 0, 0, ha), ow=stroke + 2.6)
    B.ellipse(c, cx, cy, R, outline=color, ow=stroke)


def _filled_circle(c, cx, cy, r, color, halo=True, ha=150):
    if halo:
        for dx, dy in ((0, 1.6), (1.1, 1.1), (-1.1, 1.1), (1.1, 0), (-1.1, 0), (0, -1.0)):
            B.ellipse(c, cx + dx, cy + dy, r + 1.2, fill=(0, 0, 0, ha))
    B.ellipse(c, cx, cy, r, fill=color if isinstance(color, tuple) else CA(color))


def primary_photo(c, cx, cy, alpha=1.0):
    _ring(c, cx, cy, 29.0, 3.0, fade(W100, alpha))
    _filled_circle(c, cx, cy, 11.5, fade(W100, alpha))


def primary_video(c, cx, cy, state="idle", alpha=1.0):
    ring_a = alpha * (0.66 if state == "inflight" else (0.40 if state == "disabled" else 1.0))
    _ring(c, cx, cy, 29.0, 2.8, fade(W100, ring_a))
    if state == "idle":
        _filled_circle(c, cx, cy, 17.0, fade(RED, alpha))
    elif state == "rec":
        B.radial_glow(c, cx, cy, 40, RED, alpha=0.26)
        for dx, dy in ((0, 1.8), (1.2, 1.2), (-1.2, 1.2), (1.2, 0), (-1.2, 0), (0, -1.1)):
            B.rr(c, cx - 13 + dx, cy - 13 + dy, 26, 26, 3.2, fill=(0, 0, 0, 160))
        B.rr(c, cx - 13, cy - 13, 26, 26, 3.2, fill=fade(RED, alpha))
    elif state == "warn":
        B.radial_glow(c, cx, cy, 40, AMBER, alpha=0.26)
        for dx, dy in ((0, 1.8), (1.2, 1.2), (-1.2, 1.2), (1.2, 0), (-1.2, 0), (0, -1.1)):
            B.rr(c, cx - 13 + dx, cy - 13 + dy, 26, 26, 3.2, fill=(0, 0, 0, 160))
        B.rr(c, cx - 13, cy - 13, 26, 26, 3.2, fill=fade(AMBER, alpha))
    elif state == "inflight":
        # spinner arc inside the ring
        col = fade(W100, 0.9 * alpha)
        for dx, dy in ((0, 1.2), (0.8, 0.8), (-0.8, 0.8), (0.8, 0), (-0.8, 0)):
            c.d.arc([(cx - 15 + dx) * c.k, (cy - 15 + dy) * c.k, (cx + 15 + dx) * c.k, (cy + 15 + dy) * c.k],
                    start=35, end=300, fill=(0, 0, 0, 140), width=max(1, int(round(3.6 * c.k))))
        c.d.arc([(cx - 15) * c.k, (cy - 15) * c.k, (cx + 15) * c.k, (cy + 15) * c.k],
                start=35, end=300, fill=col, width=max(1, int(round(3.4 * c.k))))
    elif state == "disabled":
        _filled_circle(c, cx, cy, 17.0, fade((255, 255, 255, 150), alpha))


# ---------------------------------------------------------------------------
# HUD primitives
# ---------------------------------------------------------------------------
def draw_status(c, xl, xr, cy, st, fs=12.5):
    # left: live dot + fps + resolution
    col = W100
    x = xl
    waiting = st.get("waiting", False)
    dotc = AMBER if waiting else GREEN
    for dx, dy in ((0, 1.2), (0.8, 0.8), (-0.8, 0.8)):
        B.ellipse(c, x + 3.5 + dx, cy + dy, 4.6, fill=(0, 0, 0, 140))
    B.ellipse(c, x + 3.5, cy, 3.6, fill=CA(dotc))
    x += 14
    if waiting:
        s = "ожидание кадров…"
        stext(c, x, cy, s, fs, W100, "med", "lm")
        return
    fps = st.get("fps", "59.4")
    stext(c, x, cy, fps, fs, W100, "med", "lm")
    x += B.tw(c, fps, fs, "med")
    stext(c, x, cy, " к/с", fs - 0.5, W8, "reg", "lm")
    x += B.tw(c, " к/с", fs - 0.5, "reg") + 7
    for dx, dy in ((0, 1.0), (0.7, 0.7), (-0.7, 0.7)):
        B.ellipse(c, x + 1.5 + dx, cy + dy, 2.2, fill=(0, 0, 0, 130))
    B.ellipse(c, x + 1.5, cy, 1.5, fill=(255, 255, 255, 150))
    x += 3 + 7
    res = st.get("res", "640x480").replace("x", "×")
    stext(c, x, cy, res, fs, W100, "med", "lm")
    # right: free space (when phone recording) + battery
    batt = st.get("batt", 82)
    sb = "%d%%" % batt
    xb = B.tw(c, sb, fs, "med")
    batterytxt_w = 22 + 5 + xb
    rx = xr - batterytxt_w
    # battery glyph with halo
    for dx, dy in ((0, 1.1), (0.8, 0.8), (-0.8, 0.8), (0.8, 0), (-0.8, 0)):
        _batt_icon(c, rx + dx, cy + dy, batt, (0, 0, 0, 150))
    _batt_icon(c, rx, cy, batt, W100)
    stext(c, rx + 27, cy, sb, fs, W100, "med", "lm")
    free = st.get("free")
    if free:
        sfree = "своб. "
        sfv = str(free)
        wf = B.tw(c, sfree, fs - 0.5, "reg") + B.tw(c, sfv, fs, "med")
        fx = rx - 16 - wf
        stext(c, fx, cy, sfree, fs - 0.5, W8, "reg", "lm")
        stext(c, fx + B.tw(c, sfree, fs - 0.5, "reg"), cy, sfv, fs, W100, "med", "lm")
        sx = fx - 8
        for dx, dy in ((0, 1.0), (0.7, 0.7), (-0.7, 0.7)):
            B.ellipse(c, sx + dx, cy + dy, 2.2, fill=(0, 0, 0, 130))
        B.ellipse(c, sx, cy, 1.5, fill=(255, 255, 255, 150))


def _batt_icon(c, x, cy, pct, col):
    B.rr(c, x, cy - 5.0, 19.0, 10.0, 2.6, outline=col, ow=1.5)
    B.rr(c, x + 20.3, cy - 2.0, 2.2, 4.0, 1.0, fill=col)
    lvl = max(1.6, 14.4 * pct / 100.0)
    B.rr(c, x + 2.3, cy - 2.6, lvl, 5.2, 1.0, fill=col)


def draw_timers(c, cx, cy, st, fs=15.0):
    items = []
    if st.get("rec_time") is not None:
        warn = st.get("rec_warn", False)
        col = AMBER if warn else RED
        label = "! КАМЕРА" if warn else "КАМЕРА"
        items.append(("cam", label, str(st.get("rec_time")), col, warn))
    if st.get("phone_time") is not None:
        items.append(("phone", st.get("phone_label", "БЭКАП"), str(st.get("phone_time")), TEAL, False))
    elif st.get("phone_fin"):
        items.append(("fin", "СОХРАНЕНИЕ…", "", TEAL, False))
    if not items:
        return
    gap = 20.0
    tr = 0.055

    def item_w(it):
        kind, label, t, col, warn = it
        if kind == "fin":
            return 15 + 7 + B.tw(c, label, fs, "med", tr)
        return 15 + 7 + B.tw(c, label + " " + t, fs, "med", tr)

    total = sum(item_w(it) for it in items) + gap * (len(items) - 1)
    x = cx - total / 2.0
    for it in items:
        kind, label, t, col, warn = it
        if kind == "fin":
            g22(c, "ic_auto_on", x + 7, cy, 16, CA(TEAL), sw=2.2)
            stext(c, x + 15 + 7, cy, label, fs, CA(TEAL), "med", "lm", tracking=tr)
            x += item_w(it) + gap
            continue
        # dot / alert
        if warn:
            g22(c, "ic_alert", x + 7.5, cy, 15, CA(AMBER), sw=2.3)
        else:
            for dx, dy in ((0, 1.1), (0.8, 0.8), (-0.8, 0.8)):
                B.ellipse(c, x + 7 + dx, cy + dy, 5.8, fill=(0, 0, 0, 140))
            B.ellipse(c, x + 7, cy, 4.6, fill=CA(col))
        s = label + " " + t
        stext(c, x + 15 + 7, cy, s, fs, CA(col), "med", "lm", tracking=tr)
        x += item_w(it) + gap


def draw_osd(c, cx, cy, s, color=W100, sp=15.0):
    col = color if isinstance(color, tuple) else CA(color)
    stext(c, cx, cy, s, sp, col, "med", "mm", tracking=0.10, ha=185, hoff=1.3)


def draw_tabs(c, centers, st):
    tab = st.get("tab", "photo")
    locked = st.get("locked", False)
    for key, name, (cx, cy) in centers:
        active = (tab == key)
        if active:
            col = fade(CA(ACC), 0.62) if locked else CA(ACC)
            g22(c, name, cx, cy, 27, col)
            if locked:
                badge_lock(c, cx + 12.5, cy + 13, col=AMBER, size=11.5)
        else:
            col = (255, 255, 255, 100) if locked else W8
            g22(c, name, cx, cy, 26, col)


def assistant_colors(st):
    """Returns dict name -> (color, dot, lock, icon_name, value). Frozen state fades everything."""
    frozen = st.get("frozen", False)
    f = 0.36 if frozen else 1.0
    out = {}

    def on(flag):
        return (fade(CA(ACC), f), True) if flag else (fade(W9, f), False)

    col, dot = on(st.get("grid", 0) != 0)
    out["grid"] = (col, dot and not frozen, False, "ic_grid", None)
    col, dot = on(st.get("guide_aspect") is not None)
    out["frame"] = (col, dot and not frozen, False, "ic_frame", None)
    # v0.2.2: default 1x mode is FILL (crop, edge-to-edge) -> white ic_fill, no dot;
    # the toggled FIT mode is highlighted (accent + dot, ic_fit).
    if st.get("fill", True):
        out["fitfill"] = (fade(W9, f), False, False, "ic_fill", None)
    else:
        out["fitfill"] = (fade(CA(ACC), f), not frozen, False, "ic_fit", None)
    col, dot = on(st.get("peaking", False))
    out["peaking"] = (col, dot and not frozen, False, "ic_peaking", None)
    col, dot = on(st.get("zebra", False))
    out["zebra"] = (col, dot and not frozen, False, "ic_zebra", None)
    col, dot = on(st.get("histogram", False))
    out["histogram"] = (col, dot and not frozen, False, "ic_histogram", None)
    af = st.get("af", True)
    if af == "blocked":
        out["af"] = (fade((255, 255, 255, 135), f), False, not frozen, "ic_af", None)
    elif af is True or af == "on":
        out["af"] = (fade(CA(ACC), f), not frozen, False, "ic_af", None)
    else:
        out["af"] = (fade(W9, f), False, False, "ic_af", None)
    z = st.get("zoom", 1.0)
    if z > 1.05:
        out["reset"] = (fade(CA(ACC), f), not frozen, False, "ic_reset", "%.1fx" % z)
    else:
        out["reset"] = (fade(WDIS, 0.85 if not frozen else 0.7), False, False, "ic_reset", None)
    t = st.get("timer", 0)
    if t and t > 0:
        out["timer"] = (fade(CA(ACC), f), not frozen, False, "ic_timer", "%dс" % t)
    else:
        out["timer"] = (fade(W9, f), False, False, "ic_timer", None)
    ab = st.get("auto_backup", "off")
    if ab == "on":
        out["auto"] = (fade(CA(ACC), f), not frozen, False, "ic_autobackup", None)
    elif ab == "active":
        out["auto"] = (fade(CA(TEAL), f), not frozen, False, "ic_autobackup", None)
    elif ab == "blocked":
        out["auto"] = (fade((255, 255, 255, 140), f), False, not frozen, "ic_autobackup", None)
    else:
        out["auto"] = (fade(W9, f), False, False, "ic_autobackup", None)
    out["save"] = (fade(W9, f), False, False, "ic_save", None)
    rt = st.get("rec_tel", "idle")
    if rt == "rec":
        out["rec_tel"] = (fade(CA(TEAL), f), not frozen, False, "ic_rec_tel", None)
    else:
        out["rec_tel"] = (fade(W9, f), False, False, "ic_rec_tel", None)
    return out


def draw_item(c, cx, cy, item):
    col, dot, lock, name, value = item
    if value is not None:
        icon_value(c, name, cx, cy, col, value, dot=dot, lock=lock)
    else:
        icon_plain(c, name, cx, cy, col, dot=dot, lock=lock)


# ---------------------------------------------------------------------------
# Histogram without any plate: graph + "света X.X%" label, dark under-strokes
# ---------------------------------------------------------------------------
def hist_block(c, x, y, w, h, scene, fs=10.5, op=1.0):
    bins, mx, low, high = B.hist_data(scene)
    head = 14.0
    cy = y + head / 2.0 - 1
    clip_txt = "света: %.1f%%" % high
    ccol = fade(CA("#FF6B6B") if high > 1.0 else W8, op)
    stext(c, x + w, cy, clip_txt, fs, ccol, "med", "rm", ha=int(165 * op), hoff=1.0)
    gy0 = y + head + 1.0
    gy1 = y + h
    gh = gy1 - gy0
    gw = w
    k = c.k
    # vertical guides: dark under + light hairline
    for f in (0.25, 0.5, 0.75):
        gx = (x + gw * f) * k
        c.d.line([(gx, gy0 * k), (gx, gy1 * k)], fill=(0, 0, 0, int(70 * op)), width=max(1, int(round(2.0 * k))))
        c.d.line([(gx, gy0 * k), (gx, gy1 * k)], fill=(255, 255, 255, int(46 * op)), width=max(1, int(round(0.9 * k))))
    # baseline
    c.d.line([x * k, gy1 * k, (x + gw) * k, gy1 * k], fill=(0, 0, 0, int(110 * op)), width=max(1, int(round(2.8 * k))))
    c.d.line([x * k, gy1 * k, (x + gw) * k, gy1 * k], fill=(255, 255, 255, int(135 * op)), width=max(1, int(round(1.0 * k))))
    pts = [(x, gy1)]
    for i, v in enumerate(bins):
        px = x + gw * i / 63.0
        py = gy1 - gh * math.sqrt(v / float(mx)) if mx > 0 else gy1
        pts.append((px, py))
    pts.append((x + gw, gy1))
    c.d.polygon([(px * k, py * k) for px, py in pts], fill=CA(ACC, 0.26 * op))
    line_pts = [(px, py) for px, py in pts[1:-1]]
    B.poly(c, line_pts, (0, 0, 0, int(120 * op)), 3.0)
    B.poly(c, line_pts, fade(CA(ACC), op), 1.5)


# ---------------------------------------------------------------------------
# Landscape HUD (1062 x 478 dp)
# ---------------------------------------------------------------------------
LAND_L = {"tabs": [("photo", "ic_photo", (60, 56)), ("video", "ic_video", (108, 56))],
          "left": ("grid", "frame", "fitfill", "peaking", "zebra", "histogram", "af"),
          "left_xy": (60, 114, 52)}
LAND_R = {"head": [("log", "ic_log", 922), ("hide", "ic_eye_off", 974), ("exit", "ic_exit", 1026)],
          "col_photo": [("timer", 338), ("reset", 286), ("save", 234), ("auto", 182)],
          "col_video": [("rec_tel", 338), ("save", 286), ("auto", 234), ("reset", 182)],
          "primary": (1002, 410)}
PORT = {"tabs": [("photo", "ic_photo", (48, 82)), ("video", "ic_video", (100, 82))],
        "head": [("log", "ic_log", 332), ("hide", "ic_eye_off", 382), ("exit", "ic_exit", 432)],
        "left": ("grid", "frame", "fitfill", "peaking", "zebra", "histogram", "af", "reset"),
        "left_xy": (48, 174, 52),
        "right": [("auto", 138), ("save", 190)],
        "primary": (432, 976), "near": (360, 976)}


def _draw_head(c, st, items, cy):
    frozen = st.get("frozen", False)
    for key, name, cx in items:
        col = W9
        if key == "hide" and frozen:
            col = (255, 255, 255, 95)
        g22(c, name, cx, cy, 25, col)


def compose_landscape(st, scene):
    c = B.Canvas(W_L, H_L, 1920, 864, ss=2, bg="#000000")
    B.draw_viewport(c, 0, 0, W_L, H_L, scene, fill_mode=st.get("fill", False), zoom=st.get("zoom", 1.0),
                    grid=st.get("grid", 0), guide=st.get("guide_aspect"), zebra=st.get("zebra", False),
                    peaking=st.get("peaking", False), peaking_thr=st.get("peaking_thr", 190),
                    af=st.get("af_overlay"), countdown=st.get("countdown"))
    frozen = st.get("frozen", False)
    # status + timers + histogram
    draw_status(c, 36, 1050, 18, st, fs=12.5)
    draw_timers(c, W_L / 2.0, 18, st, fs=15.0)
    if st.get("histogram"):
        # full-bleed frame: bottom-left corner, shifted right of the left icon column (x=84 + 12)
        hist_block(c, 96, H_L - 16 - 56, 176, 56, scene, op=0.42 if frozen else 1.0)
    # tabs + header
    draw_tabs(c, LAND_L["tabs"], st)
    _draw_head(c, st, LAND_R["head"], 56)
    # left column (assistants)
    items = assistant_colors(st)
    x, y0, pitch = LAND_L["left_xy"]
    for i, key in enumerate(LAND_L["left"]):
        draw_item(c, x, y0 + pitch * i, items[key])
    # right column
    col = LAND_R["col_photo"] if st.get("tab", "photo") == "photo" else LAND_R["col_video"]
    for key, cy in col:
        draw_item(c, LAND_R["primary"][0], cy, items[key])
    # primary
    px, py = LAND_R["primary"]
    if st.get("tab", "photo") == "photo":
        primary_photo(c, px, py, alpha=0.35 if frozen else 1.0)
    else:
        primary_video(c, px, py, state=st.get("primary", "idle"), alpha=0.35 if frozen else 1.0)
    # countdown cancel "x" (bare glyph + short caption, centred as one group)
    if st.get("cancel_xy"):
        cx, cy = st["cancel_xy"]
        lbl = "ОТМЕНА"
        wgrp = 28 + 8 + B.tw(c, lbl, 12.5, "med", 0.08)
        sx = cx - wgrp / 2.0
        g22(c, "ic_close", sx + 14, cy, 28, W100)
        stext(c, sx + 36, cy + 1, lbl, 12.5, W9, "med", "lm", tracking=0.08)
    # OSD
    if st.get("osd"):
        txt, colr = st["osd"]
        draw_osd(c, W_L / 2.0, 384, txt, colr)
    return c


# ---------------------------------------------------------------------------
# Portrait HUD (480 x 1040 dp)
# ---------------------------------------------------------------------------
def compose_portrait(st, scene):
    c = B.Canvas(W_P, H_P, 720, 1560, ss=2, bg="#000000")
    scene_vis = scene
    dx = int(st.get("shift_x", 0))
    if dx:
        # mockup-only framing helper: shift the stand-in scene horizontally so the centred
        # portrait crop shows the sun/boat nicely (the black strip on the right stays outside the crop)
        scene_vis = B.Image.new("RGB", scene.size, (0, 0, 0))
        scene_vis.paste(scene.crop((dx, 0, scene.width, scene.height)), (0, 0))
    B.draw_viewport(c, 0, 0, W_P, H_P, scene_vis, fill_mode=st.get("fill", False), zoom=st.get("zoom", 1.0),
                    grid=st.get("grid", 0), guide=st.get("guide_aspect"), zebra=st.get("zebra", False),
                    peaking=st.get("peaking", False), peaking_thr=st.get("peaking_thr", 190),
                    af=st.get("af_overlay"), countdown=st.get("countdown"))
    frozen = st.get("frozen", False)
    draw_status(c, 20, 460, 44, st, fs=12.5)
    draw_tabs(c, PORT["tabs"], st)
    _draw_head(c, st, PORT["head"], 82)
    draw_timers(c, W_P / 2.0, 132, st, fs=14.5)
    if st.get("histogram"):
        # full-bleed frame: bottom-left corner (clear of the left icon column that ends at y=562)
        hist_block(c, 22, H_P - 16 - 56, 176, 56, scene, op=0.42 if frozen else 1.0)
    items = assistant_colors(st)
    x, y0, pitch = PORT["left_xy"]
    for i, key in enumerate(PORT["left"]):
        draw_item(c, x, y0 + pitch * i, items[key])
    for key, cy in PORT["right"]:
        draw_item(c, PORT["primary"][0], cy, items[key])
    # primary + near secondary
    px, py = PORT["primary"]
    nx, ny = PORT["near"]
    if st.get("tab", "photo") == "photo":
        draw_item(c, nx, ny, items["timer"])
        primary_photo(c, px, py, alpha=0.35 if frozen else 1.0)
    else:
        draw_item(c, nx, ny, items["rec_tel"])
        primary_video(c, px, py, state=st.get("primary", "idle"), alpha=0.35 if frozen else 1.0)
    if st.get("cancel_xy"):
        cx, cy = st["cancel_xy"]
        lbl = "ОТМЕНА"
        wgrp = 28 + 8 + B.tw(c, lbl, 12.5, "med", 0.08)
        sx = cx - wgrp / 2.0
        g22(c, "ic_close", sx + 14, cy, 28, W100)
        stext(c, sx + 36, cy + 1, lbl, 12.5, W9, "med", "lm", tracking=0.08)
    if st.get("osd"):
        txt, colr = st["osd"]
        draw_osd(c, W_P / 2.0, 800, txt, colr, sp=14.5)
    return c


def compose_clean_landscape(scene, cam_time="00:42", phone_time="00:42", phone_label="БЭКАП", fill=True):
    c = B.Canvas(W_L, H_L, 1920, 864, ss=2, bg="#000000")
    B.draw_viewport(c, 0, 0, W_L, H_L, scene, fill_mode=fill, overlays=False)
    # tiny timers, top-left corner (no plates)
    x, cy = 26.0, 22.0
    if cam_time is not None:
        for dx, dy in ((0, 1.1), (0.8, 0.8), (-0.8, 0.8)):
            B.ellipse(c, x + 5 + dx, cy + dy, 5.6, fill=(0, 0, 0, 140))
        B.ellipse(c, x + 5, cy, 4.5, fill=CA(RED))
        stext(c, x + 16, cy, cam_time, 14.5, CA(RED), "med", "lm", tracking=0.05)
        x += 16 + B.tw(c, cam_time, 14.5, "med", 0.05) + 18
    if phone_time is not None:
        for dx, dy in ((0, 1.1), (0.8, 0.8), (-0.8, 0.8)):
            B.ellipse(c, x + 5 + dx, cy + dy, 5.6, fill=(0, 0, 0, 140))
        B.ellipse(c, x + 5, cy, 4.5, fill=CA(TEAL))
        s = phone_label + " " + phone_time
        stext(c, x + 16, cy, s, 13.5, CA(TEAL), "med", "lm", tracking=0.05)
    return c


# ---------------------------------------------------------------------------
# State presets
# ---------------------------------------------------------------------------
SUNSET = None
CITY = None


def st_photo_land():
    return dict(tab="photo", fps="59.4", res="640x480", batt=82, grid=0, guide_aspect=None, fill=True,
                peaking=False, zebra=False, histogram=False, af=True, auto_backup="off", timer=0, zoom=1.0)


def st_photo_assist_land():
    # fill (crop) landscape: a 3:2 guide would lie outside the visible 2.22:1 crop, so only
    # grid, zebra, histogram and the AF frame are shown here (guides are demonstrated in the FIT mockup).
    return dict(tab="photo", fps="59.4", res="640x480", batt=82, grid=1, guide_aspect=None, fill=True,
                peaking=False, zebra=True, histogram=True, af=True, auto_backup="off", timer=5, zoom=1.0,
                af_overlay=(0.47, 0.62, "ok"), osd=("СЕТКА 3×3", W100))


def st_photo_fit_land():
    """Toggled FIT mode (black bars allowed): shows ic_fit active + 3:2 guide + OSD."""
    return dict(tab="photo", fps="59.4", res="640x480", batt=82, grid=1, guide_aspect=1.5, fill=False,
                peaking=False, zebra=False, histogram=False, af=True, auto_backup="off", timer=0, zoom=1.0,
                af_overlay=(0.508, 0.715, "ok"), osd=("МАСШТАБ ВПИСАТЬ", W100))


def st_video_idle_land():
    return dict(tab="video", fps="59.4", res="640x480", batt=82, grid=0, guide_aspect=None, fill=True,
                peaking=False, zebra=False, histogram=False, af=True, auto_backup="off", timer=0, zoom=1.0,
                rec_tel="idle", primary="idle")


def st_video_rec_land():
    return dict(tab="video", locked=True, fps="24.0", res="640x480", batt=82, free="54.3 ГБ",
                grid=0, guide_aspect=None, fill=True, peaking=True, peaking_thr=255, zebra=False,
                histogram=True, af="blocked", auto_backup="active", timer=0, zoom=1.0, rec_tel="idle",
                primary="rec", rec_time="00:42", phone_time="00:42", phone_label="БЭКАП",
                osd=("ТАЧ-ФОКУС НЕДОСТУПЕН В ЗАПИСИ", CA(AMBER_TXT)))


def st_countdown_land():
    return dict(tab="photo", locked=True, frozen=True, fps="59.4", res="640x480", batt=82,
                grid=1, guide_aspect=None, fill=True, peaking=False, zebra=True, histogram=True, af=True,
                auto_backup="off", timer=5, zoom=1.0, countdown=(3, 5), cancel_xy=(W_L / 2.0, 382))


def st_photo_port():
    # portrait fill (crop): frame is edge-to-edge; shift_x=36 is a mockup-only framing helper for the
    # stand-in sunset scene so the sun stays inside the narrow centred crop.
    return dict(tab="photo", fps="59.4", res="640x480", batt=82, grid=1, guide_aspect=None, fill=True,
                peaking=False, zebra=False, histogram=True, af=True, auto_backup="off", timer=5, zoom=1.0,
                af_overlay=(0.47, 0.62, "ok"), shift_x=36)


def st_video_rec_port():
    return dict(tab="video", locked=True, fps="24.0", res="640x480", batt=82, free="54.3 ГБ",
                grid=0, guide_aspect=None, fill=True, peaking=True, peaking_thr=255, zebra=False,
                histogram=True, af="blocked", auto_backup="active", timer=0, zoom=1.0, rec_tel="idle",
                primary="rec", rec_time="00:42", phone_time="00:42", phone_label="БЭКАП",
                osd=("ТАЧ-ФОКУС НЕДОСТУПЕН В ЗАПИСИ", CA(AMBER_TXT)))


# ---------------------------------------------------------------------------
# Log menu (full-screen camera-menu style), exit dialog
# ---------------------------------------------------------------------------
LOG22 = [
    "Fuji Monitor v0.2.2",
    "Device: Xiaomi 13 Pro",
    "Android: 13 (SDK 33)",
    "Client name: FujiMonitor",
    "",
    "TCP connect 192.168.0.1:55740 ...",
    "TCP connected. Fuji handshake/setup",
    "camera identifies as: X-A5",
    "remote_ver=0x20003, camera_state=0x0",
    "startLiveview rc=0",
    "app: monitor started; session=1",
    "app: liveview reader started",
    "app: lv stats: received=59.6 fps, drawn=59.2 fps,",
    "     jpeg=21.4 KB, decode=5.1 ms, pendingDrops=0, 640x480",
    "app: tab=video",
    "app: guide video = 16:9",
    "app: peaking=true",
    "app: histogram=true",
    "app: movie start requested",
    "=== movie START (opcode 0x9020) transId=0x22 ===",
    "movie START rc=0 detail=0x2001 (saved transId=0x22, nextTrans=0x23, filled=0)",
    "app: movie started ok",
    "app: phone rec start requested (autoBackup=true, auto=true)",
    "app: phone rec starting (free 54321 MB, autoBackup=true, auto=true)",
    "app: phone rec started 640x480",
    "app: rec: encoder started: 640x480",
]


def compose_log_landscape():
    bg = "#0B0D10"
    c = B.Canvas(W_L, H_L, 1920, 864, ss=2, bg=bg)
    hline = (255, 255, 255, 34)
    # header row 0..56
    g22(c, "ic_back", 33, 28, 18, W9, halo=False)
    B.text(c, 50, 28, "НАЗАД", 12.5, W9, "med", "lm", tracking=0.08)
    B.text(c, W_L / 2.0, 28, "ЖУРНАЛ", 15.0, W100, "med", "mm", tracking=0.16)
    B.text(c, 1038, 28, "v0.2.2", 11.5, W7, "reg", "rm")
    B.line(c, 0, 56, W_L, 56, hline, 1.0)
    # meta row 56..90
    B.text(c, 24, 73, "Fuji Monitor v0.2.2  ·  журнал сеанса  ·  новые строки внизу", 12.0, W8, "reg", "lm")
    B.line(c, 0, 90, W_L, 90, hline, 1.0)
    # log area 90..414 (darker field, no rounded card)
    B.rr(c, 0, 90, W_L, 324, 0, fill="#07090C")
    ty = 103.0
    for i, ln in enumerate(LOG22[-21:]):
        col = (188, 199, 213, 235)
        if i == 0:
            col = (214, 222, 232, 240)
        if "lv stats" in ln or ln.strip().startswith("jpeg=") or "movie" in ln or "rec" in ln:
            col = (140, 205, 215, 235)
        if ln.startswith("==="):
            col = (214, 222, 232, 240)
        B.text(c, 24, ty, ln, 11.0, col, "mono", "la")
        ty += 14.5
    B.line(c, 0, 414, W_L, 414, hline, 1.0)
    # footer 414..478
    B.text(c, 24, 437, "Журнал остаётся на телефоне и отправляется только по кнопке «Поделиться».", 12.0, W8, "reg", "lm")
    B.text(c, 24, 457, "Моноширинный текст можно выделять и копировать.", 11.5, W7, "reg", "lm")
    actions = [("ic_trash", "Очистить", (255, 154, 147, 255)), ("ic_share", "Поделиться", CA(ACC_TXT)),
               ("ic_close", "Закрыть", W9)]
    total = 0.0
    ws = []
    for ic, label, col in actions:
        w = 18 + 7 + B.tw(c, label, 13.5, "med")
        ws.append(w)
        total += w
    total += 28 * (len(actions) - 1)
    x = 1038 - total
    for (ic, label, col), w in zip(actions, ws):
        g22(c, ic, x + 9, 445, 18, col, halo=False)
        B.text(c, x + 25, 445, label, 13.5, col, "med", "lm")
        x += w + 28
    return c


def compose_exit_landscape(scene):
    base = compose_landscape(st_video_rec_land(), scene)
    c = base
    B.rr(c, 0, 0, W_L, H_L, 0, fill=(3, 4, 6, 165))
    pw, ph = 452.0, 264.0
    px, py = (W_L - pw) / 2.0, (H_L - ph) / 2.0
    B.shadow(c, px, py, pw, ph, 2, blur=18, dy=8, color=(0, 0, 0, 170))
    B.rr(c, px, py, pw, ph, 2, fill="#0C0F13", outline=(255, 255, 255, 40), ow=1.0)
    hl = (255, 255, 255, 32)
    # title row
    g22(c, "ic_alert", px + 28, py + 28, 18, CA(AMBER), halo=False)
    B.text(c, px + 46, py + 28, "ЗАВЕРШИТЬ СЕАНС?", 15.0, W100, "med", "lm", tracking=0.10)
    B.line(c, px, py + 56, px + pw, py + 56, hl, 1.0)
    # body
    lines = ["Идёт запись видео на камере. Приложение попытается", "остановить запись и завершит сеанс.",
             "Бэкап на телефоне сохранится в Movies/FujiMonitor."]
    for i, ln in enumerate(lines):
        B.text(c, px + 24, py + 76 + i * 19.5, ln, 13.0, W8 if i < 2 else W7, "reg", "la")
    # action rows
    y1 = py + ph - 112
    B.line(c, px, y1, px + pw, y1, hl, 1.0)
    g22(c, "ic_back", px + 28, y1 + 28, 18, W9, halo=False)
    B.text(c, px + 46, y1 + 28, "Остаться", 14.5, W100, "med", "lm")
    B.text(c, px + pw - 24, y1 + 28, "по умолчанию", 11.0, W7, "reg", "rm")
    y2 = y1 + 56
    B.line(c, px, y2, px + pw, y2, hl, 1.0)
    g22(c, "ic_exit", px + 28, y2 + 28, 18, (255, 110, 104, 255), halo=False)
    B.text(c, px + 46, y2 + 28, "Завершить", 14.5, (255, 110, 104, 255), "med", "lm")
    return c


if __name__ == "__main__":
    print("module: run build_v022.py")
