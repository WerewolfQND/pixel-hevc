# pixel-hevc

**Конвертація відео Google Pixel, оброблених *Video Boost* / *Night Sight Video* (AV1, 10-bit HDR HLG), у HEVC в 1–2 кліки. Працює одразу для групи файлів або папки, без видимих втрат якості і без втрати HDR, GPS та дат.**

🇬🇧 [English](README.md)

Оброблені Video Boost / Night Sight Video файли Pixel мають формат AV1 10-bit HLG. Чимало плеєрів, редакторів, телевізорів і пристроїв Apple досі погано відтворюють AV1. Вбудований «експорт» Google Photos дає величезні HEVC-файли (≈10× від AV1) і втрачає GPS. У наших тестах він ще й додавав зелену смугу шириною 2 пікселі по правому краю.

`pixel-hevc` перекодовує такі відео в HEVC Main10 і зберігає:

- 10-bit, BT.2020, **HLG** (HDR лишається HDR);
- кожен кадр і оригінальні мітки часу змінного fps;
- звук побітно (без перекодування);
- дату зйомки, GPS (у тому ж полі `©xyz`, що й Pixel) і теги Google/Android (через exiftool);
- тег `hvc1` (потрібен для Apple Photos / QuickTime / iOS).

Оригінали ніколи не змінюються й не перезаписуються. Результат кладеться поруч як `<назва>.HEVC.mp4`.

## Два режими

| Запуск | Енкодер | Розмір vs AV1 | Якість (VMAF / PSNR-Y) | Швидкість (27 с, 4K) |
|---|---|---|---|---|
| **HEVC-CPU-slower-but-HQ** (основний) | libx265 10-bit, preset slow, CRF 16 | ~1.36× | 100.0 / 54.9 dB | ~5 хв (Ryzen 7 5800X) |
| **HEVC-GPU-faster-but-LQ** (`--fast`) | AMD AMF / NVIDIA NVENC / Intel QSV / Apple VideoToolbox, 10-bit, постійний QP | ~1.95× | 99.99 / 54.2 dB | ~15 с (RX 6800 XT) |

Обидва режими візуально без втрат. Апаратні енкодери відеокарт мають спрощену логіку, «зашиту» в залізо, тож для тієї ж якості їм потрібно ~40 % більше бітрейту. Якщо жоден GPU-енкодер не працює, `--fast` переходить на libx265 `medium` CRF 18.

Повні вимірювання: [docs/MEASUREMENTS.md](docs/MEASUREMENTS.md).

## Що потрібно

- **Python 3.8+**
- **FFmpeg 5.1+** з `libx265` і декодером AV1 (`libdav1d`): `ffmpeg` і `ffprobe` у `PATH`
- **ExifTool** (необов'язково, але дуже бажано: відновлює GPS у рідному форматі Pixel)

| ОС | Встановлення |
|---|---|
| Windows | `winget install Python.Python.3.12 Gyan.FFmpeg OliverBetz.ExifTool` |
| macOS | `brew install python ffmpeg exiftool` |
| Ubuntu / Debian | `sudo apt install python3 ffmpeg libimage-exiftool-perl` |
| Fedora | `sudo dnf install python3 ffmpeg perl-Image-ExifTool` (ffmpeg з RPM Fusion) |

## Встановлення та використання

Завантаження: **Code → Download ZIP** (або `git clone`), розпакуйте будь-куди. Не змінюйте структуру папок: лаунчери шукають `pixel_hevc.py` на рівень вище.

### Windows
- Перетягніть файли або папку на `windows\HEVC-CPU-slower-but-HQ.bat` чи `windows\HEVC-GPU-faster-but-LQ.bat`.
- Або один раз запустіть `windows\install-sendto.bat`. Після цього: виділіть файли/папку → правий клік → **Надіслати** → *HEVC-CPU-slower-but-HQ* / *HEVC-GPU-faster-but-LQ*. У Windows 11 «Надіслати» знаходиться в **Показати додаткові параметри**. `uninstall-sendto.bat` прибирає ці пункти.

### macOS
1. У Terminal виконайте `bash macos/make-droplets.sh`. Скрипт створить у папці `macos` дві програми.
2. Перетягуйте відео або папки на *HEVC-CPU-slower-but-HQ.app* / *HEVC-GPU-faster-but-LQ.app*. Їх можна тримати в Dock. Прогрес відкривається в Terminal.
3. Першого разу macOS попросить дозволити програмі керувати Terminal: натисніть **OK**. Якщо Gatekeeper блокує: правий клік → **Відкрити**.

### Linux (GNOME Files / Nautilus)
1. `bash linux/install-nautilus-scripts.sh`
2. Виділіть файли/папку → правий клік → **Scripts** → *HEVC-CPU-slower-but-HQ* / *HEVC-GPU-faster-but-LQ*.

Видалити: `rm ~/.local/share/nautilus/scripts/HEVC-*`.

### Командний рядок (будь-яка ОС)
```
python3 pixel_hevc.py [--fast] [--all] <файли або папки>...
```
- `--fast` — режим відеокарти.
- `--all` — конвертувати й не-AV1 відео (за замовчуванням лише AV1; HEVC і вже готові файли пропускаються).
- Папки скануються без підпапок: `.mp4 .mov .mkv .m4v`.

## Перевірки

Після кожного кодування скрипт звіряє з оригіналом:
- кількість кадрів;
- 10-bit;
- колірні характеристики (transfer і primaries).

Якщо щось не збігається, файл зберігається як `<назва>.HEVC.CHECK.mp4` і з'являється попередження. Кодування спершу йде в тимчасовий `.HEVC.part.mp4`, тож перерваний запуск не залишить напівготовий файл під фінальною назвою.

## Що *не* зберігається
- **C2PA**-підпис Google: будь-яке перекодування робить його недійсним.
- Службовий трек Google `mett` (плеєри його не використовують).

## Налаштування
Константи вгорі `pixel_hevc.py`:
- `QUALITY_CRF = 16`. Менше число дає вищу якість і більший файл. **18** дає ~1.1× від AV1 при VMAF 99.98. Ставити більше 18 не раджу, а менше 14 лише збільшує файл без видимої різниці.
- Список `GPU`: параметри відеокарт (за замовчуванням постійний QP 16/18).

## Ліцензія
[MIT](LICENSE)
