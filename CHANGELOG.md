# Changelog

Все заметные изменения проекта Raccoon Print Service.

Формат основан на [Keep a Changelog](https://keepachangelog.com/ru/1.1.0/),
версии — по [Semantic Versioning](https://semver.org/lang/ru/).

## [2.3.0] - 2026-12-19

### Добавлено

- **Новый главный экран** со списком принтеров как главным элементом: кнопка «Найти принтеры» (mDNS + скан подсети), кнопка «Добавить принтер» (ручной ввод IP/порта/пути/названия в диалоге), статус поиска, кнопки «Параметры печати», «Обновления», «Как включить», «Что поддерживается» (отдельные диалоги).
- Для каждого принтера в списке: «Проверить» (связь и возможности), «Тест» (тестовая страница), «Изменить» и «Удалить».
- **Чётные/нечётные страницы:** в «Параметрах печати» выбирается диапазон страниц или печать только чётных/нечётных (`Prefs.page_parity`, `PrintJobProcessor.matchesParity`/`isPageSelected`).
- **Ручная двухсторонняя печать** для принтеров без авто-дуплекса (например, Xerox WorkCentre 3025): два прохода — сначала чётные листы, затем нечётные; между проходами — уведомление/диалог «Перевернуть стопку» (`ManualDuplexGate`, `ManualDuplexNotification`, `ManualDuplexActionReceiver`, `ManualDuplexActivity`), кнопка отмены.
- `RaccoonDiscoverySession` рекламирует дуплекс-режимы (`DUPLEX_MODE_LONG_EDGE`/`SHORT_EDGE`) даже без аппаратной поддержки, чтобы ручной режим был доступен в диалоге печати.
- JVM-тест `RaccoonParserTest`: многозначные IPP-атрибуты (в т.ч. значения с запятой), фильтр чётности, каталог `MediaProfiles`.

### Изменено

- Версия 2.3 (`versionCode` 5), обновлены подписи в интерфейсе и на тестовой странице.
- README и DEVELOPMENT описывают новый главный экран, параметры печати, чётность страниц и ручной дуплекс.

### Исправлено

- **Только Letter на части принтеров (Xerox WorkCentre 3025):** `IppClient.parseAttributesMulti()` терял дополнительные значения многозначных IPP-атрибутов (кодируются с `name-length = 0`) — `media-supported`, `sides-supported`, `document-format-supported`, `urf-supported` теперь разбираются полностью; `lowerValues()` дополнительно делит значения, склеенные через запятую.

## [2.2.0] - 2026-12-19

### Добавлено

- **Автоматическая проверка обновлений:** при запуске приложение не чаще одного раза в сутки запрашивает последний стабильный релиз GitHub Releases и при наличии новой версии предлагает обновиться (номер версии, размер APK, текст релиза). Кнопка «Проверить обновления» на главном экране запускает проверку вручную.
- **Встроенная загрузка и установка обновления:** APK скачивается по HTTPS в `files/updates/` с проверкой размера и SHA-256 (по `digest` ассета из GitHub API), затем устанавливается через `PackageInstaller` session (API 21+): `UpdateInstaller`, `UpdateInstallReceiver`. На Android 8.0+ при необходимости запрашивается разрешение «Установка неизвестных приложений».
- `UpdateManager` — загрузка последнего релиза GitHub API, числовое сравнение версий (`v2.2.0` = `2.2`), загрузка APK с HTTPS-редиректами и проверкой контрольной суммы.
- Ключ `Prefs.KEY_UPDATE_LAST_CHECK` (`update_last_check_ms`) хранит время последней проверки обновлений.
- В манифест добавлены разрешение `REQUEST_INSTALL_PACKAGES` и неэкспортируемый receiver `UpdateInstallReceiver`.

### Изменено

- Версия 2.2 (`versionCode` 4), обновлены подписи в интерфейсе и на тестовой странице.
- В README описаны обновление приложения, ограничения и решение проблем с установкой обновлений.

## [2.1.0] - 2026-12-19

### Добавлено

- **Настройка параметров печати в системном диалоге Android:**
  - бумага — реальный список из `media-supported` с учётом `media-default`/`media-ready` (произвольные IPP-ключи вида `*_<w>x<h>mm|in` разбираются в размеры; при отсутствии списка используется прежний стандартный набор);
  - копии (1–999);
  - двусторонняя печать — односторонняя / длинный / короткий край по `sides-supported` и `sides-default` (Android 6.0+, API 23);
  - цветовой режим — по `print-color-mode-supported`/`print-color-mode-default` (цвет для PDF и PWG Raster с `srgb_8`);
  - разрешение — 300 / 600 dpi по `urf-supported` и `pwg-raster-document-resolution-supported`;
  - диапазон страниц — для растровых форматов и PDF-принтеров (частичный PDF перерисовывается в многостраничный PDF).
- `IppClient` разбирает `media-default`/`media-ready`, `sides-default`, `print-color-mode-supported`/`print-color-mode-default` и отправляет `Print-Job` с `media`, `copies`, `sides`, `print-color-mode`, `printer-resolution` (новый `IppClient.PrintOptions`; прежние перегрузки `sendPrintJob` сохранены).
- `PwgRasterEncoder` кодирует настоящий 24-бит RGB для `srgb_8` (и серый в трёх каналах при монохромном запросе), а также пишет duplex/tumble в заголовок страницы.
- `UrfEncoder` пишет флаги duplex/tumble в заголовок страницы URF.
- `PdfImageBuilder.writeImagesPdf` — сборка многостраничного PDF из JPEG.
- `MediaProfiles` — разбор произвольных IPP-ключей бумаги и размеры в mils для `PrintAttributes.MediaSize`.
- `PrinterEndpoint` хранит `mediaDefault`, `sidesDefault`, `colorModes`, `colorDefault` (JSON, слияние с mDNS, сводка возможностей на экране настроек).

### Изменено

- `PrintJobProcessor` читает `PrintJobInfo.getCopies()`, `getPages()`, `getAttributes()` (`MediaSize`, `colorMode`, `duplexMode`, `resolution`) и применяет выбранные параметры к рендеру и IPP-заданию; `print-color-mode` отправляется только если принтер его рекламирует.
- `RaccoonDiscoverySession.buildCapabilities()` строит список бумаг, разрешений, цветовых режимов и дуплекса из реальных возможностей принтера.
- Нейтральный IP принтера по умолчанию (`192.168.1.100`), минимальные права и закреплённые по SHA версии GitHub Actions; релизный workflow требует настроенный постоянный release-keystore в secrets.
- CI: `sdkmanager` ставит `platforms;android-30` и `build-tools;30.0.3` под JDK 17, затем сборка выполняется на JDK 8; `build.ps1` вызывает `java` из JDK 8 и перечисляет проверенные пути к SDK при ошибке.
- Версия 2.1 (`versionCode` 3).

## [2.0.0] — 2026-12-19

### Добавлено

- **Поиск принтеров по сети:** mDNS/DNS-SD (`_ipp._tcp.local.`) через `NsdManager` с разбором TXT-записей (`rp`, `ty`, `pdl`, `URF`, `note`, `product`).
- **Сканирование LAN:** кнопка «Поиск принтеров в сети» в приложении; проверка порта 631 в локальной подсети `/24` и IPP-опрос путей `/ipp/print`, `/ipp/`, `/ipp`, `/`.
- **Несколько принтеров в системном меню печати Android:** ручной принтер и все найденные в сети отображаются одновременно, с кэшированием в `SharedPreferences`.
- **Универсальная поддержка производителей:** автоопределение возможностей через IPP `Get-Printer-Attributes` и выбор подходящего формата:
  - прямая печать PDF (`application/pdf`);
  - Apple Raster / URF (`image/urf`, W8) с поддержкой 300 и 600 dpi по `urf-supported`;
  - PWG Raster (`image/pwg-raster`, `sgray_8` / `black_8` / `srgb_8`) с выбором разрешения по атрибутам принтера;
  - упаковка изображений в одностраничный PDF (JPEG) для PDF-only принтеров.
- Новый кодировщик `PwgRasterEncoder` (заголовок PWG 1796 байт, модифицированный PackBits, повтор строк).
- Новый построитель `PdfImageBuilder` для печати изображений на PDF-принтерах.
- Кнопка поиска в сети, список найденных принтеров и обновлённый экран настроек.
- Поддержка собственной release-подписи через переменные окружения `RACCOON_KEYSTORE`, `RACCOON_KEY_ALIAS`, `RACCOON_KEYSTORE_PASS`, `RACCOON_KEY_PASS`.
- Подготовка к публикации на GitHub: `.gitignore`, `.gitattributes`, `.editorconfig`, `LICENSE` (MIT), `CHANGELOG.md`, `CONTRIBUTING.md`, `SECURITY.md`, шаблоны Issues/PR, GitHub Actions workflow сборки и релиза.

### Изменено

- `PrintJobProcessor` определяет выбранный принтер по `PrintJobInfo.getPrinterId()` и печатает на соответствующий адрес, а не только на ручной.
- `IppClient` научился разбирать многозначные атрибуты и разрешения, печатать произвольный `document-format` и передавать разрешение растра в `printer-resolution`.
- `UrfEncoder` принимает настраиваемое разрешение (300/600 dpi).
- `Prefs` хранит список принтеров в JSON и сохраняет обратную совместимость с прежними ключами `host`, `port`, `path`, `printer_name`.
- `build.ps1` ищет Android SDK и JDK 8 в переменных окружения (для CI) и поддерживает signing-переменные.

### Исправлено

- Многострочные/альбомные PDF и изображения по-прежнему корректно вписываются в портретную сетку листа при 300 и 600 dpi.

## [1.0.0] — 2026-12-18

### Добавлено

- Первый выпуск: Android PrintService для Xerox WorkCentre 3025.
- Печать PDF (многостраничных) и изображений JPG/PNG/WebP/BMP через Apple Raster (URF, `W8`, 600 dpi) и IPP `Print-Job`.
- Экран настроек с ручным адресом принтера, проверкой связи и тестовой печатью.
- Отмена задания из уведомления Android.
