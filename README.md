# Зима / Winter

[English](README.en.md)

Лаунчер, который запускает macOS-версию **The Long Dark** (Steam, 2.61, Apple silicon) на Android. Игра, её дополнение
и WINTERMUTE 1–5 идут на процессоре устройства напрямую, без эмуляции: движок загружает её собственный код и заменяет
нужную ей часть macOS, а Metal переводит в Vulkan.

Файлов игры в лаунчере нет: нужна своя копия, папкой или загрузкой из своего аккаунта Steam.

![Главный экран](screenshots/menu.jpg)

| Игра, 1280 × 720 | Графика |
| --- | --- |
| ![Игра](screenshots/game.jpg) | ![Графика](screenshots/graphics.jpg) |

## Где проверено

**Только на AYN Odin 3** (Snapdragon 8 Elite, Adreno 830, Android 15) с драйвером Turnip. На других устройствах может не
запуститься.

## Что нужно

- Android 12 или новее, arm64, без root.
- Snapdragon с Adreno 7xx или 8xx и Vulkan 1.3.
- Около 35 ГБ для игры с дополнениями и пара гигабайт для шейдеров.

## Как начать

1. Установить `Winter.apk`.
2. Нажать «Выбрать папку», если игра для Mac уже на устройстве, или «Скачать из Steam». Лаунчер попросит доступ к файлам.
3. В разделе «Драйвер» можно добавить драйвер из файла.
4. Выбрать игру. При первом запуске собираются шейдеры, это дольше обычного.

Обновление ставится поверх прежней версии, сохранения остаются. Их можно и выгрузить: «Ещё» → «Выгрузить».

## Что где

| Папка | Что в ней |
| --- | --- |
| `android-app/src/main/kotlin` | лаунчер: `Winter*.kt` — экран, запуск и картинка загрузки, `GameActivity.kt` — экран игры, `Pad*.kt` — кнопки на экране, `Steam*.kt` и `Store*.kt` — загрузка |
| `android-app/src/main/assets/ui` | страница лаунчера (HTML, шрифты, картинки) |
| `runtime` | движок: загрузчик Mach-O, системный слой Darwin, Objective-C, фреймворки, Metal поверх Vulkan |
| `tools` | сборка и разбор файлов |
| `tests` | проверки на ПК |
| `screenshots` | снимки с AYN Odin 3 |

Журналы: `Android/data/com.winter.tld/files/logs/winter_<дата>.log`.

## Сборка

`python tools/build_apk.py` (или `build.bat`, `build.sh`) собирает `work/Winter.apk`. Нужен Python 3.9+; JDK, компилятор
Kotlin и Android SDK / NDK скрипт находит сам или скачивает в `.deps/`. Каждая сборка получает новую версию.

Обновление ставится поверх, только если подписано тем же ключом. Ключ создаётся при первой сборке в
`work/debug.keystore`, в репозиторий он не попадает. Другой файл указывает переменная `WINTER_KEYSTORE`.

## Авторы и лицензии

Движок — [Machlator](https://github.com/K1rAQu/Machlator) (MIT, © 2026 K1rAQu and the CyPort-Android contributors),
выросший из [CyPort-Android](https://github.com/K1rAQu/CyPort-Android) и
[CyPort](https://github.com/Thijs2004/CyPort). Текст лицензии — в [LICENSE](LICENSE), остальной код третьих сторон —
в [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md); те же тексты лежат в самом приложении.

Это неофициальный проект, не связанный с Hinterland Studio, Valve, Apple или Qualcomm. Названия принадлежат их
владельцам. Картинки лаунчера нарисованы для него, снимок игры принадлежит Hinterland Studio.
