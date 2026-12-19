# Raccoon Print Service

Бесплатный открытый Android-плагин печати для **сетевых IPP-принтеров** без рекламы, подписок и сторонних библиотек.
Изначально написано для **Xerox WorkCentre 3025**, а версия 2.0 стала универсальной: сервис сам находит принтеры в Wi‑Fi/LAN сети, показывает их все в системном меню «Печать» Android и выбирает подходящий формат документа для каждого принтера. Версия 2.1 добавляет настройку параметров печати в системном диалоге Android (бумага, копии, дуплекс, цвет, разрешение, диапазон страниц).

> English summary: Raccoon is a lightweight, open-source Android PrintService for IPP printers from different vendors (Xerox, HP, Canon, Epson, Brother, Kyocera, Ricoh, Lexmark and others). It discovers printers via mDNS (`_ipp._tcp`) and LAN subnet scan, then prints using PDF passthrough, Apple Raster (URF/W8) or PWG Raster. No external libraries; builds with the bare Android SDK tools.

## Возможности

- **Автопоиск принтеров по сети.** DNS-SD/mDNS (`_ipp._tcp`) через `NsdManager` + резервное сканирование локальной подсети по порту 631 (кнопка «Поиск принтеров в сети» в приложении).
- **Несколько принтеров одновременно.** Каждый найденный и ручной принтер отображается в системном меню печати Android отдельной строкой; можно выбрать любой.
- **Разные производители.** Протокол общий, без привязки к модели: подойдут принтеры с поддержкой IPP и хотя бы одного из форматов `application/pdf`, `image/urf` (Apple Raster/AirPrint) или `image/pwg-raster` (IPP Everywhere). Обычно это HP, Canon, Epson, Brother, Xerox, Samsung, Kyocera, Ricoh, Lexmark, Pantum и др.
- **Три формата вывода:**
  - **PDF напрямую** (`application/pdf`) — если принтер его принимает: сохраняются векторный текст и цвет, изображения упаковываются в PDF (JPEG), а выбранные страницы PDF перерисовываются в многостраничный PDF;
  - **Apple Raster (URF, `image/urf`)** — 8-бит серый (W8), 300 или 600 dpi по `urf-supported` (Xerox WorkCentre 3025 и другие AirPrint-устройства);
  - **PWG Raster (`image/pwg-raster`)** — `sgray_8` / `black_8` (серый) и `srgb_8` (цветной 24-бит RGB), 300 или 600 dpi по атрибутам принтера.
- **Документы:** PDF (многостраничные, альбомные страницы поворачиваются автоматически), изображения JPG / PNG / WebP / BMP (EXIF-поворот учитывается).
- **Параметры печати в системном диалоге Android** (передаются принтеру через IPP `Print-Job` и заголовки растров):
  - **бумага** — реальный список форматов из `media-supported` принтера с учётом `media-default` / `media-ready` (если принтер список не сообщает — стандартный набор A4, Letter, Legal, A5, B5 и др.);
  - **копии** — от 1 до 999 (`copies`);
  - **двусторонняя печать** — односторонняя / длинный край / короткий край по `sides-supported` и `sides-default` (в Android 6.0+, API 23; дуплекс и переворот также отражаются в заголовках URF и PWG Raster);
  - **цвет** — цветной / чёрно-белый по `color-supported` и `print-color-mode-supported` (цвет реален для PDF и для PWG Raster с `srgb_8`);
  - **разрешение** — 300 / 600 dpi по `urf-supported` (RS300/RS600) и `pwg-raster-document-resolution-supported` (`printer-resolution`);
  - **диапазон страниц** — печать выбранных страниц PDF для растровых форматов и для PDF-принтеров (во втором случае страницы рендерятся в изображения).
- **Отмена задания** из меню уведомлений Android (до отправки на принтер).
- **Ноль зависимостей:** только Android SDK, `aapt`, `javac`, `d8`, `zipalign`, `apksigner`.

### Ограничения

- Apple Raster (URF) кодируется только 8-битным серым (`W8`); цвет сохраняется при прямой печати PDF и в PWG Raster, если принтер поддерживает `srgb_8`.
- При прямой печати PDF масштабирование под выбранный размер бумаги выполняет сам принтер (страница PDF сохраняет свой `MediaBox`); для растровых форматов и изображений выбранный формат бумаги применяется при рендере.
- Двусторонняя печать доступна на Android 6.0+ и только если принтер сообщает `sides-supported` с `two-sided-*`; фактическое качество и ориентацию оборота определяет прошивка принтера.
- Поддерживается IPP over HTTP (порт 631). IPPS/TLS и фирменные протоколы (GDI/SPL/CAPT и т.п.) не поддерживаются.
- Принтеры без IPP/AirPrint (дешёвые host-based модели, подключаемые только по USB) не поддерживаются.

## Готовый APK

`RaccoonPrintService.apk` в корне репозитория/релизов — подписанный debug-ключом (`raccoon-debug.keystore`, генерируется при сборке), устанавливается на Android 5.0+ (API 21+). Для публикации в GitHub Releases удобно использовать workflow `.github/workflows/release.yml`.

## Установка на телефон

1. Скачайте `RaccoonPrintService.apk` (из Releases или из артефактов сборки).
2. Откройте файл на телефоне и разрешите установку из неизвестных источников.
3. Запустите **Raccoon Print Service**.
4. Нажмите **«Поиск принтеров в сети»** — найденные принтеры появятся в списке и в системном меню печати.
   Если принтер не находится автоматически, впишите его IP-адрес/имя, порт `631` и путь `/ipp/print` вручную и нажмите «Сохранить».
5. Нажмите **«Проверить связь»** — приложение покажет модель и выбранный формат печати.
6. Нажмите **«Тестовая печать»** — принтер должен напечатать один лист A4.
7. Включите сервис в системе: Настройки Android → Подключённые устройства → Печать → **Raccoon Print Service**.
8. В любом приложении (Chrome, PDF-читалка, Галерея и т.д.): Поделиться / ⋮ → **Печать** → выберите нужный принтер из списка.

Телефон и принтер должны быть в одной Wi-Fi/LAN сети. Для ручного режима по умолчанию подставлен нейтральный адрес `192.168.1.100:631/ipp/print` — замените его на адрес вашего принтера (например, Xerox WorkCentre 3025).

## Сборка из исходников

Нужны Android SDK (`platforms/android-30`, `build-tools/30.0.3`) и JDK 8 (используется для `javac`/`keytool`, т.к. `d8` из build-tools 30 не переваривает анонимные классы от javac 17/21).

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

Скрипт делает всё вручную, без Gradle: `aapt` (ресурсы и `R.java`) → `javac -source 8 -target 8` → `d8` → `aapt add classes.dex` → `zipalign` → `apksigner sign`. Результат — `RaccoonPrintService.apk` в корне проекта.

Скрипт ищет SDK в `ANDROID_SDK_ROOT`, `ANDROID_HOME`, `%LOCALAPPDATA%\Android\Sdk`, `C:\Android\android-sdk`, а JDK 8 — в `JAVA_HOME` или `C:\Program Files\Java\jdk1.8*`.

### Подпись release-сборки

Локально по умолчанию используется `raccoon-debug.keystore` (генерируется автоматически, в git не попадает). Для собственной подписи задайте переменные окружения перед запуском `build.ps1`:

```powershell
$env:RACCOON_KEYSTORE = "C:\keys\raccoon-release.jks"
$env:RACCOON_KEY_ALIAS = "raccoon"
$env:RACCOON_KEYSTORE_PASS = "..."
$env:RACCOON_KEY_PASS = "..."
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

Для GitHub Releases workflow `.github/workflows/release.yml` **обязательно требует** постоянный release-keystore в secrets: без них сборка релиза останавливается до компиляции, потому что сгенерированный на раннере ключ каждый раз новый и APK не установился бы поверх предыдущего релиза (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`). Создайте keystore один раз (файл `raccoon-release.jks` игнорируется git):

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
| `src/.../SettingsActivity.java` | Экран приложения: настройки, поиск в сети, проверка связи, тестовая печать |
| `build.ps1` | Сборка APK без Gradle |

## Как это работает

1. **Поиск.** `RaccoonDiscoverySession.onStartPrinterDiscovery()` запускает `MdnsBrowser` (`_ipp._tcp.local.`). Для каждого найденного сервиса из TXT берутся имя, путь `rp`, список форматов `pdl` и `URF`, создаётся `PrinterEndpoint` и сохраняется в `Prefs`. Затем в фоне выполняется `Get-Printer-Attributes`, чтобы узнать точные `document-format-supported`, `urf-supported`, `pwg-raster-document-type-supported`, `pwg-raster-document-resolution-supported`, `media-supported`/`media-default`/`media-ready`, `sides-supported`/`sides-default`, `print-color-mode-supported`/`print-color-mode-default`, цвет и модель. Android получает все принтеры через `addPrinters(List<PrinterInfo>)`.
2. **Ручной режим.** Настроенный в приложении принтер всегда присутствует в списке под своим `PrinterId` (`raccoon_manual`), его возможности тоже обновляются фоновым опросом.
3. **Сканирование LAN.** Кнопка «Поиск принтеров в сети» дополнительно сканирует локальную подсеть `/24` по порту 631 и опрашивает IPP-пути `/ipp/print`, `/ipp/`, `/ipp`, `/`; найденные принтеры сохраняются и появляются в системном меню печати.
4. **Возможности для диалога печати.** `RaccoonDiscoverySession.buildCapabilities()` строит `PrinterCapabilitiesInfo`: форматы бумаги из `media-supported` (с `media-default` по умолчанию; `PrintAttributes.MediaSize` с IPP-ключом в `id`), дуплекс из `sides-supported` (только API 23+), цветовые режимы по реальным возможностям вывода, разрешения 300/600 dpi для растров и номинальные 600 dpi для PDF.
5. **Печать.** Android вызывает `onPrintJobQueued` → `PrintJobProcessor` получает `PrintJobInfo.getPrinterId().getLocalId()`, находит `PrinterEndpoint`, читает выбранные пользователем `copies`, `pages`, `mediaSize`, `colorMode`, `duplexMode`, `resolution` и выбирает формат:
   - `application/pdf` → PDF отправляется как есть (или перерисовывается в многостраничный PDF из изображений при выборе части страниц); для картинок собирается PDF с JPEG;
   - `image/urf` (W8) → `PdfRenderer` рендерит страницы в 300 dpi bitmap, `UrfEncoder` масштабирует под сетку 300/600 dpi выбранного формата бумаги, переводит в серый и пишет URF (`UNIRAST\0`, 32-байтный заголовок страницы с флагами simplex/duplex, PackBits + повтор строк);
   - `image/pwg-raster` → `PwgRasterEncoder` пишет `RaS2`, 1796-байтный заголовок страницы PWG (включая duplex/tumble и цветовое пространство) и строки, сжатые модифицированным PackBits; при цветном режиме и наличии `srgb_8` кодирует настоящий 24-бит RGB, иначе серый.
6. **Отправка.** `IppClient` шлёт `Print-Job` (`application/ipp`) с `document-format`, `media` (IPP-ключ выбранной бумаги), `copies`, `sides`, `print-color-mode` (только когда режим известен/поддерживается принтером) и `printer-resolution` для растров. Задание считается выполненным после успешного IPP-ответа.

> Проверено на Xerox WorkCentre 3025: IPP Print-Job с URF (`W8`, 4960×7016, 600 dpi) завершается статусом `job-completed-successfully` (job-state=9). Остальные форматы, производители и новые параметры (дуплекс, цвет `srgb_8`, произвольные бумаги) реализованы по спецификациям PWG 5102.4 / CUPS и требуют проверки на конкретных устройствах — сообщайте о результатах в Issues.

## Выпуск на GitHub

Репозиторий подготовлен к публикации:

- `.gitignore` — не попадают `build/`, `*.apk`, `*.keystore`, `*.jks`, `local.properties`, IDE-файлы и локальные заметки `LOCAL_*.md`;
- `.git/info/exclude` (только локально, не коммитится) — персональные файлы вроде `LOCAL_NOTES.md`, `raccoon-debug.keystore`, `RaccoonPrintService.apk`;
- `.github/workflows/build.yml` — сборка APK на каждый push/PR и загрузка артефакта (минимальные права `contents: read`, actions закреплены по SHA);
- `.github/workflows/release.yml` — по тегу `v*` проверяет наличие signing secrets, собирает APK с постоянным release-keystore и создаёт GitHub Release;
- `CHANGELOG.md`, `CONTRIBUTING.md`, `SECURITY.md`, шаблоны Issues/PR, `LICENSE` (MIT).

Первый выпуск:

```powershell
git init -b main   # если репозиторий ещё не инициализирован
git add .
git commit -m "Release 2.0.0: network discovery and multi-vendor IPP printing"
git remote add origin https://github.com/<user>/<repo>.git
git push -u origin main
git tag v2.0.0
git push origin v2.0.0
```

Workflow `release.yml` соберёт APK и создаст релиз. Перед первым тегом добавьте secrets `RACCOON_KEYSTORE_BASE64`, `RACCOON_KEY_ALIAS`, `RACCOON_KEYSTORE_PASS` (и при необходимости `RACCOON_KEY_PASS`) — без них workflow завершится ошибкой с подсказкой, как описано в разделе «Подпись release-сборки».

## Приватность

Приложение не содержит рекламы, аналитики и телеметрии, не требует аккаунтов и не отправляет документы куда-либо, кроме выбранного пользователем принтера в локальной сети. Разрешения: `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE` (для mDNS).

## Лицензия

MIT — см. [LICENSE](LICENSE).
