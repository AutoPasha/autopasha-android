# АвтоПаша для Android

Исходный код приложения «АвтоПаша»: окно кабинета autopasha.ru, виджеты, уведомления
и текст голосового прямо во время записи (распознаёт сам телефон).

Лицензия — GPL-3.0-or-later (`android/LICENSE`). Распознавание —
[tinyasr](https://github.com/dkaraush/tinyasr), копия использованной ревизии в `third_party/tinyasr`.
Название и образ «Паши» — не часть лицензии.

## Сборка

JDK 17 и Android SDK 36: `cd android && ./gradlew assembleDebug`.

Библиотека распознавания уже лежит собранной в `android/app/src/main/jniLibs`. Пересобрать:
`TINYASR_SRC="$PWD/third_party/tinyasr" ANDROID_NDK_HOME=<путь к NDK> android/asr/build.sh`.
