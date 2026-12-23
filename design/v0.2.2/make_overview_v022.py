# -*- coding: utf-8 -*-
"""Builds design/v0.2.2/overview.png (contact sheet) and icons_preview.png."""
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from PIL import Image, ImageDraw, ImageFont
import render_v022 as V

FONT = r"C:\Windows\Fonts\seguisb.ttf"
FONT_R = r"C:\Windows\Fonts\segoeui.ttf"
ACC = (255, 106, 61)
FG = (240, 243, 247)
SUB = (160, 171, 186)
BG = (10, 12, 15)


def f(path, px):
    return ImageFont.truetype(path, px)


# ---------------------------------------------------------------------------
# icons_preview.png
# ---------------------------------------------------------------------------
def build_icons_preview():
    cols, rows = 8, 6
    cw, ch = 132.0, 98.0
    w = cols * cw + 24
    h = rows * ch + 66
    c = V.B.Canvas(w, h, int(w * 2), int(h * 2), ss=2, bg=BG)
    V.B.text(c, 22, 26, "Иконки v0.2.2: голые глифы 24×24 (обводка 2), без подложек и рамок-кнопок", 15.0, FG, "med", "lm")
    items = [
        ("g", "ic_photo"), ("g", "ic_video"), ("g", "ic_grid"), ("g", "ic_frame"), ("g", "ic_fit"), ("g", "ic_fill"),
        ("g", "ic_af"), ("g", "ic_peaking"),
        ("g", "ic_zebra"), ("g", "ic_histogram"), ("g", "ic_reset"), ("g", "ic_autobackup"), ("g", "ic_rec_tel"),
        ("g", "ic_save"), ("g", "ic_timer"), ("g", "ic_log"),
        ("g", "ic_eye_off"), ("g", "ic_exit"), ("g", "ic_lock"), ("g", "ic_alert"), ("g", "ic_close"), ("g", "ic_back"),
        ("g", "ic_chevron"), ("g", "ic_wifi"),
        ("g", "ic_share"), ("g", "ic_trash"), ("g", "ic_check_circle"), ("g", "ic_error"), ("g", "ic_info"),
        ("g", "ic_record"), ("g", "ic_stop"), ("g", "ic_batt"),
        ("g", "ic_logo"), ("g", "ic_arrow_right"), ("g", "ic_phone"), ("p", "photo"), ("p", "idle"), ("p", "rec"),
        ("p", "warn"), ("p", "inflight"), ("p", "disabled"),
        ("g", "ic_af"), ("g", "ic_autobackup"), ("g", "ic_rec_tel"), ("g", "ic_grid"), ("g", "ic_timer"),
        ("g", "ic_save"), ("g", "ic_exit"),
    ]
    labels = {"ic_eye_off": "ic_hide", "p_photo": "shutter", "p_idle": "rec idle", "p_rec": "rec active",
              "p_warn": "rec warn", "p_inflight": "rec busy", "p_disabled": "rec off"}
    for i, (kind, name) in enumerate(items[:cols * rows]):
        r, col = divmod(i, cols)
        cx = 22 + col * cw + cw / 2
        cy = 74 + r * ch + 30
        if kind == "g":
            V.g22(c, name, cx, cy, 36, V.W9, halo=False)
            lab = labels.get(name, name)
        else:
            if name == "photo":
                V.primary_photo(c, cx, cy)
            else:
                V.primary_video(c, cx, cy, state=name)
            lab = labels.get("p_" + name, name)
        V.B.text(c, cx, cy + 36, lab, 9.0, SUB, "mono" if kind == "g" else "med", "mm")
    c.finish().save(os.path.join(HERE, "icons_preview.png"), optimize=True)
    print("saved icons_preview.png")


# ---------------------------------------------------------------------------
# overview.png
# ---------------------------------------------------------------------------
def build_overview():
    W = 2420
    PAD, GAP, COL = 40, 30, 760
    CAP = 34
    img = Image.new("RGB", (W, 3400), BG)
    d = ImageDraw.Draw(img)
    d.text((PAD, 30), "Fuji Monitor v0.2.2: «как настоящая камера» - голые иконки поверх кадра на весь экран", font=f(FONT, 40), fill=FG)
    d.text((PAD, 84), "Live View edge-to-edge: 1× = «Заполнить» (кроп на весь экран), «Вписать» переключается иконкой ic_fit. Ни плиток, ни чипов, ни карточек, ни плашек, ни рейлов.",
           font=f(FONT_R, 22), fill=SUB)
    d.text((PAD, 112), "Состояние - цветом/точкой/замком, значения - коротким OSD. Рендеры спецификации, не скриншоты с устройства; кадр 640×480 условный.",
           font=f(FONT_R, 22), fill=SUB)
    d.rectangle([PAD, 146, PAD + 760, 150], fill=ACC)

    def wrap_px(text, font, maxw):
        lines, cur = [], ""
        for wd in text.split(" "):
            t = wd if not cur else cur + " " + wd
            if font.getlength(t) <= maxw or not cur:
                cur = t
            else:
                lines.append(cur)
                cur = wd
        if cur:
            lines.append(cur)
        return lines

    def row(names, y, h_img):
        x = PAD
        fc = f(FONT, 20)
        props = []
        max_lines = 1
        for n, title in names:
            im = Image.open(os.path.join(HERE, n)).convert("RGB")
            w = int(round(im.width * h_img / im.height))
            im = im.resize((w, h_img), Image.LANCZOS)
            lines = wrap_px(title, fc, COL - 4)
            max_lines = max(max_lines, len(lines))
            props.append((im, w, lines))
        for (im, w, lines) in props:
            ox = x + (COL - w) // 2
            img.paste(im, (ox, y))
            d.rectangle([ox - 1, y - 1, ox + w, y + h_img], outline=(36, 44, 56), width=1)
            for i, ln in enumerate(lines):
                d.text((x, y + h_img + 8 + i * 25), ln, font=fc, fill=SUB)
            x += COL + GAP
        return y + h_img + 8 + max_lines * 25 + 22

    y = 170
    d.text((PAD, y), "ЛАНДШАФТ · 1920×864 px (1062×478 dp) · Live View на весь холст, иконки и статус поверх кадра", font=f(FONT, 23), fill=ACC)
    y += 38
    y = row([("monitor_photo_landscape.png", "Фото, покой: кадр 1× на весь экран (кроп), минимум статуса, AF активен, авто-бэкап ВЫКЛ"),
             ("monitor_photo_assist_landscape.png", "Фото: сетка 3×3, зебра, гистограмма, AF-рамка, таймер 5с, OSD «СЕТКА 3×3» - всё поверх кадра"),
             ("monitor_photo_fit_landscape.png", "Фото, режим «Вписать» (переключается иконкой): чёрные поля, кадр-гид 3:2, OSD «МАСШТАБ ВПИСАТЬ»")], y, 342)
    y = row([("monitor_video_idle_landscape.png", "Видео, ожидание: кадр на весь экран, кольцо + красный круг, REC ТЕЛ. в покое"),
             ("monitor_video_recording_landscape.png", "Видео: запись + бэкап на весь экран; AF приглушён с замком, OSD «ТАЧ-ФОКУС НЕДОСТУПЕН В ЗАПИСИ»"),
             ("monitor_countdown_landscape.png", "Фото, отсчёт 3 из 5: иконки приглушены, отмена голым «× ОТМЕНА»")], y, 342)
    y = row([("monitor_clean_landscape.png", "Чистый экран: только кадр (кроп) и мелкие таймеры «● 00:42» / «● БЭКАП 00:42»"),
             ("monitor_log_landscape.png", "Журнал: полноэкранное меню камеры, строки-действия без кнопок"),
             ("monitor_exit_landscape.png", "Подтверждение выхода: тёмная панель, две строки-действия")], y, 342)

    # row 4: start landscape + rules text block
    im = Image.open(os.path.join(HERE, "start_screen_landscape.png")).convert("RGB")
    im = im.resize((COL, int(round(COL * 864 / 1920))), Image.LANCZOS)
    img.paste(im, (PAD, y))
    d.rectangle([PAD - 1, y - 1, PAD + COL, y + im.height], outline=(36, 44, 56), width=1)
    d.text((PAD, y + im.height + 8), "Старт (ландшафт): две колонки, тонкие линии, строки, без карточек", font=f(FONT, 20), fill=SUB)
    tx = PAD + COL + GAP + 10
    notes = [
        "Ключевые правила v0.2.2:",
        "• Live View занимает весь экран edge-to-edge (immersive, под вырезом); вокруг кадра ничего не резервируется.",
        "• По умолчанию 1× = «Заполнить» (кроп 4:3 по большей стороне экрана, на всю площадь). «Вписать» - переключаемый",
        "  режим: иконка ic_fit становится оранжевой с точкой, появляются чёрные поля; чёрные поля допустимы только в нём.",
        "• В мониторе нет ни одной подложки: только глифы с тонким тёмным ореолом, цифры и текст с тенью.",
        "• Состояние: белый - покой, оранжевый #FF6A3D + точка - активно, красный #FF453A - запись камеры,",
        "  бирюзовый #3FD6E8 - телефон/бэкап, янтарный #FFB224 - предупреждение/замок, приглушённый + замок - недоступно.",
        "• Значения не в чипах: при переключении OSD на 1,6 с («СЕТКА 3×3», «КАДР 16:9», «ТАЙМЕР 5 с»); постоянно - только «5с» и «2.5x».",
        "• Все функции доступны одним касанием; «Инструменты» и меню ассистентов удалены; журнал - иконкой в шапке.",
        "• Авто-бэкап по умолчанию ВЫКЛ; в записи недоступен (замок). Тач-фокус в записи камеры приглушён + замок,",
        "  тап по кадру не шлёт 0x9026, OSD «ТАЧ-ФОКУС НЕДОСТУПЕН В ЗАПИСИ» не чаще раза в 3 с.",
        "• Главные кнопки: спуск - белое кольцо с точкой, запись - кольцо с красным кругом (в записи красный квадрат).",
        "• Гистограмма - без плашки, в левом нижнем углу кадра (в ландшафте правее колонки иконок): x 96..272, y 406..462.",
    ]
    for i, ln in enumerate(notes):
        d.text((tx, y + 6 + i * 30), ln, font=f(FONT if i == 0 else FONT_R, 22), fill=FG if i == 0 else SUB)
    y += max(im.height + CAP + 32, len(notes) * 30 + 40)

    d.text((PAD, y), "ПОРТРЕТ · 720×1560 px (480×1040 dp; на устройстве 478×1062 dp, привязка к краям) · Live View на весь холст", font=f(FONT, 23), fill=ACC)
    y += 38
    h_port = 690
    row([("monitor_photo_portrait.png", "Фото (портрет): кадр 1× на весь экран; колонка ассистентов слева, AF-рамка, гистограмма"),
         ("monitor_video_recording_portrait.png", "Видео (портрет): запись + бэкап на весь экран; OSD о недоступном тач-фокусе"),
         ("start_screen_portrait.png", "Старт (портрет): Wi-Fi, шаги, предупреждение, журнал - без карточек")], y, h_port)
    y += h_port + CAP + 40
    img = img.crop((0, 0, W, y))
    img.save(os.path.join(HERE, "overview.png"), optimize=True)
    print("saved overview.png", img.size)


if __name__ == "__main__":
    build_icons_preview()
    build_overview()
