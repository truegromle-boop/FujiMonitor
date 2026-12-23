# -*- coding: utf-8 -*-
"""Writes the v0.2.1 icon set (24x24 SVG, stroke-based) into design/icons/ together with ICONS.md."""
import os

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "icons")
os.makedirs(OUT, exist_ok=True)

HEAD = ('<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24" fill="none" '
        'stroke="#FFFFFF" stroke-width="{sw}" stroke-linecap="round" stroke-linejoin="round">\n')
FOOT = "</svg>\n"

# name: (stroke width, body, where used)
ICONS = {
    "ic_photo": (2.0, '''  <rect x="3" y="7" width="18" height="13" rx="2.6"/>
  <path d="M7.3 7 9 4.4h6L16.7 7"/>
  <circle cx="12" cy="13.4" r="3.4"/>
''', "Вкладка «Фото»"),
    "ic_video": (2.0, '''  <rect x="3" y="6.5" width="12.5" height="11" rx="2.6"/>
  <path d="M15.5 10.4 21 7.2v9.6l-5.5-3.2Z"/>
''', "Вкладка «Видео»"),
    "ic_timer": (2.0, '''  <circle cx="12" cy="13.4" r="8.2"/>
  <path d="M9.6 2.8h4.8M12 2.8v2.4M12 13.4V8.8M12 13.4l3.3 1.8M18.6 6.6l1.5-1.5"/>
''', "Кнопка «Таймер» (photo deck)"),
    "ic_shutter": (2.1, '''  <circle cx="12" cy="12" r="8.6"/>
  <circle cx="12" cy="12" r="4" fill="#FFFFFF" stroke="none"/>
''', "Иконка кнопки «СПУСК»"),
    "ic_record": (0.0, '''  <circle cx="12" cy="12" r="5" fill="#FFFFFF" stroke="none"/>
''', "Точка REC: «ЗАПИСЬ», «REC ТЕЛ.», бары КАМЕРА/БЭКАП"),
    "ic_stop": (0.0, '''  <rect x="6.3" y="6.3" width="11.4" height="11.4" rx="2" fill="#FFFFFF" stroke="none"/>
''', "Квадрат СТОП: «СТОП», «СТОП ТЕЛ.», clean-stop"),
    "ic_grid": (2.0, '''  <rect x="4" y="4" width="16" height="16" rx="2.4"/>
  <path d="M9.33 4v16M14.67 4v16M4 9.33h16M4 14.67h16"/>
''', "Плитка «СЕТКА»"),
    "ic_frame": (2.0, '''  <path d="M4 9V5.4L5.4 4H9M15 4h3.6L20 5.4V9M20 15v3.6L18.6 20H15M9 20H5.4L4 18.6V15"/>
''', "Плитка «КАДР» (кадр-гид)"),
    "ic_expand": (2.0, '''  <path d="M14 10 20 4M15 4h5v5M10 14 4 20M9 20H4v-5"/>
''', "Плитка «МАСШТАБ»"),
    "ic_peaking": (2.0, '''  <path d="M12 3.6 14.3 9.7 20.4 12 14.3 14.3 12 20.4 9.7 14.3 3.6 12 9.7 9.7Z"/>
  <circle cx="18.8" cy="5.4" r="1.1" fill="#FFFFFF" stroke="none"/>
''', "Пикинг (плитка и чип)"),
    "ic_zebra": (2.0, '''  <rect x="4" y="4" width="16" height="16" rx="2.6"/>
  <path d="M7.6 16.4 16.4 7.6M5.4 12 12 5.4M12 18.6 18.6 12"/>
''', "Зебра"),
    "ic_histogram": (2.0, '''  <path d="M4.5 20h15"/>
  <rect x="6" y="12.6" width="2.9" height="7.4" rx="1" fill="#FFFFFF" stroke="none"/>
  <rect x="10.5" y="7.6" width="2.9" height="12.4" rx="1" fill="#FFFFFF" stroke="none"/>
  <rect x="15" y="10.6" width="2.9" height="9.4" rx="1" fill="#FFFFFF" stroke="none"/>
''', "Гистограмма"),
    "ic_af": (2.0, '''  <path d="M4 9V5.6L5.6 4H9M15 4h3.4L20 5.6V9M20 15v3.4L18.4 20H15M9 20H5.6L4 18.4V15"/>
  <circle cx="12" cy="12" r="1.8" fill="#FFFFFF" stroke="none"/>
''', "Тач-фокус"),
    "ic_reset": (2.0, '''  <path d="M16.36 18.23A7.6 7.6 0 1 1 17.99 7.32"/>
  <path d="M13.8 6.4 17.9 7 16.9 2.9"/>
''', "Сброс зума"),
    "ic_phone": (2.0, '''  <rect x="6.6" y="2.8" width="10.8" height="18.4" rx="2.8"/>
  <circle cx="12" cy="17.9" r="1.35" fill="#FFFFFF" stroke="none"/>
''', "Авто-бэкап (запись на телефон)"),
    "ic_save": (2.0, '''  <path d="M12 3.8V14M8 10.2 12 14.2 16 10.2M4.6 15.4v3.4l1.2 1.2h12.4l1.2-1.2v-3.4"/>
''', "«СОХРАНИТЬ кадр»"),
    "ic_log": (2.0, '''  <rect x="5" y="3.2" width="14" height="17.6" rx="2.4"/>
  <path d="M8.6 8.2h6.8M8.6 12.2h6.8M8.6 16.2h4.2"/>
''', "Кнопка «ЖУРНАЛ» в шапке рейла"),
    "ic_eye_off": (2.0, '''  <path d="M2.6 12c3 4.8 6.2 6.2 9.4 6.2s6.4-1.4 9.4-6.2c-3-4.8-6.2-6.2-9.4-6.2S5.6 7.2 2.6 12Z"/>
  <circle cx="12" cy="12" r="2.7"/>
  <path d="M4.2 4.2 19.8 19.8"/>
''', "Кнопка «СКРЫТЬ» (чистый экран)"),
    "ic_exit": (2.0, '''  <path d="M9.5 4.2H6.6L5.6 5.2v13.6l1 1h2.9M10.6 12H20M15.8 7.8 20 12l-4.2 4.2"/>
''', "Кнопка «ВЫХОД» (завершить сеанс)"),
    "ic_close": (2.0, '''  <path d="M6.2 6.2 17.8 17.8M17.8 6.2 6.2 17.8"/>
''', "Закрытие диалога «Журнал», кнопка «Отмена»"),
    "ic_chevron": (2.0, '''  <path d="M9.4 5.4 16 12l-6.6 6.6"/>
''', "Строка «Открыть ›», переход «Журнал»"),
    "ic_arrow_right": (2.0, '''  <path d="M4.5 12H19M14.2 7.2 19 12l-4.8 4.8"/>
''', "CTA «Подключиться к камере»"),
    "ic_wifi": (2.0, '''  <circle cx="12" cy="18.2" r="1.5" fill="#FFFFFF" stroke="none"/>
  <path d="M8.52 14.34A5.2 5.2 0 0 1 15.48 14.34"/>
  <path d="M5.18 10.62A10.2 10.2 0 0 1 18.82 10.62"/>
''', "Карточка Wi-Fi, «Настройки Wi-Fi»"),
    "ic_share": (2.0, '''  <circle cx="17.6" cy="5.4" r="2.3" fill="#FFFFFF" stroke="none"/>
  <circle cx="6.4" cy="12" r="2.3" fill="#FFFFFF" stroke="none"/>
  <circle cx="17.6" cy="18.6" r="2.3" fill="#FFFFFF" stroke="none"/>
  <path d="M8.5 10.9 15.5 6.5M8.5 13.1 15.5 17.5"/>
''', "«Поделиться журналом», «Поделиться»"),
    "ic_trash": (2.0, '''  <path d="M4.5 7h15M9.5 7V5.2l.8-.8h3.4l.8.8V7M6.6 7l.9 11.8 1.1.9h6.8l1.1-.9L17.4 7M10.2 10.6v5.8M13.8 10.6v5.8"/>
''', "«Очистить» в журнале"),
    "ic_lock": (2.0, '''  <rect x="5" y="10.6" width="14" height="9.4" rx="2.6"/>
  <path d="M8 10.6V8.2c0-2.6 1.9-4 4-4s4 1.4 4 4v2.4"/>
  <circle cx="12" cy="15.2" r="1.4" fill="#FFFFFF" stroke="none"/>
''', "Недоступные плитки/чипы, замок на вкладках"),
    "ic_alert": (2.0, '''  <path d="M12 3.8 21.4 19.4H2.6Z"/>
  <path d="M12 9.4v4.6"/>
  <circle cx="12" cy="16.8" r="1.25" fill="#FFFFFF" stroke="none"/>
''', "Предупреждения (карточка на старте, ошибка стопа)"),
    "ic_error": (2.0, '''  <circle cx="12" cy="12" r="8.6"/>
  <path d="M12 7.4v5.4"/>
  <circle cx="12" cy="16.4" r="1.3" fill="#FFFFFF" stroke="none"/>
''', "Статус ошибки на стартовом экране"),
    "ic_check_circle": (2.0, '''  <circle cx="12" cy="12" r="8.6"/>
  <path d="M7.9 12.2 10.9 15.2 16.2 9.5"/>
''', "Строка «адрес камеры в подсети», статус успеха"),
    "ic_info": (2.0, '''  <circle cx="12" cy="12" r="8.6"/>
  <path d="M12 11v5.2"/>
  <circle cx="12" cy="7.8" r="1.3" fill="#FFFFFF" stroke="none"/>
''', "Информационные статусы"),
    "ic_batt": (2.0, '''  <rect x="2.5" y="7.5" width="16" height="9" rx="2.8"/>
  <path d="M21 10.4v3.2"/>
  <rect x="4.8" y="9.4" width="12" height="5.2" rx="1" fill="#FFFFFF" stroke="none"/>
''', "Индикатор батареи (уровень рисуется в HistogramView/StatusView; в SVG показан полный)"),
    "ic_logo": (2.3, '''  <path d="M5 10.5V6.8L6.8 5h3.7M13.5 5h3.7L19 6.8v3.7M19 13.5v3.7L17.2 19h-3.7M10.5 19H6.8L5 17.2v-3.7"/>
  <circle cx="12" cy="12" r="2.5" fill="#FFFFFF" stroke="none"/>
''', "Логотип в шапке стартового экрана (белый на ACCENT_DEEP)"),
}

for name, (sw, body, _) in ICONS.items():
    svg = HEAD.format(sw=("%g" % sw if sw > 0 else "2")) + body + FOOT
    with open(os.path.join(OUT, name + ".svg"), "w", encoding="utf-8", newline="\n") as f:
        f.write(svg)

# ICONS.md
lines = ["# Иконки Fuji Monitor v0.2.1", "",
         "Сетка 24×24, обводка 2 (кроме отмеченных), `stroke-linecap=round`, `stroke-linejoin=round`, заливка только у ",
         "точек/квадратов/столбиков (`fill`). Цвет задаётся в приложении (tint / `strokeColor`): белый, ACCENT, WARN, ",
         "SUCCESS, BACKUP, приглушённый. Для VectorDrawable каждый элемент переносится как `<path>` с ",
         "`android:strokeColor`, `android:strokeWidth`, `android:strokeLineCap=\"round\"`, `android:strokeLineJoin=\"round\"`, ",
         "`android:fillColor=\"#00000000\"` (для заливок - `android:fillColor`), `android:pathData` из SVG.", "",
         "| Файл | Где используется |", "|---|---|"]
for name, (sw, body, use) in ICONS.items():
    lines.append("| `%s.svg` | %s |" % (name, use))
lines += ["", "Не переносятся в иконки (рисуются кодом на Canvas): AF-рамка, сетка, кадр-гид, обратный отсчёт, вспышка, ",
          "столбики гистограммы, уровень батареи, LED-точки и замок-бейдж (берётся из `ic_lock.svg`).", ""]
with open(os.path.join(OUT, "ICONS.md"), "w", encoding="utf-8", newline="\n") as f:
    f.write("\n".join(lines))

print("icons written:", len(ICONS))
