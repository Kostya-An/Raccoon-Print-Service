# Contributing / Участие в разработке

Спасибо за интерес к Raccoon Print Service! Проект небольшой и намеренно не имеет внешних зависимостей.

## Сборка

Требования: Windows, Android SDK (`platforms/android-30`, `build-tools/30.0.3`), JDK 8.

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

APK появится в корне проекта: `RaccoonPrintService.apk`.

## Правила кода

- Java 7-стиль: **без лямбд и method references**, без AndroidX/Kotlin — так проект собирается голыми `aapt` + `javac 8` + `d8` из build-tools 30.
- `minSdk 21`, `targetSdk 30`; новые API оборачивайте проверкой `Build.VERSION.SDK_INT`.
- Никаких сторонних библиотек и сетевых запросов, кроме выбранного пользователем принтера.
- Сетевые операции — только в фоновых потоках; вызовы `PrintJob`/`PrintDocument` — только на главном потоке (см. `PrintJobProcessor.onMain`).
- Комментарии и пользовательские строки — на русском (можно с английскими техническими терминами).
- Не коммитьте `build/`, APK, keystore, `local.properties` и личные заметки — они уже в `.gitignore`.

## Как проверить изменение на реальном принтере

1. Соберите APK и установите на телефон.
2. Откройте приложение → «Поиск принтеров в сети» (или впишите адрес вручную).
3. «Проверить связь» — убедитесь, что модель и формат (`PDF`, `Apple Raster`, `PWG Raster`) определились.
4. «Тестовая печать», затем печать PDF и картинки из системного меню.
5. В Pull Request укажите модель принтера, прошивку/производителя и результат.

## Pull Request

- Один PR — одна логическая задача.
- Обновляйте `CHANGELOG.md` (раздел `Unreleased`) и при необходимости `README.md` / `DEVELOPMENT.md`.
- Приложите логи `adb logcat -s RaccoonPrint RaccoonDiscovery RaccoonMdns RaccoonSettings`, если что-то не работает.

## Локальные файлы

Личные заметки и секреты не должны попадать в репозиторий. Для этого используйте `.git/info/exclude` (только ваша копия) или шаблоны из `.gitignore` (`LOCAL_*.md`, `*.keystore`, `*.jks`, `.env`).
