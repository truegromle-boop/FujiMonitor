# -*- coding: utf-8 -*-
"""Writes the v0.2.2 icon set into design/v0.2.2/icons/ (+ ICONS.md).
Bare 24x24 stroke glyphs, stroke 2, round caps/joins, no button frames or background squares."""
import os

HERE = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(os.path.dirname(HERE), "icons")
OUT = os.path.join(HERE, "icons")
os.makedirs(OUT, exist_ok=True)

HEAD = ('<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24" fill="none" '
        'stroke="#FFFFFF" stroke-width="{sw}" stroke-linecap="round" stroke-linejoin="round">\n')
FOOT = "</svg>\n"

COPY = [
    ("ic_photo", "Вкладка «Фото» (камера)"),
    ("ic_video", "Вкладка «Видео» (камкордер)"),
    ("ic_grid", "Сетка: Выкл / 3×3 / золотое сечение / центр"),
    ("ic_frame", "Кадр-гид (соотношение сторон)"),
    ("ic_peaking", "Пикинг (подсветка резких границ)"),
    ("ic_zebra", "Зебра (полосы на пересветах)"),
    ("ic_histogram", "Гистограмма"),
    ("ic_af", "Тач-фокус"),
    ("ic_reset", "Сброс зума 1×"),
    ("ic_save", "Сохранить кадр"),
    ("ic_log", "Журнал"),
    ("ic_eye_off", "Скрыть интерфейс (чистый экран)"),
    ("ic_exit", "Выход (завершить сеанс)"),
    ("ic_timer", "Таймер фото"),
    ("ic_close", "Отмена отсчёта / закрыть"),
    ("ic_alert", "Предупреждение (ошибка стопа, «не HDMI-монитор»)"),
    ("ic_chevron", "Стрелка «Открыть ›»"),
    ("ic_check_circle", "Проверка подсети, успех"),
    ("ic_error", "Ошибка"),
    ("ic_info", "Информация"),
    ("ic_wifi", "Wi-Fi / Настройки Wi-Fi"),
    ("ic_share", "Поделиться"),
    ("ic_trash", "Очистить журнал"),
    ("ic_lock", "Маленький замок-бейдж «недоступно»"),
    ("ic_batt", "Батарея (уровень рисуется в HUD)"),
    ("ic_logo", "Логотип в шапке старта (акцентный)"),
    ("ic_arrow_right", "Главное действие «Подключиться к камере»"),
    ("ic_phone", "Телефон (справочно)"),
    ("ic_record", "Точка REC"),
    ("ic_stop", "Квадрат СТОП"),
]

NEW = {
    "ic_fit": (2.0, '''  <path d="M4 4 9.2 9.2M9.2 5.8v3.4H5.8M20 20l-5.2-5.2M14.8 18.2v-3.4h3.4"/>
''', "Масштаб «Вписать» (fit, стрелки внутрь): переключаемый режим с чёрными полями; когда включён - иконка оранжевая + точка"),
    "ic_fill": (2.0, '''  <path d="M9.4 9.4 4 4M4 8.2V4h4.2M14.6 14.6 20 20M20 15.8V20h-4.2"/>
''', "Масштаб «Заполнить» (crop, стрелки наружу): режим по умолчанию при 1×, кадр на весь экран; белая иконка без точки"),
    "ic_autobackup": (2.0, '''  <rect x="6.4" y="2.6" width="11.2" height="18.8" rx="2.8"/>
  <path d="M14.3 8.6A3 3 0 1 0 14.2 4.8"/>
  <path d="M10.7 7.6 14.3 8.6 14.2 4.8"/>
  <circle cx="12" cy="18.3" r="1.25" fill="#FFFFFF" stroke="none"/>
''', "Авто-бэкап: телефон + круговая стрелка «авто»"),
    "ic_rec_tel": (2.0, '''  <rect x="4.2" y="4.4" width="10" height="16.6" rx="2.4"/>
  <circle cx="9.2" cy="17.8" r="1.15" fill="#FFFFFF" stroke="none"/>
  <circle cx="18.4" cy="6.8" r="2.7" fill="#FFFFFF" stroke="none"/>
''', "REC ТЕЛ. (ручная запись на телефон): телефон + точка записи"),
    "ic_shutter": (2.2, '''  <circle cx="12" cy="12" r="9"/>
  <circle cx="12" cy="12" r="4.6" fill="#FFFFFF" stroke="none"/>
''', "Спуск фото: кольцо + заполненный круг (белый)"),
    "ic_rec_circle": (2.2, '''  <circle cx="12" cy="12" r="9"/>
  <circle cx="12" cy="12" r="5.4" fill="#FF453A" stroke="none"/>
''', "Запись видео, покой: кольцо + красный круг (#FF453A)"),
    "ic_rec_stop": (2.2, '''  <circle cx="12" cy="12" r="9"/>
  <rect x="7.2" y="7.2" width="9.6" height="9.6" rx="1.6" fill="#FF453A" stroke="none"/>
''', "Запись видео, идёт запись: кольцо + красный квадрат (при ошибке стопа квадрат #FFB224, в «Запуск…/Остановка…» вместо фигуры дуга-спиннер)"),
    "ic_dot": (0.0, '''  <circle cx="12" cy="12" r="4.5" fill="#FFFFFF" stroke="none"/>
''', "Точка-индикатор (таймеры, активное состояние)"),
    "ic_back": (2.0, '''  <path d="M14.6 5.4 8 12l6.6 6.6"/>
''', "Назад (меню журнала) / Остаться (подтверждение выхода)"),
}

copied = []
for name, use in COPY:
    src = os.path.join(SRC, name + ".svg")
    txt = open(src, encoding="utf-8").read()
    body = txt.split(">", 1)[1].rsplit("</svg>", 1)[0]
    sw = "2.2" if 'stroke-width="2.2"' in txt.split("\n")[0] else "2"
    out_name = "ic_hide" if name == "ic_eye_off" else name
    with open(os.path.join(OUT, out_name + ".svg"), "w", encoding="utf-8", newline="\n") as f:
        f.write(HEAD.format(sw=sw) + body + FOOT)
    copied.append((out_name, use))

for name, (sw, body, use) in NEW.items():
    with open(os.path.join(OUT, name + ".svg"), "w", encoding="utf-8", newline="\n") as f:
        f.write(HEAD.format(sw=("%g" % sw)) + body + FOOT)

lines = ["# Иконки Fuji Monitor v0.2.2 (голые глифы)", "",
         "Сетка 24×24, обводка 2 (если не указано иное), `stroke-linecap=round`, `stroke-linejoin=round`. ",
         "Никаких фоновых квадратов, подложек и рамок-кнопок: это только сам глиф. Иконки `ic_frame`, `ic_af`, ",
         "`ic_grid`, `ic_histogram`, `ic_zebra` содержат геометрические «рамки» как часть смысла глифа.", "",
         "В приложении глиф рисуется в слое HUD (`HudView`) поверх кадра с тонким тёмным ореолом: тот же вектор ",
         "чёрным цветом с α ≈ 0.55-0.6 со смещением (0, +1.2 dp) и четырьмя копиями ±0.9 dp по диагоналям/горизонтали ",
         "(итоговая толщина контура ≈ 1.2-1.5 dp), затем основным цветом. На тёмных полях ореол не заметен, на светлом кадре ",
         "обеспечивает читаемость. Для `VectorDrawable` каждый контур переносится как `<path>` со `strokeColor`, ",
         "`strokeWidth`, `strokeLineCap=\"round\"`, `strokeLineJoin=\"round\"`, `fillColor=\"#00000000\"` (для заливок - `fillColor`).", "",
         "| Файл | Назначение |", "|---|---|"]
for name, use in copied:
    lines.append("| `%s.svg` | %s |" % (name, use))
for name, (sw, body, use) in NEW.items():
    lines.append("| `%s.svg` | %s |" % (name, use))
lines += ["", "Размеры глифов в HUD: 26 dp (иконки колонок, вкладки, шапка), 22-24 dp (вторичные/крупные), ",
          "28-30 dp (главные кольцевые кнопки: кольцо Ø 60 dp, внутренняя фигура 23-34 dp), бейджи: точка 6.5 dp, замок 12 dp. "
          "Цвета: белый `#FFFFFF` (α 0.85-0.92) - покой; `#FF6A3D` - активно; `#FF453A` - запись камеры; `#3FD6E8` - телефон/бэкап; ",
          "`#FFB224` - предупреждение/замок/ошибка стопа; `#4ADE80` - успех/подсеть; `#FF6B6B` - пересвет/ошибка.", ""]
with open(os.path.join(OUT, "ICONS.md"), "w", encoding="utf-8", newline="\n") as f:
    f.write("\n".join(lines))
print("icons v0.2.2:", len(copied) + len(NEW), "files")
