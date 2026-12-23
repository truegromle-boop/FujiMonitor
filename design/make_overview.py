# -*- coding: utf-8 -*-
"""Builds design/overview.png - a contact sheet of all v0.2.1 mockups."""
import os
from PIL import Image, ImageDraw, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
FONT = r"C:\Windows\Fonts\seguisb.ttf"
FONT_R = r"C:\Windows\Fonts\segoeui.ttf"

W = 2420
PAD = 40
GAP = 30
COL = 760
BG = (10, 12, 15)
FG = (244, 246, 249)
SUB = (166, 176, 191)
ACC = (255, 106, 61)
CAP = 34


def f(path, px):
    return ImageFont.truetype(path, px)


items = []
canvas_h = 2700
img = Image.new("RGB", (W, canvas_h), BG)
d = ImageDraw.Draw(img)
d.text((PAD, 34), "Fuji Monitor v0.2.1: редизайн UI, концепция «профессиональный монитор без подложек»", font=f(FONT, 40), fill=FG)
d.text((PAD, 86), "Макеты-рендеры из design/render_mockups.py (не скриншоты с устройства). Кадр 640×480 условный, сгенерирован программно.",
       font=f(FONT_R, 24), fill=SUB)
d.rectangle([PAD, 126, PAD + 760, 130], fill=ACC)


def paste_row(names, titles, y, h_img, col_w):
    x = PAD
    for n, t in zip(names, titles):
        p = os.path.join(HERE, n)
        im = Image.open(p).convert("RGB")
        w = int(round(im.width * h_img / im.height))
        if w > col_w:
            w = col_w
            h_img2 = int(round(im.height * w / im.width))
        else:
            h_img2 = h_img
        im = im.resize((w, h_img2), Image.LANCZOS)
        ox = x + (col_w - w) // 2
        img.paste(im, (ox, y))
        d.rectangle([ox - 1, y - 1, ox + w, y + h_img2], outline=(38, 46, 58), width=1)
        d.text((x, y + h_img + 8), t, font=f(FONT, 22), fill=SUB)
        x += col_w + GAP
    return y + h_img + CAP + 40


y = 156
d.text((PAD, y - 4), "ЛАНДШАФТ · 1920×864 (1062×478 dp)", font=f(FONT, 24), fill=ACC)
y += 40
row1 = [("monitor_photo_landscape.png", "Фото: live, сетка 3×3, кадр 3:2, зебра, гистограмма, таймер 5 с"),
        ("monitor_video_recording_landscape.png", "Видео: запись камеры + авто-бэкап, тач-фокус недоступен"),
        ("monitor_countdown_landscape.png", "Фото: обратный отсчёт 3 из 5, рейлы заморожены, «Отмена»")]
row2 = [("monitor_video_idle_landscape.png", "Видео: ожидание, авто-бэкап ВЫКЛ (по умолчанию), «REC ТЕЛ.»"),
        ("monitor_log_landscape.png", "Журнал: единственный вторичный диалог (иконка «ЖУРНАЛ» в шапке)"),
        ("monitor_clean_landscape.png", "Чистый экран: кадр на весь экран, только «СТОП 00:42» при записи")]
h_land = 342
y = paste_row([r[0] for r in row1], [r[1] for r in row1], y, h_land, COL)
y = paste_row([r[0] for r in row2], [r[1] for r in row2], y, h_land, COL)

d.text((PAD, y - 4), "ПОРТРЕТ · 720×1560 (480×1040 dp)  и  стартовый экран в ландшафте", font=f(FONT, 24), fill=ACC)
y += 40
h_port = 700
col_p = 760
port = [("monitor_photo_portrait.png", "Фото (портрет): чипы значений, тумблеры, AF-рамка"),
        ("monitor_video_recording_portrait.png", "Видео (портрет): запись + бэкап, замки на недоступных"),
        ("start_screen_portrait.png", "Старт (портрет): Wi-Fi карточка, шаги, журнал")]
paste_row([p[0] for p in port], [p[1] for p in port], y, h_port, col_p)
y += h_port + CAP + 40
# start landscape + note
im = Image.open(os.path.join(HERE, "start_screen_landscape.png")).convert("RGB")
w = int(round(im.width * 342 / im.height))
im = im.resize((w, 342), Image.LANCZOS)
img.paste(im, (PAD, y))
d.rectangle([PAD - 1, y - 1, PAD + w, y + 342], outline=(38, 46, 58), width=1)
d.text((PAD, y + 350), "Старт (ландшафт): две колонки, 1920×864", font=f(FONT, 22), fill=SUB)
tx = PAD + w + 50
d.text((tx, y + 10), "Что важно в концепции", font=f(FONT, 28), fill=FG)
notes = [
    "• Кадр живёт в отдельном viewport: ландшафт 606×478 dp между рейлами 228 dp,",
    "  портрет 480×384 dp между верхней (136 dp) и нижней (520 dp) зонами.",
    "• Поверх кадра нет ни одной подложки: только сетка, кадр-гид, AF-рамка,",
    "  отсчёт, пикинг и зебра. Статус, гистограмма, запись и кнопки - на рейлах.",
    "• Все функции v0.2.0 доступны напрямую: «Инструменты» как подменю удалены.",
    "• Авто-бэкап по умолчанию ВЫКЛ. Тач-фокус при записи камеры заблокирован",
    "  (плитка/чип с замком и подсказкой, команда 0x9026 не отправляется).",
    "• Чистый экран: рейлы скрываются, viewport = весь экран; «■ СТОП» при записи.",
]
for i, n in enumerate(notes):
    d.text((tx, y + 60 + i * 34), n, font=f(FONT_R, 22), fill=SUB)

# crop to content
bottom = min(canvas_h, y + 342 + CAP + 30)
img = img.crop((0, 0, W, bottom))
img.save(os.path.join(HERE, "overview.png"), optimize=True)
print("overview saved", img.size)
