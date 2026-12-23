# Разбор официального FUJIFILM Camera Remote (APK от пользователя)

Дата: 2026-12-19. Файл: `com.fujifilm_dsc.app.remoteshooter-48.apk`, 18 524 661 байт, SHA-256 `6BAF3448100331F9E2083B9B1A5CCD75DB79635E076AC5AB9792CA5AFEE9944C`. `versionName=4.10.2(Build:4.10.2.0)`, `versionCode=48`, подпись FUJIFILM (`CN=app.fujifilm-dsc.com, O=FUJIFILM Corporation`). Разбор статический: APK не запускался, трафик не снимался, код Fuji Monitor не менялся.

## Состав

- `classes.dex`, `classes2.dex`.
- Нативные библиотеки: `lib/arm64-v8a/libFFIR.so` (SDK управления камерой, JNI-класс `com.fujifilm_dsc.app.photo_receiver.ControlFFIR`), `lib/arm64-v8a/libFTLPTPIP.so` (транспорт PTP/IP). Есть также `armeabi`.
- `assets/json/CAMERA_INFO.json`: X-A5 присутствует, `SupportRemoteFunc=true`, `SupportRemotePhotoViewerFunc`/`SupportPhotoReceiverFunc=true`, `SupportRemoteFWUPFunc=false`, `SupportRemoteReleaseFunc=false`.
- В `libFFIR.so` экспортируются JNI-обёртки `InitiateMovieCapture`, `TerminateMovieCapture`, `LockS1Lock`, `UnlockS1Lock`, `StepShutterspeed`, `StepFnumber`, `StepExposureBias`, `SetDevicePropValue`/`GetDevicePropValueInt` и др. Отдельной функции фокуса для записи видео в экспорте нет.

## Как официальное приложение делает тач-фокус

Класс `com.fujifilm_dsc.app.remoteshooter.FinderView` (SurfaceView предпросмотра) реализует `onTouch`:

1. В начале `onTouch` вызывается `isExecS1Lock()`. Если он вернул `false`, метод сразу возвращает `0`, никакая команда не отправляется.
2. `isExecS1Lock()` возвращает `false`, если:
   - `isS1Lock == false`;
   - `mAspHeight == 0` или `mAspWidth == 0` (не пришло событие S1);
   - **`isMovie == true`** (режим видеосъёмки MOVE);
   - `isExecS1Lock == false` (фокус отключён в текущем состоянии UI).
3. Если тач разрешён, `execS1Lock(PointF)` проверяет точку внутри `mValidateRect`, переводит её в номер ячейки сетки `x`, `y` по `mSplitWidth`/`mSplitHeight` (для X-A5 13x7) и отправляет `RemoteAPICall(METHOD.LOCK_S1, param)`.
4. `RemoteAPICall.doInBackground` вызывает `ControlFFIR.LockS1Lock(long)`, затем `Java_SDK_LockS1Lock`, затем `SDK_LockS1Lock` и `CPTPCommand::LockS1Lock`.
5. В `libFTLPTPIP.so` функция `FTL_PTP_LockS1Lock` вызывает `MngPTP::ExecPTPOperation` с опкодом `0x9026` (`w1 = -0x6fda`) и одним параметром (count=1). `FTL_PTP_UnlockS1Lock` вызывает `ExecPTPOperation` с опкодом `0x9027` (`-0x6fd9`) без параметров. Это те же `LockS1Lock`/`UnlockS1Lock` (SetFocusPoint/ResetFocusPoint), что и наши `0x9026/0x9027`.

Упаковка параметра `0x9026` в `FinderView.execS1Lock`: собирается hex-строка из `mAspWidth`, `mAspHeight`, `x`, `y` и парсится как int, то есть

`param = (mAspWidth << 24) | (mAspHeight << 16) | (x << 8) | y`.

`mAspWidth`/`mAspHeight` и `mSplitWidth`/`mSplitHeight` декодируются из значения события `EVENT_LOCK_S1` в `FinderView.setS1Value(int value, int maxValue)`: старшие байты это соотношение сторон (например 0x10, 0x09 для 16:9), младшие это размер сетки (13, 7). Для X-A5 в логе v0.2.2 `D17C=0x10090404` после тапа (x=4,y=4) имеет старшие байты 0x10, 0x09 и младшие 4,4, что совпадает с этой упаковкой. Наш `focusPoint` сейчас отправляет фиксированные старшие байты `0x03,0x02` (как hkr для X-T100); камера X-A5 принимает их и меняет x/y, но для полного соответствия официальному приложению в v0.3.0 стоит брать `mAspWidth/mAspHeight` из события или из `D17C`.

## Главный вывод по фокусу в видео

`CameraControlActivity` ставит `FinderView.isMovie=true` в режиме `SlideSwitch.SHOOTING_MODE.MOVE` (видеорежим, `ControlFFIR.isRemoteMovie=true`), и `false` в STILL. Активная запись это отдельный флаг `isMovieShooting`. При `isMovie=true` `FinderView.onTouch` не вызывает `execS1Lock`, поэтому официальное приложение Camera Remote 4.10.2 **не отправляет `0x9026` в видеорежиме, включая активную запись**. Оно использует `LockS1Lock` только в фоторежиме (S1 lock, аналог полунажатия затвора).

Других JNI-функций фокуса в `libFFIR.so` нет; единственный путь к `0x9026` в DEX идёт через `FinderView.execS1Lock`, а вход в него закрыт условием `isMovie`. В меню настроек официальное приложение меняет свойства через `GetDevicePropDescAll`/`SetDevicePropValue`, отдельного свойства точки фокуса там нет.

## Что это значит для планов

- Искать «секретную» команду тач-фокуса в официальном приложении для REC не имеет смысла: её там нет, официальное приложение само отключает тач-фокус в видеорежиме. Это согласуется с поведением X-A5: `0x9026` вне записи работает, в REC камера не отвечает и вешает PTP.
- Рабочие варианты для видео остаются прежними: предфокус тапом до REC, на камере `MOVIE SET-UP > AF MODE = AREA` и `FOCUS MODE = AF-C`; проверить ручной фокус/кольцо объектива в remote-режиме; при желании отдельно исследовать прошивку камеры (рискованно, без публичной CFW для X-A5).
- Полезные находки для v0.3.0: официальное приложение получает полный список свойств через `GetDevicePropDescAll` и меняет их через `SetDevicePropValue`, то есть выбранный нами путь `0x902B` + `0x1016` совпадает с официальным. Также можно улучшить упаковку точки фокуса, используя реальные байты соотношения сторон из `D17C`/события.
