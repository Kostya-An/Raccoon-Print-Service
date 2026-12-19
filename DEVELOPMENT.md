# Raccoon Print Service — руководство разработчика

Техническое описание, сборка и выпуск релизов. Инструкция для пользователей — в [README.md](README.md).

## Сборка из исходников

Нужны Android SDK (`platforms/android-30`, `build-tools/30.0.3`) и JDK 8: `javac`/`keytool` из JDK 8 обязательны, потому что `d8` из build-tools 30 не переваривает анонимные классы от `javac` 17/21.

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

Скрипт делает всё вручную, без Gradle: `aapt` (ресурсы и `R.java`) → `javac -source 8 -target 8` → `d8` → `aapt add classes.dex` → `zipalign` → `apksigner sign`. Результат — `RaccoonPrintService.apk` в корне проекта.

`build.ps1` ищет SDK в `ANDROID_SDK_ROOT`, `ANDROID_HOME`, `%LOCALAPPDATA%\Android\Sdk`, `C:\Android\android-sdk` и выводит список проверенных путей, если нужный пакет не найден. JDK 8 берётся из `JAVA_HOME`, если он указывает на JDK 8, иначе из `C:\Program Files\Java\jdk1.8*`. Для `javac`, `java`, `jar` и `keytool` используются исполняемые файлы найденного JDK 8.

### CI

- `.github/workflows/build.yml` — собирает APK на каждый push/PR и загружает артефакт. Права `contents: read`, actions закреплены по SHA.
- `.github/workflows/release.yml` — по тегу `v*` проверяет наличие signing secrets, собирает APK с постоянным release-keystore и создаёт GitHub Release.

В обоих workflow установка Android-пакетов идёт в таком порядке: JDK 17 для `sdkmanager` (`sdkmanager` требует Java 17+) → `android-actions/setup-android` v4.0.4 → установка `platforms;android-30` и `build-tools;30.0.3` → JDK 8 для сборки.

### Локальная подпись

По умолчанию используется `raccoon-debug.keystore` (генерируется автоматически, в git не попадает). Для собственной подписи задайте переменные окружения перед запуском `build.ps1`:

```powershell
$env:RACCOON_KEYSTORE = "C:\keys\raccoon-release.jks"
$env:RACCOON_KEY_ALIAS = "raccoon"
$env:RACCOON_KEYSTORE_PASS = "..."
$env:RACCOON_KEY_PASS = "..."
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

## Подпись release-сборки

Для GitHub Releases workflow `.github/workflows/release.yml` **обязательно требует** постоянный release-keystore в secrets. Без них сборка релиза останавливается до компиляции, потому что сгенерированный на раннере ключ каждый раз новый и APK не установился бы поверх предыдущего релиза (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`).

Создайте keystore один раз (файл `raccoon-release.jks` игнорируется git):

```powershell
keytool -genkeypair -keystore raccoon-release.jks -storetype PKCS12 -alias raccoon `
  -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Raccoon Print Service, O=Raccoon, C=RU"
[Convert]::ToBase64String([IO.File]::ReadAllBytes("raccoon-release.jks")) | Set-Clipboard
```

Затем добавьте secrets в репозитории GitHub (Settings → Secrets and variables → Actions):

| Secret | Значение |
| --- | --- |
| `RACCOON_KEYSTORE_BASE64` | содержимое `raccoon-release.jks` в base64 (из буфера обмена) |
| `RACCOON_KEY_ALIAS` | `raccoon` (или ваш alias) |
| `RACCOON_KEYSTORE_PASS` | пароль хранилища |
| `RACCOON_KEY_PASS` | пароль ключа; необязательно, если совпадает с паролем хранилища (рекомендуется для PKCS12) |

Сам keystore и пароли никогда не коммитьте — они должны оставаться только локально и в GitHub Secrets.

## Выпуск релиза

1. Обновите версию в `AndroidManifest.xml` (`versionCode`, `versionName`) и раздел в `CHANGELOG.md`. `versionCode` должен возрастать в каждом релизе, а `versionName` — соответствовать тегу (например, `2.2` для `v2.2.0`), иначе встроенная проверка обновлений не увидит новый релиз.
2. Закоммитьте изменения и отправьте их в `main`.
3. Поставьте тег и отправьте его:

```powershell
git tag v2.1.0
git push origin v2.1.0
```

Workflow `release.yml` соберёт APK и создаст GitHub Release. Если релиз не собрался из-за ошибки в workflow, после исправления в `main` переставьте тег на исправленный коммит:

```powershell
git tag -f v2.1.0
git push --force origin refs/tags/v2.1.0
```

## Структура проекта

| Файл | Назначение |
| --- | --- |
| `src/.../RaccoonPrintService.java` | Точка входа `PrintService`, очередь заданий, отмена |
| `src/.../RaccoonDiscoverySession.java` | Публикует в системе ручной и все найденные принтеры, опрашивает их возможности, строит `PrinterCapabilitiesInfo` |
| `src/.../MdnsBrowser.java` | Обёртка над `NsdManager` для DNS-SD `_ipp._tcp` (разрешение сервисов, разбор TXT: `rp`, `ty`, `pdl`, `URF`, `note`) |
| `src/.../NetworkPrinterScanner.java` | Резервный скан локальной подсети `/24` по TCP 631 + IPP-опрос найденных хостов |
| `src/.../PrinterEndpoint.java` | Модель принтера (адрес, модель, форматы, `mediaSupported/mediaDefault`, `sidesSupported/sidesDefault`, `colorModes/colorDefault`), выбор PDF/URF/PWG, JSON-сериализация |
| `src/.../Prefs.java` | Хранение настроек и списка принтеров в `SharedPreferences` (JSON) |
| `src/.../PrintJobProcessor.java` | Чтение документа и атрибутов из `PrintJobInfo`, выбор принтера и формата, бумага/копии/дуплекс/цвет/разрешение/страницы, растрирование, отправка |
| `src/.../UrfEncoder.java` | Кодировщик Apple Raster (URF, W8, 300/600 dpi, PackBits + RLE строк, флаги duplex/tumble) |
| `src/.../PwgRasterEncoder.java` | Кодировщик PWG Raster (`RaS2`, 1796-байтный заголовок, `sgray_8`/`black_8`/`srgb_8`, duplex/tumble) |
| `src/.../PdfImageBuilder.java` | Минимальный PDF из JPEG (одна или несколько страниц) для PDF-принтеров |
| `src/.../IppClient.java` | Мини-клиент IPP/1.1: `Get-Printer-Attributes` (форматы, бумага, дуплекс, цвет, разрешения), `Print-Job` с `PrintOptions` (`media`, `copies`, `sides`, `print-color-mode`, `printer-resolution`) |
| `src/.../MediaProfiles.java` | Каталог бумаги: IPP-ключ → размеры в mils/пунктах/пикселях 300/600 dpi; разбор произвольных `*_<w>x<h>mm|in` |
| `src/.../SettingsActivity.java` | Главный экран: список принтеров (поиск, добавление вручную, проверка/тест/изменение/удаление), диалоги «Параметры печати», «Как включить», «Что поддерживается», проверка и установка обновлений |
| `src/.../ManualDuplexGate.java` | Состояние ручного дуплекса: ожидает подтверждения «перевернуть стопку» между проходами чётных и нечётных страниц; `canUseFullScreenIntents()` сообщает, доступны ли полноэкранные уведомления (Android 14+) |
| `src/.../ManualDuplexNotification.java` | Уведомление с кнопками «Продолжить» и «Отмена» для ручного дуплекса; дополнительно постится как `FullScreenIntent` (экран включается и открывается диалог), категория `CATEGORY_CALL` |
| `src/.../ManualDuplexActionReceiver.java` | Приём действий уведомления ручного дуплекса и запуск второго прохода |
| `src/.../ManualDuplexActivity.java` | Диалог подтверждения переворота стопки для ручного дуплекса |
| `src/.../UpdateManager.java` | Проверка последнего стабильного релиза GitHub API, числовое сравнение версий, загрузка APK по HTTPS с проверкой размера и SHA-256 |
| `src/.../UpdateInstaller.java` | Установка скачанного APK через `PackageInstaller` session (API 21+), статусный `PendingIntent` |
| `src/.../UpdateInstallReceiver.java` | Приём статусов установки, запуск системного подтверждения, сообщения о результате и ошибках |
| `build.ps1` | Сборка APK без Gradle |

## Как это работает

1. **Поиск.** `RaccoonDiscoverySession.onStartPrinterDiscovery()` запускает `MdnsBrowser` (`_ipp._tcp.local.`). Для каждого найденного сервиса из TXT берутся имя, путь `rp`, список форматов `pdl` и `URF`, создаётся `PrinterEndpoint` и сохраняется в `Prefs`. Затем в фоне выполняется `Get-Printer-Attributes`, чтобы узнать точные `document-format-supported`, `urf-supported`, `pwg-raster-document-type-supported`, `pwg-raster-document-resolution-supported`, `media-supported`/`media-default`/`media-ready`, `sides-supported`/`sides-default`, `print-color-mode-supported`/`print-color-mode-default`, цвет и модель. Android получает все принтеры через `addPrinters(List<PrinterInfo>)`.
2. **Ручной режим.** Настроенный в приложении принтер всегда присутствует в списке под своим `PrinterId` (`raccoon_manual`), его возможности тоже обновляются фоновым опросом.
3. **Сканирование LAN.** Кнопка «Найти принтеры» дополнительно сканирует локальную подсеть `/24` по порту 631 и опрашивает IPP-пути `/ipp/print`, `/ipp/`, `/ipp`, `/`; найденные принтеры сохраняются и появляются в системном меню печати. Ручное добавление — кнопка «Добавить принтер» и диалог с IP-адресом, портом, путём и названием.
4. **Возможности для диалога печати.** `RaccoonDiscoverySession.buildCapabilities()` строит `PrinterCapabilitiesInfo`: форматы бумаги из `media-supported` (с `media-default` по умолчанию; `PrintAttributes.MediaSize` с IPP-ключом в `id`), дуплекс из `sides-supported` (только API 23+), цветовые режимы по реальным возможностям вывода, разрешения 300/600 dpi для растров и номинальные 600 dpi для PDF.
5. **Печать.** Android вызывает `onPrintJobQueued` → `PrintJobProcessor` получает `PrintJobInfo.getPrinterId().getLocalId()`, находит `PrinterEndpoint`, читает выбранные пользователем `copies`, `pages`, `mediaSize`, `colorMode`, `duplexMode`, `resolution` и выбирает формат:
   - `application/pdf` → PDF отправляется как есть (или перерисовывается в многостраничный PDF из изображений при выборе части страниц); для картинок собирается PDF с JPEG;
   - `image/urf` (W8) → `PdfRenderer` рендерит страницы в 300 dpi bitmap, `UrfEncoder` масштабирует под сетку 300/600 dpi выбранного формата бумаги, переводит в серый и пишет URF (`UNIRAST\0`, 32-байтный заголовок страницы с флагами simplex/duplex, PackBits + повтор строк);
   - `image/pwg-raster` → `PwgRasterEncoder` пишет `RaS2`, 1796-байтный заголовок страницы PWG (включая duplex/tumble и цветовое пространство) и строки, сжатые модифицированным PackBits; при цветном режиме и наличии `srgb_8` кодирует настоящий 24-бит RGB, иначе серый.

   Перед печатью применяется фильтр **чётных/нечётных страниц** (`Prefs.getPageParity()`, `PrintJobProcessor.matchesParity()`): если выбраны только чётные или только нечётные, в задание попадают только страницы с соответствующей номером чётностью (нумерация с 1).

   > Опций чётности в системном диалоге печати Android нет (ограничение платформы), поэтому они живут в «Параметрах печати» приложения. При первом запуске `SettingsActivity` показывает одноразовую подсказку об этом (`Prefs.KEY_PRINT_OPTIONS_NOTIFIED`, ключ `print_options_notified`).

   **Ручной дуплекс.** Если выбран дуплекс (`duplexMode != NONE`), но `sides-supported` не содержит двусторонних режимов и страница не отфильтрована по чётности (`pageParity == ALL`), `PrintJobProcessor` печатает в два прохода: сначала чётные страницы (в обратном порядке), затем `ManualDuplexGate` показывает запрос (`ManualDuplexNotification`) с кнопками подтверждения; по «Продолжить» (`ManualDuplexActionReceiver`) или подтверждению в диалоге (`ManualDuplexActivity`) запускается второй проход с нечётными. При отмене второе задание не отправляется. Уведомление дополнительно постится как `FullScreenIntent` (`setFullScreenIntent` + `showWhenLocked`/`turnScreenOn` у `ManualDuplexActivity`, разрешение `USE_FULL_SCREEN_INTENT` для API 34+) — диалог появляется на экране сам, даже если пользователь ушёл из диалога печати или экран погас; без разрешения остаётся обычный heads-up-уведомление. В `RaccoonDiscoverySession` дуплекс-режимы (`DUPLEX_MODE_LONG_EDGE`/`SHORT_EDGE`) рекламируются даже без аппаратной поддержки, чтобы пользователь мог выбрать ручной режим.
6. **Отправка.** `IppClient` шлёт `Print-Job` (`application/ipp`) с `document-format`, `media` (IPP-ключ выбранной бумаги), `copies`, `sides`, `print-color-mode` (только когда режим известен/поддерживается принтером) и `printer-resolution` для растров. Задание считается выполненным после успешного IPP-ответа.
7. **Обновления.** `SettingsActivity` при запуске сверяет время последней проверки (`Prefs.KEY_UPDATE_LAST_CHECK`, ключ `update_last_check_ms`) и, если прошло не менее 24 часов (или проверка ещё не выполнялась), запускает `UpdateManager.checkForUpdate()` в фоне. Запрос идёт на `https://api.github.com/repos/Kostya-An/Raccoon-Print-Service/releases/latest` с `User-Agent`; `tag_name` сравнивается с `versionName` числовым сравнением компонентов (`v2.2.0` равно `2.2`), draft/prerelease пропускаются. Если версия новее, показывается диалог с номером версии, размером APK и текстом релиза. Кнопка «Проверить обновления» запускает ту же проверку вручную и сообщает об ошибках сети; автоматическая проверка при ошибке молчит.

   По «Обновить» `UpdateManager.downloadApk()` скачивает APK по HTTPS (редиректы допускаются только на HTTPS, не более 5) в `files/updates/`, сверяет длину с размером ассета и SHA-256 с полем `digest` ответа GitHub API (если оно присутствует; сейчас GitHub отдаёт `sha256:<hex>`). На Android 8.0+ (`API 26`) проверяется `PackageManager.canRequestPackageInstalls()`; без разрешения открывается `Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES`, а при возврате в `onResume` установка продолжается. На Android 12+ (`API 31`) к `PendingIntent` добавляется `FLAG_MUTABLE` (`0x02000000`, в `compileSdk 30` константы ещё нет), иначе система не доставит extras со статусом.

   Установка выполняется в `UpdateInstaller.install()` через `PackageInstaller` session с `MODE_FULL_INSTALL`: APK копируется в сессию (`openWrite("base.apk")`), затем `commit(statusIntent)`. Это работает на API 21+ и не требует `FileProvider`/`file://` (на Android 5–6 системный установщик принимает только `file://`, а внутренние файлы недоступны другим приложениям). `UpdateInstallReceiver` (неэкспортируемый, explicit `PendingIntent`) при `STATUS_PENDING_USER_ACTION` запускает системное окно подтверждения, а по финальному статусу показывает результат и обновляет статус в `SettingsActivity` через слабую ссылку `UpdateInstaller.Listener`. Отменённая установка возвращает `STATUS_FAILURE_ABORTED`; конфликт подписи — `STATUS_FAILURE_CONFLICT`. Разрешение `REQUEST_INSTALL_PACKAGES` объявлено в манифесте.

> Проверено на Xerox WorkCentre 3025: IPP Print-Job с URF (`W8`, 4960×7016, 600 dpi) завершается статусом `job-completed-successfully` (job-state=9). Остальные форматы, производители и новые параметры (дуплекс, цвет `srgb_8`, произвольные бумаги) реализованы по спецификациям PWG 5102.4 / CUPS и требуют проверки на конкретных устройствах — сообщайте о результатах в Issues.

### JVM-тесты парсера и фильтрации страниц

Для проверки IPP-парсера и фильтра чётности без устройства есть автономный тест `RaccoonParserTest` (не входит в APK): он проверяет разбор многозначных IPP-атрибутов (`media-supported`, `sides-supported`, `document-format-supported`, `print-color-mode-supported`, `urf-supported`), значения с разделителями по запятой, `matchesParity`/`isPageSelected` и каталог `MediaProfiles`. Запуск:

```powershell
# Скомпилированные классы лежат в build\classes после build.ps1
& javac.exe -encoding UTF-8 -cp "build\classes;C:\Android\platforms\android-30\android.jar" -d tmp-tests RaccoonParserTest.java
& java.exe -cp "tmp-tests;build\classes;C:\Android\platforms\android-30\android.jar" RaccoonParserTest
```

Ожидаемый вывод — `ALL TESTS PASSED`.

## Гигиена репозитория

- `.gitignore` — не попадают `build/`, `*.apk`, `*.keystore`, `*.jks`, `local.properties`, IDE-файлы и локальные заметки `LOCAL_*.md`.
- `.git/info/exclude` (только локально, не коммитится) — персональные файлы вроде `LOCAL_NOTES.md`, `raccoon-debug.keystore`, `RaccoonPrintService.apk`.
- `CHANGELOG.md`, `CONTRIBUTING.md`, `SECURITY.md`, шаблоны Issues/PR, `LICENSE` (MIT).

Подробности для контрибьюторов — в [CONTRIBUTING.md](CONTRIBUTING.md).
