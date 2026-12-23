# -*- coding: utf-8 -*-
"""Start screen v0.2.2 - camera-menu language: flat dark background, hairlines, rows, bare icons.
No cards, no pills, no nested boxes."""
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from render_v022 import *  # noqa: F401,F403
import render_v022 as V
import render_mockups as B

BG = "#0A0C0F"
HAIR = (255, 255, 255, 30)
HAIR_SOFT = (255, 255, 255, 22)
TXT = (244, 246, 249, 255)
MUTED = (166, 177, 192, 255)
DIMTXT = (122, 133, 149, 255)

STEP_TITLES = ["Включите Wi-Fi на камере", "Подключите телефон к сети камеры", "Нажмите «Подключиться»"]
STEP_P = [
    "MENU → WIRELESS COMMUNICATION. Камера создаст сеть вида FUJIFILM-X-A5-XXXX.",
    "В настройках Wi-Fi выберите сеть камеры. На запрос Xiaomi «Wi-Fi без доступа в интернет» оставьте подключение; при обрывах отключите мобильные данные.",
    "Если камера запросит подтверждение, нажмите OK на камере. В remote-режиме кнопки камеры блокируются; выход из монитора: кнопка «Выход» или выключение камеры.",
]
STEP_L = [
    "MENU → WIRELESS COMMUNICATION. Камера создаст сеть вида FUJIFILM-X-A5-XXXX.",
    "Выберите сеть камеры в настройках Wi-Fi. На «Wi-Fi без доступа в интернет» оставьте подключение; при обрывах отключите мобильные данные.",
    "Если камера спросит подтверждение, нажмите OK. В remote-режиме кнопки камеры блокируются; выход: кнопка «Выход» или выключение камеры.",
]
WARN_P = ("Поток идёт по Wi-Fi камеры (PTP/IP). На X-A5 он официально не проверялся: возможны задержки "
          "или отсутствие картинки. Если Wi-Fi-режим не заработает, понадобится HDMI-карта захвата.")
WARN_L = ("Поток идёт по Wi-Fi камеры (PTP/IP); на X-A5 он официально не проверялся: возможны задержки или отсутствие "
          "картинки. Если Wi-Fi-режим не заработает, понадобится HDMI-карта захвата.")
HINT = "Нужна именно сеть камеры FUJIFILM-X-A5-…, а не домашний Wi-Fi. Мобильный интернет можно оставить включённым."
FOOTER = ("Протокол: открытые библиотеки libfuji и libpict. Приложение не изменяет прошивку камеры, не содержит рекламы "
          "и не заменяет HDMI-монитор. Тестовая сборка для Xiaomi 13 Pro (Android 13).")


def wrap(c, s, sp, weight, maxw):
    words = s.split(" ")
    lines, cur = [], ""
    for wd in words:
        t = wd if not cur else cur + " " + wd
        if B.tw(c, t, sp, weight) <= maxw or not cur:
            cur = t
        else:
            lines.append(cur)
            cur = wd
    if cur:
        lines.append(cur)
    return lines


def para(c, x, y, lines, sp, col, weight="reg", lh=None):
    lh = lh if lh is not None else sp * 1.36
    for i, ln in enumerate(lines):
        B.text(c, x, y + i * lh, ln, sp, col, weight, "la")
    return y + len(lines) * lh


def hline(c, x0, x1, y, col=HAIR):
    B.line(c, x0, y, x1, y, col, 1.0)


def s_header(c, x, y, w, tag="v0.2.2 · ЭКСПЕРИМЕНТ"):
    g22(c, "ic_logo", x + 13, y + 14, 26, CA(ACC), halo=False)
    B.text(c, x + 36, y + 14, "FUJI MONITOR", 15.5, TXT, "med", "lm", tracking=0.14)
    B.text(c, x + w, y + 14.5, tag, 10.5, DIMTXT, "med", "rm", tracking=0.08)
    return y + 28


def s_wifi_block(c, x, y, w):
    # row 1: icon + overline + SSID + colored status (dot + text, no pill)
    cy = y + 28
    g22(c, "ic_wifi", x + 11, cy, 22, CA(GREEN), halo=False)
    B.text(c, x + 34, y + 16, "СЕТЬ КАМЕРЫ", 10.0, DIMTXT, "med", "lm", tracking=0.10)
    B.text(c, x + 34, y + 38, "FUJIFILM-X-A5-1206", 17.0, TXT, "med", "lm")
    s = "Сеть камеры"
    ws = B.tw(c, s, 12.5, "med")
    B.text(c, x + w, cy, s, 12.5, CA(GREEN), "med", "rm")
    B.ellipse(c, x + w - ws - 11, cy, 3.8, fill=CA(GREEN))
    # row 2: IP / gateway
    cy2 = y + 70
    cur = x
    B.text(c, cur, cy2, "IP", 10.0, DIMTXT, "med", "lm", tracking=0.08)
    cur += B.tw(c, "IP", 10.0, "med", 0.08) + 7
    B.text(c, cur, cy2, "192.168.28.2/16", 13.0, TXT, "med", "lm")
    cur += B.tw(c, "192.168.28.2/16", 13.0, "med") + 12
    B.ellipse(c, cur, cy2, 1.5, fill=(255, 255, 255, 70))
    cur += 12
    B.text(c, cur, cy2, "ШЛЮЗ", 10.0, DIMTXT, "med", "lm", tracking=0.08)
    cur += B.tw(c, "ШЛЮЗ", 10.0, "med", 0.08) + 7
    B.text(c, cur, cy2, "192.168.0.1", 13.0, TXT, "med", "lm")
    # row 3: subnet check
    cy3 = y + 92
    g22(c, "ic_check_circle", x + 8, cy3, 15, CA(GREEN), halo=False)
    B.text(c, x + 22, cy3, "Адрес камеры 192.168.0.1 в той же подсети (маска /16)", 12.5, MUTED, "reg", "lm")
    # hint
    hl = wrap(c, HINT, 12.0, "reg", w)
    b = para(c, x, y + 106, hl, 12.0, DIMTXT, "reg", 16.2)
    return b


def s_connect_row(c, x, y, w, h=64.0, bar_x=None):
    # accent left bar (no plate), arrow + text, hairlines above/below by caller
    bx = x - 16 if bar_x is None else bar_x
    B.rr(c, bx, y, 3.0, h, 0, fill=CA(ACC))
    cy = y + h / 2
    g22(c, "ic_arrow_right", x + 11, cy, 22, CA(ACC), halo=False)
    B.text(c, x + 34, cy, "Подключиться к камере", 17.0, TXT, "med", "lm")
    B.text(c, x + w, cy, "Wi-Fi → камера", 11.5, DIMTXT, "reg", "rm")
    return y + h


def s_secondary_row(c, x, y, w, h=56.0):
    cy = y + h / 2
    g22(c, "ic_wifi", x + 9, cy, 18, W8, halo=False)
    B.text(c, x + 28, cy, "Настройки Wi-Fi", 14.0, (232, 237, 244, 250), "med", "lm")
    xr = x + w / 2 + 10
    g22(c, "ic_share", xr + 9, cy, 18, W8, halo=False)
    B.text(c, xr + 28, cy, "Поделиться журналом", 14.0, (232, 237, 244, 250), "med", "lm")
    return y + h


def s_steps(c, x, y, w, bodies, row_pad=10.0, lh=16.8):
    B.text(c, x, y + 8, "ПОДКЛЮЧЕНИЕ ЗА 3 ШАГА", 10.5, DIMTXT, "med", "lm", tracking=0.12)
    y0 = y + 22
    hline(c, x, x + w, y0)
    yy = y0
    tw_ = w - 28
    for i in range(3):
        bl = wrap(c, bodies[i], 12.5, "reg", tw_)
        tc = yy + row_pad + 9
        B.text(c, x + 1, tc, str(i + 1), 14.0, CA(ACC_TXT), "med", "lm")
        B.text(c, x + 28, tc, STEP_TITLES[i], 14.5, TXT, "med", "lm")
        b = para(c, x + 28, yy + row_pad + 21, bl, 12.5, MUTED, "reg", lh)
        yy = b + row_pad - 2
        if i < 2:
            hline(c, x, x + w, yy, HAIR_SOFT)
    return yy


def s_warning(c, x, y, w, body, lh=16.8):
    g22(c, "ic_alert", x + 9, y + 10, 18, CA(AMBER), halo=False)
    B.text(c, x + 27, y + 10, "Это не HDMI-монитор", 13.5, TXT, "med", "lm")
    bl = wrap(c, body, 12.5, "reg", w - 27)
    b = para(c, x + 27, y + 24, bl, 12.5, MUTED, "reg", lh)
    return b


def s_journal(c, x, y, w, box_h, n_lines=4):
    cy = y + 11
    g22(c, "ic_log", x + 9, cy, 18, W8, halo=False)
    B.text(c, x + 27, cy, "ЖУРНАЛ", 12.5, TXT, "med", "lm", tracking=0.12)
    cap = "последние строки"
    B.text(c, x + 27 + B.tw(c, "ЖУРНАЛ", 12.5, "med", 0.12) + 9, cy + 0.5, cap, 11.5, DIMTXT, "reg", "lm")
    lbl = "ОТКРЫТЬ"
    wl = B.tw(c, lbl, 12.5, "med", 0.06)
    B.text(c, x + w - 16, cy, lbl, 12.5, CA(ACC_TXT), "med", "rm", tracking=0.06)
    g22(c, "ic_chevron", x + w - 7.5, cy + 0.5, 13, CA(ACC_TXT), halo=False)
    ay = y + 26
    B.rr(c, x - 16, ay, w + 32, box_h, 0, fill="#06080A")
    hline(c, x - 16, x + w + 16, ay, HAIR_SOFT)
    hline(c, x - 16, x + w + 16, ay + box_h, HAIR_SOFT)
    lines = V.LOG22[-n_lines:]
    ty = ay + 9
    for ln in lines:
        col = (188, 199, 213, 235)
        if "lv stats" in ln or ln.strip().startswith("jpeg=") or "movie" in ln or "rec" in ln:
            col = (140, 205, 215, 235)
        B.text(c, x + 2, ty, ln, 10.5, col, "mono", "la")
        ty += 15.0
    return ay + box_h


def compose_start_portrait():
    c = B.Canvas(W_P, H_P, 720, 1560, ss=2, bg=BG)
    V.B.ellipse(c, 240, 15, 11, fill=(0, 0, 0, 255), outline=(28, 35, 45, 255), ow=1.6)
    x, w = 16.0, 448.0
    yb = s_header(c, x, 38, w)
    hline(c, x, x + w, 74)
    # hero
    B.text(c, x, 88, "Live View с Fujifilm X-A5", 28.0, TXT, "black", "la")
    B.text(c, x, 118, "на телефоне", 28.0, TXT, "black", "la")
    sub = wrap(c, "Накамерный монитор по Wi-Fi: кадр, помощники экспозиции, спуск и запись. Без HDMI-карты и перепрошивки.", 14.0, "reg", w)
    y = para(c, x, 152, sub, 14.0, MUTED, "reg", 19.0)
    y += 11
    hline(c, x, x + w, y)
    # wifi block
    y = s_wifi_block(c, x, y, w)
    y += 11
    hline(c, x, x + w, y)
    y = s_connect_row(c, x, y, w, h=64.0)
    hline(c, x, x + w, y)
    y = s_secondary_row(c, x, y, w, h=56.0)
    hline(c, x, x + w, y)
    # steps
    y += 12
    y = s_steps(c, x, y, w, STEP_P, row_pad=8.5)
    # warning
    y += 12
    y = s_warning(c, x, y, w, WARN_P)
    y += 10
    hline(c, x, x + w, y)
    # journal
    y += 12
    y = s_journal(c, x, y, w, 68.0, n_lines=4)
    y += 12
    # footer
    fl = wrap(c, FOOTER, 11.5, "reg", w)
    y = para(c, x, y, fl, 11.5, DIMTXT, "reg", 15.4)
    print("  start portrait bottom =", round(y, 1))
    return c


def compose_start_landscape():
    c = B.Canvas(W_L, H_L, 1920, 864, ss=2, bg=BG)
    V.B.ellipse(c, 11, 239, 11, fill=(0, 0, 0, 255), outline=(28, 35, 45, 255), ow=1.6)
    # left column
    x, w = 46.0, 468.0
    s_header(c, x, 14, w)
    hline(c, x, x + w, 50)
    B.text(c, x, 58, "Live View с Fujifilm X-A5", 26.0, TXT, "black", "la")
    B.text(c, x, 88, "на телефоне", 26.0, TXT, "black", "la")
    sub = wrap(c, "Накамерный монитор по Wi-Fi: кадр, помощники экспозиции, спуск и запись. Без HDMI-карты и перепрошивки.", 14.0, "reg", w)
    y = para(c, x, 123, sub, 14.0, MUTED, "reg", 19.0)
    y += 10
    hline(c, x, x + w, y)
    y = s_wifi_block(c, x, y, w)
    y += 10
    hline(c, x, x + w, y)
    y = s_connect_row(c, x, y, w, h=60.0)
    hline(c, x, x + w, y)
    y = s_secondary_row(c, x, y, w, h=54.0)
    hline(c, x, x + w, y)
    print("  start landscape left bottom =", round(y, 1))
    # right column
    xr, wr = 540.0, 498.0
    yr = 14.0
    yr = s_steps(c, xr, yr, wr, STEP_L, row_pad=8.0, lh=16.6)
    yr += 12
    yr = s_warning(c, xr, yr, wr, WARN_L, lh=16.6)
    yr += 10
    hline(c, xr, xr + wr, yr)
    yr += 12
    yr = s_journal(c, xr, yr, wr, 61.0, n_lines=3)
    print("  start landscape right bottom =", round(yr, 1))
    return c
