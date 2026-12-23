# -*- coding: utf-8 -*-
"""
Fuji Monitor v0.2.1 - screen compositions (pro monitor, no overlays over the frame).
Imported and run through render_mockups.py:  python render_mockups.py [name ...]
"""
import os
import sys

from render_mockups import *  # noqa: F401,F403
import render_mockups as R

LAND_W, LAND_H = 1062, 478
PORT_W, PORT_H = 480, 1040
RAIL_W = 228
VIEW_X = RAIL_W
VIEW_W = LAND_W - 2 * RAIL_W  # 606 dp

GRID_VALUES = ["Выкл", "3×3", "Зол. сеч.", "Центр"]
GRID_VALUES_FULL = ["Выкл", "3×3", "Золотое сечение", "Центр"]
PHOTO_GUIDES = ["Выкл", "3:2", "16:9", "1:1", "4:5"]
VIDEO_GUIDES = ["Выкл", "16:9", "2.39:1", "1:1", "9:16"]


def overline(c, x, cy, s, col=None, fs=9.5, anchor="lm"):
    text(c, x, cy, s, fs, col or TXT_3, "med", anchor, tracking=0.09)


def punch_hole_landscape(c):
    ellipse(c, 11, 239, 11, fill=(0, 0, 0, 255), outline=(28, 35, 45, 255), ow=1.6)


def punch_hole_portrait(c):
    ellipse(c, 240, 15, 11, fill=(0, 0, 0, 255), outline=(44, 52, 64, 255), ow=1.6)


# ===========================================================================
# Landscape monitor (1062 x 478 dp): left rail 228 | viewport 606 | right rail 228
# ===========================================================================
def compose_monitor_landscape(st, scene):
    c = Canvas(LAND_W, LAND_H, 1920, 864, ss=2, bg=RAIL_BG)
    xL, wL = 42.0, 174.0
    xR, wR = 846.0, 204.0
    # --- viewport
    draw_viewport(c, VIEW_X, 0, VIEW_W, LAND_H, scene,
                  fill_mode=st.get("fill", False), zoom=st.get("zoom", 1.0),
                  grid=st.get("grid", 0), guide=st.get("guide_aspect"),
                  zebra=st.get("zebra", False), peaking=st.get("peaking", False),
                  peaking_thr=st.get("peaking_thr", 190),
                  af=st.get("af"), countdown=st.get("countdown"))
    line(c, VIEW_X, 0, VIEW_X, LAND_H, PANEL_DIV, w=1.0)
    line(c, VIEW_X + VIEW_W, 0, VIEW_X + VIEW_W, LAND_H, PANEL_DIV, w=1.0)

    # --- left rail: tabs + assistants
    tabs_capsule(c, xL, 10, wL, 48, active=st.get("tab", 0), locked=st.get("locked", False))
    tab = st.get("tab", 0)
    guides = PHOTO_GUIDES if tab == 0 else VIDEO_GUIDES
    g_idx = st.get("guide_idx", 0)
    grid_idx = st.get("grid", 0)
    focus_avail = st.get("tapfocus_available", True)
    tz = st.get("zoom", 1.0)
    back_avail = st.get("auto_backup_available", True)

    # group 1: composition
    overline(c, xL, 73, "КОМПОЗИЦИЯ")
    tile(c, xL, 86, 83, 58, "ic_grid", "СЕТКА", GRID_VALUES[grid_idx], on=grid_idx != 0)
    tile(c, xL + 91, 86, 83, 58, "ic_frame", "КАДР", guides[g_idx] if g_idx else "Выкл", on=g_idx != 0)
    tile(c, xL, 152, 174, 58, "ic_expand", "МАСШТАБ", "Заполнить" if st.get("fill") else "Вписать",
         on=bool(st.get("fill")))
    # group 2: exposure
    overline(c, xL, 227, "ЭКСПОЗИЦИЯ")
    tile(c, xL, 240, 83, 58, "ic_peaking", "ПИКИНГ", "ВКЛ" if st.get("peaking") else "ВЫКЛ",
         on=bool(st.get("peaking")))
    tile(c, xL + 91, 240, 83, 58, "ic_zebra", "ЗЕБРА", "ВКЛ" if st.get("zebra") else "ВЫКЛ",
         on=bool(st.get("zebra")))
    tile(c, xL, 306, 174, 58, "ic_histogram", "ГИСТОГРАММА", "ВКЛ" if st.get("histogram") else "ВЫКЛ",
         on=bool(st.get("histogram")))
    # group 3: focus
    overline(c, xL, 381, "ФОКУС")
    if focus_avail:
        tf_on = bool(st.get("tapfocus", True))
        tile(c, xL, 394, 83, 58, "ic_af", "ТАЧ-ФОКУС", "ВКЛ" if tf_on else "ВЫКЛ", on=tf_on)
    else:
        tile(c, xL, 394, 83, 58, "ic_af", "ТАЧ-ФОКУС", "недоступно", unavailable=True, led=False)
    zoom_active = tz > 1.05
    tile(c, xL + 91, 394, 83, 58, "ic_reset", "СБРОС ЗУМА", ("%.1f×" % tz),
         on=zoom_active, disabled=not zoom_active, led=True)
    punch_hole_landscape(c)

    # --- right rail: header, status, rec bars, record/backup, histogram, deck
    header_btn(c, xR, 10, 64, 48, "ic_log", "ЖУРНАЛ")
    header_btn(c, xR + 70, 10, 64, 48, "ic_eye_off", "СКРЫТЬ")
    header_btn(c, xR + 140, 10, 64, 48, "ic_exit", "ВЫХОД")

    status_line1(c, xR, 75, live=not st.get("waiting", False), waiting=st.get("waiting", False),
                 fps=st.get("fps", "59.4"), res=st.get("res", "640x480"), fs=13.0)
    status_line2(c, xR, 93, batt=st.get("batt", 82), free=st.get("free"), fs=13.0)

    # recording bars slot: y 106..170 (two 30dp bars)
    bar_y = 106.0
    if st.get("recording"):
        rec_bar(c, xR, bar_y, wR, 30, "cam", "КАМЕРА", st.get("rec_time", "00:00"),
                state="warn" if st.get("unconfirmed") else "normal")
        bar_y += 34.0
    if st.get("phone_finishing"):
        rec_bar(c, xR, bar_y, wR, 30, "fin", "", state="finishing")
    elif st.get("phone_recording"):
        rec_bar(c, xR, bar_y, wR, 30, "backup", st.get("backup_label", "БЭКАП"), st.get("backup_time", "00:00"))

    # record / backup group
    overline(c, xR, 182, "ЗАПИСЬ И БЭКАП")
    ab_on = bool(st.get("auto_backup", False))
    if back_avail:
        tile(c, xR, 194, 98, 58, "ic_phone", "АВТО-БЭКАП", "ВКЛ" if ab_on else "ВЫКЛ", on=ab_on)
    else:
        tile(c, xR, 194, 98, 58, "ic_phone", "АВТО-БЭКАП", "недоступно", unavailable=True, led=False)
    tile(c, xR + 106, 194, 98, 58, "ic_save", "СОХРАНИТЬ", "кадр", led=False)

    if st.get("histogram"):
        hist_view(c, xR, 264, wR, 62, scene, header_h=15.0, fs_title=9.0, fs_clip=10.5)

    if st.get("freeze_ui"):
        # countdown active: assistants / record group are frozen (dimmed on the opaque rail)
        rr(c, 0, 58, VIEW_X - 1, LAND_H - 58, 0, fill=(11, 14, 18, 172))
        rr(c, VIEW_X + VIEW_W + 1, 104, RAIL_W - 1, 236, 0, fill=(11, 14, 18, 172))

    # deck: secondary + primary
    if tab == 0:
        deck_timer_btn(c, xR, 340, wR, 48, st.get("timer_sec", 0),
                       disabled=bool(st.get("countdown")), r=12.0)
    else:
        deck_phone_btn(c, xR, 340, wR, 48, mode=st.get("phone_mode", "idle"), r=12.0,
                       disabled=bool(st.get("movie_inflight")))
    p = st.get("primary", {"style": "accent", "label": "СПУСК", "icon": "ic_shutter"})
    primary_btn(c, xR, 396, wR, 72, style=p["style"], label=p["label"], icon_name=p.get("icon"), r=16.0)
    return c


def compose_clean_landscape(st, scene):
    c = Canvas(LAND_W, LAND_H, 1920, 864, ss=2, bg="#000000")
    draw_viewport(c, 0, 0, LAND_W, LAND_H, scene, fill_mode=st.get("fill", False), overlays=False)
    if st.get("recording"):
        t = st.get("rec_time", "00:42")
        h = 56.0
        w = 18 + 14 + 8 + tw(c, "СТОП", 15.0, "med", 0.05) + 8 + tw(c, t, 15.0, "med") + 18
        x = LAND_W - 16 - w
        y = LAND_H - 16 - h
        shadow(c, x + 2, y + 2, w - 4, h - 4, 12, blur=10, dy=4, color=(0, 0, 0, 150), spread=-2)
        rr(c, x, y, w, h, 14, fill=REC_FILL, outline=(255, 255, 255, 40), ow=1)
        line(c, x + 14, y + 1.4, x + w - 14, y + 1.4, (255, 255, 255, 40), w=1.2)
        cy = y + h / 2
        rr(c, x + 18.5, cy - 6.5, 13.0, 13.0, 2.0, fill=(255, 255, 255, 255))
        text(c, x + 18 + 14 + 8, cy, "СТОП", 15.0, (255, 255, 255, 255), "med", "lm", tracking=0.05)
        text(c, x + w - 18, cy, t, 15.0, (255, 255, 255, 250), "med", "rm")
    return c


# ===========================================================================
# Portrait monitor (480 x 1040 dp): top zone 136 | viewport 480x384 | bottom zone 520
# ===========================================================================
def chk(name, end, limit):
    if end > limit + 0.5:
        print("  !! overflow %s: %.1f > %.1f dp" % (name, end, limit))


def compose_monitor_portrait(st, scene):
    c = Canvas(PORT_W, PORT_H, 720, 1560, ss=2, bg=RAIL_BG)
    tab = st.get("tab", 0)
    locked = st.get("locked", False)
    # viewport y 136..520
    draw_viewport(c, 0, 136, PORT_W, 384, scene,
                  fill_mode=st.get("fill", False), zoom=st.get("zoom", 1.0),
                  grid=st.get("grid", 0), guide=st.get("guide_aspect"),
                  zebra=st.get("zebra", False), peaking=st.get("peaking", False),
                  peaking_thr=st.get("peaking_thr", 190),
                  af=st.get("af"), countdown=st.get("countdown"))
    line(c, 0, 136, PORT_W, 136, PANEL_DIV, 1.0)
    line(c, 0, 520, PORT_W, 520, PANEL_DIV, 1.0)
    punch_hole_portrait(c)

    # --- top zone
    tabs_capsule(c, 16, 36, 172, 48, active=tab, locked=locked, fs=13.0)
    header_btn(c, 296, 36, 52, 48, "ic_log", "ЖУРНАЛ")
    header_btn(c, 354, 36, 52, 48, "ic_eye_off", "СКРЫТЬ")
    header_btn(c, 412, 36, 52, 48, "ic_exit", "ВЫХОД")
    e = status_line1(c, 16, 99, live=not st.get("waiting", False), waiting=st.get("waiting", False),
                     fps=st.get("fps", "59.4"), res=st.get("res", "640x480"), fs=13.5)
    chk("portrait status1", e, 244)
    e = status_line2(c, 16, 119, batt=st.get("batt", 82), free=st.get("free"), fs=13.5)
    chk("portrait status2", e, 244)
    if st.get("histogram"):
        hist_view(c, 250, 88, 214, 42, scene, header_h=13.5, fs_title=8.7, fs_clip=9.8)

    # --- bottom zone (y 520..1040)
    # record strip (fixed slot)
    rx = 16.0
    if st.get("recording"):
        w = rec_chip(c, rx, 522, "cam", "КАМЕРА", st.get("rec_time", "00:00"),
                     state="warn" if st.get("unconfirmed") else "normal")
        rx += w + 6
    if st.get("phone_finishing"):
        rec_chip(c, rx, 522, "fin", "", state="finishing")
    elif st.get("phone_recording"):
        rec_chip(c, rx, 522, "backup", st.get("backup_label", "БЭКАП"), st.get("backup_time", "00:00"))
    chk("portrait rec strip", rx if not st.get("phone_finishing") else 300, 464)

    guides = PHOTO_GUIDES if tab == 0 else VIDEO_GUIDES
    g_idx = st.get("guide_idx", 0)
    grid_idx = st.get("grid", 0)

    # group: composition
    overline(c, 16, 566, "КОМПОЗИЦИЯ")
    rows_y = (574.0, 628.0, 682.0)
    # labels column
    text(c, 16, rows_y[0] + 24, "Сетка", 12.5, TXT_2, "reg", "lm")
    text(c, 16, rows_y[1] + 24, "Кадр", 12.5, TXT_2, "reg", "lm")
    text(c, 16, rows_y[2] + 24, "Масштаб", 12.5, TXT_2, "reg", "lm")
    cur = 82.0
    for i, lab in enumerate(GRID_VALUES_FULL):
        w = choice_chip(c, cur, rows_y[0], lab, i == grid_idx, fs=13.5)
        cur += w + 6
    chk("portrait grid chips", cur - 6, 464)
    cur = 82.0
    for i, lab in enumerate(guides):
        w = choice_chip(c, cur, rows_y[1], lab, i == g_idx, fs=13.5)
        cur += w + 6
    chk("portrait guide chips", cur - 6, 464)
    segmented(c, 82, rows_y[2], 382, 48, ["Вписать", "Заполнить"], 1 if st.get("fill") else 0, fs=14.0)

    # group: exposure
    overline(c, 16, 746, "ЭКСПОЗИЦИЯ")
    cur = 16.0
    cur += toggle_chip(c, cur, 756, "ic_peaking", "Пикинг", bool(st.get("peaking"))) + 6
    cur += toggle_chip(c, cur, 756, "ic_zebra", "Зебра", bool(st.get("zebra"))) + 6
    cur += toggle_chip(c, cur, 756, "ic_histogram", "Гистограмма", bool(st.get("histogram"))) + 6
    chk("portrait exposure row", cur - 6, 464)

    # group: focus
    overline(c, 16, 820, "ФОКУС")
    cur = 16.0
    if st.get("tapfocus_available", True):
        tf_on = bool(st.get("tapfocus", True))
        cur += toggle_chip(c, cur, 830, "ic_af", "Тач-фокус", tf_on) + 6
    else:
        cur += lock_hint_chip(c, cur, 830, "Тач-фокус", "недоступен при записи камеры", fs=13.0) + 6
    tz = st.get("zoom", 1.0)
    zoom_active = tz > 1.05
    cur += action_chip(c, cur, 830, "ic_reset", "Сброс", value="%.1f×" % tz, on=zoom_active,
                       disabled=not zoom_active) + 6
    chk("portrait focus row", cur - 6, 464)

    # group: record / backup
    overline(c, 16, 894, "ЗАПИСЬ И БЭКАП")
    cur = 16.0
    ab_on = bool(st.get("auto_backup", False))
    if st.get("auto_backup_available", True):
        cur += toggle_chip(c, cur, 904, "ic_phone", "Авто-бэкап", ab_on) + 6
    else:
        cur += lock_hint_chip(c, cur, 904, "Авто-бэкап", "недоступен при записи", fs=13.0) + 6
    cur += action_chip(c, cur, 904, "ic_save", "Сохранить кадр") + 6
    chk("portrait backup row", cur - 6, 464)

    # deck
    dy = 960.0
    if tab == 0:
        deck_timer_btn(c, 16, dy, 150, 72, st.get("timer_sec", 0), disabled=bool(st.get("countdown")), r=16.0)
    else:
        deck_phone_btn(c, 16, dy, 150, 72, mode=st.get("phone_mode", "idle"), r=16.0,
                       disabled=bool(st.get("movie_inflight")))
    p = st.get("primary", {"style": "accent", "label": "СПУСК", "icon": "ic_shutter"})
    primary_btn(c, 176, dy, 288, 72, style=p["style"], label=p["label"], icon_name=p.get("icon"), r=16.0)
    chk("portrait deck", dy + 72, 1039)
    return c


# ===========================================================================
# Log dialog (only remaining secondary surface, opened by the header icon)
# ===========================================================================
LOG_LINES = [
    "Fuji Monitor v0.2.1",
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
    "app: grid mode=1",
    "app: guide photo = 3:2",
]


def render_log_landscape(scene):
    base = compose_monitor_landscape(state_photo_landscape(), scene)
    c = base
    # modal dim
    rr(c, 0, 0, LAND_W, LAND_H, 0, fill=(3, 4, 6, 132))
    dw, dh = 764.0, 424.0
    dx, dy = (LAND_W - dw) / 2.0, (LAND_H - dh) / 2.0
    shadow(c, dx, dy, dw, dh, 22, blur=18, dy=8, color=(0, 0, 0, 150))
    rr(c, dx, dy, dw, dh, 22, fill=SURFACE_1, outline="#2A3340", ow=1.0)
    # header
    text(c, dx + 24, dy + 33, "Журнал", 22.0, TXT_1, "med", "lm")
    text(c, dx + 24, dy + 58, "Fuji Monitor v0.2.1  ·  журнал сеанса  ·  новые строки внизу", 12.0, TXT_3, "reg", "lm")
    # close button
    cx, cy = dx + dw - 24 - 24, dy + 40
    rr(c, cx, cy - 22, 46, 44, 12, fill=TILE_BG, outline=TILE_BORDER, ow=1)
    icon(c, "ic_close", cx + 23, cy, 18, (190, 200, 214, 255), sw=2.1)
    # log box
    lx, ly, lw, lh = dx + 24, dy + 86, dw - 48, dh - 86 - 82
    rr(c, lx, ly, lw, lh, 14, fill="#07090C", outline="#1E2630", ow=1)
    ty = ly + 14
    for i, ln in enumerate(LOG_LINES):
        col = (214, 222, 232, 240) if i == 0 else ((150, 162, 178, 235) if i < 4 else (188, 199, 213, 240))
        if ln.startswith("app: lv stats") or ln.strip().startswith("jpeg="):
            col = (140, 205, 215, 240)
        text(c, lx + 16, ty, ln, 11.0, col, "mono", "la")
        ty += 14.3
    # fade at the bottom of the log box (hints that more lines follow)
    vgrad(c, lx + 1, ly + lh - 20, lw - 2, 19, [(0, (7, 9, 12, 0)), (1, (7, 9, 12, 215))])
    # footer
    fy = dy + dh - 24 - 48
    text(c, dx + 24, fy + 16, "Журнал остаётся на телефоне и отправляется", 12.0, TXT_2, "reg", "lm")
    text(c, dx + 24, fy + 34, "только по кнопке «Поделиться».", 12.0, TXT_2, "reg", "lm")
    # buttons right: clear (ghost danger) + share (primary)
    bw_share = 176.0
    bx = dx + dw - 24 - bw_share
    shadow(c, bx + 2, fy + 2, bw_share - 4, 44, 10, blur=8, dy=3, color=(233, 83, 42, 80), spread=-2)
    rr(c, bx, fy, bw_share, 48, 14, fill=ACCENT_DEEP, outline=(255, 255, 255, 34), ow=1)
    icon(c, "ic_share", bx + 22, fy + 24, 18, (255, 255, 255, 255), sw=2.1)
    text(c, bx + 38, fy + 24, "Поделиться", 14.5, (255, 255, 255, 255), "med", "lm")
    bw_clear = 138.0
    bx2 = bx - 10 - bw_clear
    rr(c, bx2, fy, bw_clear, 48, 14, fill="#1A1315", outline="#4A2E2D", ow=1)
    icon(c, "ic_trash", bx2 + 22, fy + 24, 17, (255, 160, 152, 240), sw=2.1)
    text(c, bx2 + 38, fy + 24, "Очистить", 14.5, (255, 176, 168, 245), "med", "lm")
    return c


# ===========================================================================
# State presets
# ===========================================================================
def state_photo_landscape():
    return dict(tab=0, locked=False, fps="59.4", res="640x480", batt=82, timer_sec=5,
                grid=1, guide_idx=1, guide_aspect=1.5, fill=False, peaking=False, zebra=True,
                histogram=True, tapfocus=True, auto_backup=False, zoom=1.0,
                primary={"style": "accent", "label": "СПУСК", "icon": "ic_shutter"})


def state_video_idle_landscape():
    return dict(tab=1, locked=False, fps="59.4", res="640x480", batt=82, timer_sec=0,
                grid=0, guide_idx=1, guide_aspect=16.0 / 9.0, fill=False, peaking=False, zebra=False,
                histogram=True, tapfocus=True, auto_backup=False, zoom=1.0, phone_mode="idle",
                primary={"style": "rec", "label": "ЗАПИСЬ", "icon": "ic_record"})


def state_video_recording_landscape():
    return dict(tab=1, locked=True, fps="24.0", res="640x480", batt=82, free="54.3 ГБ", timer_sec=0,
                grid=0, guide_idx=1, guide_aspect=16.0 / 9.0, fill=False, peaking=True, zebra=False,
                histogram=True, tapfocus_available=False, auto_backup=True, auto_backup_available=False,
                zoom=1.0, recording=True, rec_time="00:42", phone_recording=True,
                backup_label="БЭКАП", backup_time="00:42", phone_mode="rec", peaking_thr=215,
                primary={"style": "rec_active", "label": "СТОП", "icon": "ic_stop"})


def state_countdown_landscape():
    st = state_photo_landscape()
    st.update(locked=True, freeze_ui=True, countdown=(3, 5),
              primary={"style": "cancel", "label": "Отмена", "icon": "ic_close"})
    return st


def state_photo_portrait():
    return dict(tab=0, locked=False, fps="59.4", res="640x480", batt=82, timer_sec=5,
                grid=1, guide_idx=1, guide_aspect=1.5, fill=False, peaking=False, zebra=False,
                histogram=True, tapfocus=True, auto_backup=False, zoom=1.0,
                af=(0.508, 0.715, "ok"),
                primary={"style": "accent", "label": "СПУСК", "icon": "ic_shutter"})


def state_video_recording_portrait():
    return dict(tab=1, locked=True, fps="24.0", res="640x480", batt=82, free="54.3 ГБ", timer_sec=0,
                grid=0, guide_idx=1, guide_aspect=16.0 / 9.0, fill=False, peaking=True, zebra=False,
                histogram=True, tapfocus_available=False, auto_backup=True, auto_backup_available=False,
                zoom=1.0, recording=True, rec_time="00:42", phone_recording=True,
                backup_label="БЭКАП", backup_time="00:42", phone_mode="rec", peaking_thr=215,
                primary={"style": "rec_active", "label": "СТОП", "icon": "ic_stop"})


# ===========================================================================
# Start screen (portrait 480x1040, landscape 1062x478)
# ===========================================================================
def wrap(c, s, sp, weight, maxw, tracking=0.0):
    words = s.split(" ")
    lines, cur = [], ""
    for wd in words:
        t = wd if not cur else cur + " " + wd
        if tw(c, t, sp, weight, tracking) <= maxw or not cur:
            cur = t
        else:
            lines.append(cur)
            cur = wd
    if cur:
        lines.append(cur)
    return lines


def para(c, x, y_top, lines, sp, color, weight="reg", line_h=None):
    lh = line_h if line_h is not None else sp * 1.38
    for i, ln in enumerate(lines):
        text(c, x, y_top + i * lh, ln, sp, color, weight, "la")
    return y_top + len(lines) * lh


def logo_mark(c, x, y, size=36.0):
    rr(c, x, y, size, size, size * 0.29, fill=ACCENT_DEEP, outline=(255, 255, 255, 38), ow=1.0)
    icon(c, "ic_logo", x + size / 2, y + size / 2, size * 0.64, (255, 255, 255, 255), sw=2.3)


def version_pill(c, x_right, cy, text_str):
    s = text_str
    w = 12 + tw(c, s, 11.5, "med") + 12
    x = x_right - w
    rr(c, x, cy - 14, w, 28, 14, fill=(40, 24, 17, 255), outline=(255, 106, 58, 130), ow=1.0)
    text(c, x + w / 2, cy, s, 11.5, (255, 160, 128, 255), "med", "mm")
    return w


def start_bg(c, w, h, gx, gy, gx2, gy2):
    rr(c, 0, 0, w, h, 0, fill=BG)
    radial_glow(c, gx, gy, 300, ACCENT, alpha=0.11, power=2.3)
    radial_glow(c, gx2, gy2, 280, "#2F6BFF", alpha=0.055, power=2.3)


def primary_cta(c, x, y, w, h, label, ic="ic_arrow_right", fs=17.0):
    shadow(c, x + 2, y + 2, w - 4, h - 4, 14, blur=10, dy=4, color=(233, 83, 42, 85), spread=-2)
    rr(c, x, y, w, h, 16, fill=ACCENT_DEEP, outline=(255, 255, 255, 34), ow=1.0)
    line(c, x + 16, y + 1.4, x + w - 16, y + 1.4, (255, 255, 255, 36), w=1.2)
    lw = tw(c, label, fs, "med")
    total = 20 + 10 + lw
    sx = x + (w - total) / 2.0
    icon(c, ic, sx + 10, y + h / 2, 20, (255, 255, 255, 255), sw=2.2)
    text(c, sx + 30, y + h / 2, label, fs, (255, 255, 255, 255), "med", "lm")


def secondary_btn(c, x, y, w, h, ic, label, fs=14.0):
    rr(c, x, y, w, h, 14, fill=SURFACE_2, outline=STROKE_2, ow=1.0)
    lw = tw(c, label, fs, "med")
    total = 18 + 8 + lw
    sx = x + (w - total) / 2.0
    icon(c, ic, sx + 9, y + h / 2, 18, (206, 214, 224, 245), sw=2.1)
    text(c, sx + 26, y + h / 2, label, fs, (236, 240, 246, 250), "med", "lm")


def wifi_card(c, x, y, w, compact=False):
    """Wi-Fi status card (green state in mockups). Returns bottom y."""
    pad = 16.0
    h = 162.0
    rr(c, x, y, w, h, 20, fill=SURFACE_1, outline="#232B36", ow=1.0)
    icx, icy = x + pad + 20, y + pad + 20
    radial_glow(c, icx, icy, 30, SUCCESS, alpha=0.14)
    ellipse(c, icx, icy, 20, fill=(19, 36, 27, 255), outline=(74, 222, 128, 90), ow=1.0)
    icon(c, "ic_wifi", icx, icy, 21, C(SUCCESS), sw=2.1)
    tx = x + pad + 40 + 12
    text(c, tx, y + pad + 10, "СЕТЬ КАМЕРЫ", 10.0, TXT_3, "med", "lm", tracking=0.08)
    text(c, tx, y + pad + 29, "FUJIFILM-X-A5-1206", 17.0, TXT_1, "med", "lm")
    # status pill
    s = "Сеть камеры"
    pw = 11 + 7 + 6 + tw(c, s, 12.0, "med") + 11
    px = x + w - pad - pw
    rr(c, px, icy - 14, pw, 28, 14, fill=(18, 38, 28, 255), outline=(74, 222, 128, 110), ow=1.0)
    ellipse(c, px + 11 + 3.5, icy, 3.5, fill=C(SUCCESS))
    text(c, px + 11 + 7 + 6, icy, s, 12.0, (134, 239, 172, 255), "med", "lm")
    # divider
    line(c, x + pad, y + 68, x + w - pad, y + 68, "#1E2631", w=1.0)
    # detail line 1
    cx1 = x + pad
    cy1 = y + 86
    text(c, cx1, cy1, "IP", 12.0, TXT_3, "med", "lm")
    cx1 += tw(c, "IP", 12.0, "med") + 6
    text(c, cx1, cy1, "192.168.28.2/16", 13.0, TXT_1, "med", "lm")
    cx1 += tw(c, "192.168.28.2/16", 13.0, "med") + 10
    ellipse(c, cx1 + 1.5, cy1, 1.5, fill=(255, 255, 255, 60))
    cx1 += 12
    text(c, cx1, cy1, "шлюз", 12.0, TXT_3, "med", "lm")
    cx1 += tw(c, "шлюз", 12.0, "med") + 6
    text(c, cx1, cy1, "192.168.0.1", 13.0, TXT_1, "med", "lm")
    # detail line 2
    cy2 = y + 107
    icon(c, "ic_check_circle", x + pad + 7, cy2, 15, C(SUCCESS), sw=2.1)
    text(c, x + pad + 20, cy2, "Адрес камеры 192.168.0.1 в той же подсети (маска /16)", 12.5, TXT_2, "reg", "lm")
    # hint
    hint = "Нужна именно сеть камеры FUJIFILM-X-A5-…, а не домашний Wi-Fi. Мобильный интернет можно оставить включённым."
    hl = wrap(c, hint, 12.0, "reg", w - 2 * pad)
    para(c, x + pad, y + 120, hl, 12.0, TXT_3, "reg", 16.2)
    return y + h


STEP_TITLES = ["Включите Wi-Fi на камере", "Подключите телефон к сети камеры", "Нажмите «Подключиться»"]
STEP_BODIES_P = [
    "MENU → WIRELESS COMMUNICATION. Камера создаст сеть вида FUJIFILM-X-A5-XXXX.",
    "В настройках Wi-Fi выберите сеть камеры. На запрос Xiaomi «Wi-Fi без доступа в интернет» оставьте подключение; при обрывах отключите мобильные данные.",
    "Если камера запросит подтверждение, нажмите OK на камере. В remote-режиме кнопки камеры блокируются; выход из монитора: кнопка «Выход» или выключение камеры.",
]
STEP_BODIES_L = [
    "MENU → WIRELESS COMMUNICATION. Камера создаст сеть вида FUJIFILM-X-A5-XXXX.",
    "Выберите сеть камеры в настройках Wi-Fi. На «Wi-Fi без доступа в интернет» оставьте подключение; при обрывах отключите мобильные данные.",
    "Если камера спросит подтверждение, нажмите OK. В remote-режиме кнопки камеры блокируются; выход: кнопка «Выход» или выключение камеры.",
]
WARN_BODY_P = ("Поток идёт по Wi-Fi камеры (PTP/IP). На X-A5 он официально не проверялся: возможны задержки "
               "или отсутствие картинки. Если Wi-Fi-режим не заработает, понадобится HDMI-карта захвата.")
WARN_BODY_L = ("Поток идёт по Wi-Fi камеры (PTP/IP); на X-A5 он официально не проверялся: возможны задержки или отсутствие "
               "картинки. Если Wi-Fi-режим не заработает, понадобится HDMI-карта захвата.")


def steps_card(c, x, y, w, body_width=None, bodies=None, titles=None, row_pad=10.0):
    titles = titles or STEP_TITLES
    bodies = bodies or STEP_BODIES_P
    pad = 16.0
    text_w = (body_width if body_width else (w - 54 - 16))
    # measure
    rows = []
    total = 0.0
    for i in range(3):
        bl = wrap(c, bodies[i], 12.5, "reg", text_w)
        lh = 17.0
        row_h = row_pad + 19 + 2 + len(bl) * lh + row_pad
        rows.append((bl, row_h, lh))
        total += row_h
    total += 2  # two dividers
    rr(c, x, y, w, total, 20, fill=SURFACE_1, outline="#232B36", ow=1.0)
    cy = y
    for i in range(3):
        bl, row_h, lh = rows[i]
        # badge
        bx, by = x + pad + 13, cy + row_pad + 10
        ellipse(c, bx, by, 13, fill=(27, 34, 45, 255), outline=(58, 70, 86, 255), ow=1.0)
        text(c, bx, by, str(i + 1), 12.5, (255, 160, 128, 255), "med", "mm")
        tx = x + pad + 26 + 12
        text(c, tx, by, titles[i], 14.5, TXT_1, "med", "lm")
        para(c, tx, cy + row_pad + 21, bl, 12.5, TXT_2, "reg", lh)
        cy += row_h
        if i < 2:
            line(c, x + pad, cy, x + w - pad, cy, "#1D2530", w=1.0)
            cy += 1.0
    return y + total


def warning_card(c, x, y, w, body=None):
    title = "Это не HDMI-монитор"
    body = body or WARN_BODY_P
    pad = 12.0
    tx = x + pad + 18 + 10
    bl = wrap(c, body, 12.5, "reg", x + w - pad - tx)
    lh = 17.0
    h = pad + 20 + 4 + len(bl) * lh + pad - 1
    rr(c, x, y, w, h, 18, fill=SURFACE_1, outline="#232B36", ow=1.0)
    icon(c, "ic_alert", x + pad + 9, y + pad + 10, 18, C(WARN), sw=2.1)
    text(c, tx, y + pad + 10, title, 13.5, TXT_1, "med", "lm")
    para(c, tx, y + pad + 20 + 4, bl, 12.5, TXT_2, "reg", lh)
    return y + h


def log_section(c, x, y, w, box_h, n_lines=4, fs=10.5, lh=15.2):
    text(c, x, y + 11, "Журнал", 15.0, TXT_1, "med", "lm")
    text(c, x + tw(c, "Журнал", 15.0, "med") + 9, y + 11.5, "последние строки", 11.5, TXT_3, "reg", "lm")
    open_lbl = "Открыть"
    cw = tw(c, open_lbl, 13.0, "med")
    text(c, x + w, y + 11, open_lbl, 13.0, C(ACCENT_TEXT), "med", "rm")
    icon(c, "ic_chevron", x + w - cw - 11, y + 11.5, 13, C(ACCENT_TEXT), sw=2.3)
    by = y + 26
    rr(c, x, by, w, box_h, 14, fill="#07090C", outline="#1E2630", ow=1.0)
    lines = LOG_LINES[-n_lines:]
    ty = by + 10
    for ln in lines:
        col = (188, 199, 213, 235)
        if "lv stats" in ln or ln.strip().startswith("jpeg="):
            col = (140, 205, 215, 235)
        text(c, x + 12, ty, ln, fs, col, "mono", "la")
        ty += lh
    return by + box_h


def compose_start_portrait():
    c = Canvas(PORT_W, PORT_H, 720, 1560, ss=2, bg=BG)
    start_bg(c, PORT_W, PORT_H, 440, 30, -30, 980)
    punch_hole_portrait(c)
    # header
    logo_mark(c, 16, 40, 36)
    text(c, 62, 58, "Fuji Monitor", 18.0, TXT_1, "med", "lm")
    version_pill(c, 464, 58, "v0.2.1 · эксперимент")
    # hero
    text(c, 16, 92, "Live View с Fujifilm X-A5", 28.0, TXT_1, "black", "la")
    text(c, 16, 123, "на телефоне", 28.0, TXT_1, "black", "la")
    chk("start hero L1", 16 + tw(c, "Live View с Fujifilm X-A5", 28.0, "black"), 464)
    sub = wrap(c, "Накамерный монитор по Wi-Fi: кадр, помощники экспозиции, спуск и запись. Без HDMI-карты и перепрошивки.", 14.5, "reg", 448)
    para(c, 16, 161, sub, 14.5, TXT_2, "reg", 20.0)
    y = 161 + len(sub) * 20.0 + 8
    # wifi card
    y = wifi_card(c, 16, y, 448)
    y += 10
    primary_cta(c, 16, y, 448, 64, "Подключиться к камере")
    y += 64 + 10
    secondary_btn(c, 16, y, 219, 56, "ic_wifi", "Настройки Wi-Fi")
    secondary_btn(c, 245, y, 219, 56, "ic_share", "Поделиться журналом")
    y += 56 + 16
    # steps
    text(c, 16, y + 10, "Подключение за 3 шага", 16.0, TXT_1, "med", "lm")
    y = steps_card(c, 16, y + 26, 448)
    y += 10
    y = warning_card(c, 16, y, 448)
    y += 8
    log_section(c, 16, y, 448, 68, n_lines=4)
    print("  start portrait last y =", round(y + 26 + 68, 1))
    return c


def compose_start_landscape():
    c = Canvas(LAND_W, LAND_H, 1920, 864, ss=2, bg=BG)
    start_bg(c, LAND_W, LAND_H, 900, -30, 0, 520)
    punch_hole_landscape(c)
    # left column
    xL, wL = 46.0, 468.0
    logo_mark(c, xL, 16, 34)
    text(c, xL + 46, 33, "Fuji Monitor", 17.0, TXT_1, "med", "lm")
    version_pill(c, xL + wL, 33, "v0.2.1 · эксперимент")
    text(c, xL, 56, "Live View с Fujifilm X-A5", 26.0, TXT_1, "black", "la")
    text(c, xL, 86, "на телефоне", 26.0, TXT_1, "black", "la")
    chk("start land hero", xL + tw(c, "Live View с Fujifilm X-A5", 26.0, "black"), xL + wL)
    sub = wrap(c, "Накамерный монитор по Wi-Fi: кадр, помощники экспозиции, спуск и запись. Без HDMI-карты и перепрошивки.", 14.0, "reg", wL)
    para(c, xL, 121, sub, 14.0, TXT_2, "reg", 19.5)
    y = 121 + len(sub) * 19.5 + 8
    y = wifi_card(c, xL, y, wL)
    y += 10
    primary_cta(c, xL, y, wL, 60, "Подключиться к камере", fs=16.5)
    y += 60 + 8
    secondary_btn(c, xL, y, (wL - 10) / 2, 52, "ic_wifi", "Настройки Wi-Fi")
    secondary_btn(c, xL + (wL - 10) / 2 + 10, y, (wL - 10) / 2, 52, "ic_share", "Поделиться журналом")
    print("  start landscape left bottom =", round(y + 52, 1))
    # right column
    xR, wR = 540.0, 498.0
    y = steps_card(c, xR, 20, wR, bodies=STEP_BODIES_L, row_pad=8.0)
    y += 8
    y = warning_card(c, xR, y, wR, body=WARN_BODY_L)
    y += 8
    log_section(c, xR, y, wR, 62, n_lines=3)
    print("  start landscape right bottom =", round(y + 26 + 62, 1))
    return c


def render_to_file(c, name):
    img = c.finish()
    path = os.path.join(HERE, name)
    img.save(path, optimize=True)
    print("saved", name, img.size)
    return path


def main(argv):
    names = argv or ["all"]
    do_all = names == ["all"] or "all" in names
    sunset = make_sunset_scene()
    city = make_city_scene()

    if do_all or "monitor_photo_landscape" in names:
        c = compose_monitor_landscape(state_photo_landscape(), sunset)
        render_to_file(c, "monitor_photo_landscape.png")
    if do_all or "monitor_video_idle_landscape" in names:
        c = compose_monitor_landscape(state_video_idle_landscape(), city)
        render_to_file(c, "monitor_video_idle_landscape.png")
    if do_all or "monitor_video_recording_landscape" in names:
        c = compose_monitor_landscape(state_video_recording_landscape(), city)
        render_to_file(c, "monitor_video_recording_landscape.png")
    if do_all or "monitor_countdown_landscape" in names:
        c = compose_monitor_landscape(state_countdown_landscape(), sunset)
        render_to_file(c, "monitor_countdown_landscape.png")
    if do_all or "monitor_clean_landscape" in names:
        c = compose_clean_landscape(dict(recording=True, rec_time="00:42", fill=False), sunset)
        render_to_file(c, "monitor_clean_landscape.png")
    if do_all or "monitor_photo_portrait" in names:
        c = compose_monitor_portrait(state_photo_portrait(), sunset)
        render_to_file(c, "monitor_photo_portrait.png")
    if do_all or "monitor_video_recording_portrait" in names:
        c = compose_monitor_portrait(state_video_recording_portrait(), city)
        render_to_file(c, "monitor_video_recording_portrait.png")
    if do_all or "monitor_log_landscape" in names:
        c = render_log_landscape(sunset)
        render_to_file(c, "monitor_log_landscape.png")
    if do_all or "start_screen_portrait" in names:
        c = compose_start_portrait()
        render_to_file(c, "start_screen_portrait.png")
    if do_all or "start_screen_landscape" in names:
        c = compose_start_landscape()
        render_to_file(c, "start_screen_landscape.png")


if __name__ == "__main__":
    main(sys.argv[1:])
