# Changelog

Все заметные изменения проекта Raccoon Print Service.

Формат основан на [Keep a Changelog](https://keepachangelog.com/ru/1.1.0/),
версии — по [Semantic Versioning](https://semver.org/lang/ru/).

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
