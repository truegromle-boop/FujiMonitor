# Иконки Fuji Monitor v0.2.1

Сетка 24×24, обводка 2 (кроме отмеченных), `stroke-linecap=round`, `stroke-linejoin=round`, заливка только у 
точек/квадратов/столбиков (`fill`). Цвет задаётся в приложении (tint / `strokeColor`): белый, ACCENT, WARN, 
SUCCESS, BACKUP, приглушённый. Для VectorDrawable каждый элемент переносится как `<path>` с 
`android:strokeColor`, `android:strokeWidth`, `android:strokeLineCap="round"`, `android:strokeLineJoin="round"`, 
`android:fillColor="#00000000"` (для заливок - `android:fillColor`), `android:pathData` из SVG.

| Файл | Где используется |
|---|---|
| `ic_photo.svg` | Вкладка «Фото» |
| `ic_video.svg` | Вкладка «Видео» |
| `ic_timer.svg` | Кнопка «Таймер» (photo deck) |
| `ic_shutter.svg` | Иконка кнопки «СПУСК» |
| `ic_record.svg` | Точка REC: «ЗАПИСЬ», «REC ТЕЛ.», бары КАМЕРА/БЭКАП |
| `ic_stop.svg` | Квадрат СТОП: «СТОП», «СТОП ТЕЛ.», clean-stop |
| `ic_grid.svg` | Плитка «СЕТКА» |
| `ic_frame.svg` | Плитка «КАДР» (кадр-гид) |
| `ic_expand.svg` | Плитка «МАСШТАБ» |
| `ic_peaking.svg` | Пикинг (плитка и чип) |
| `ic_zebra.svg` | Зебра |
| `ic_histogram.svg` | Гистограмма |
| `ic_af.svg` | Тач-фокус |
| `ic_reset.svg` | Сброс зума |
| `ic_phone.svg` | Авто-бэкап (запись на телефон) |
| `ic_save.svg` | «СОХРАНИТЬ кадр» |
| `ic_log.svg` | Кнопка «ЖУРНАЛ» в шапке рейла |
| `ic_eye_off.svg` | Кнопка «СКРЫТЬ» (чистый экран) |
| `ic_exit.svg` | Кнопка «ВЫХОД» (завершить сеанс) |
| `ic_close.svg` | Закрытие диалога «Журнал», кнопка «Отмена» |
| `ic_chevron.svg` | Строка «Открыть ›», переход «Журнал» |
| `ic_arrow_right.svg` | CTA «Подключиться к камере» |
| `ic_wifi.svg` | Карточка Wi-Fi, «Настройки Wi-Fi» |
| `ic_share.svg` | «Поделиться журналом», «Поделиться» |
| `ic_trash.svg` | «Очистить» в журнале |
| `ic_lock.svg` | Недоступные плитки/чипы, замок на вкладках |
| `ic_alert.svg` | Предупреждения (карточка на старте, ошибка стопа) |
| `ic_error.svg` | Статус ошибки на стартовом экране |
| `ic_check_circle.svg` | Строка «адрес камеры в подсети», статус успеха |
| `ic_info.svg` | Информационные статусы |
| `ic_batt.svg` | Индикатор батареи (уровень рисуется в HistogramView/StatusView; в SVG показан полный) |
| `ic_logo.svg` | Логотип в шапке стартового экрана (белый на ACCENT_DEEP) |

Не переносятся в иконки (рисуются кодом на Canvas): AF-рамка, сетка, кадр-гид, обратный отсчёт, вспышка, 
столбики гистограммы, уровень батареи, LED-точки и замок-бейдж (берётся из `ic_lock.svg`).
