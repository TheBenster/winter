# Winter / Зима

[English](#english) · [Русский](#русский)

### Winter Experimental

Pushes to `seamless-interiors` build the **Winter-Experimental** artifact in GitHub Actions.
Extract the ZIP and install `Winter-Experimental.apk` alongside Winter. You can also build it
locally with `python3 tools/build_apk.py --experimental`.

The experimental app (`com.winter.tld.experimental`) has separate saves, backups, settings
and shader caches. Use **Choose folder** to reuse your existing Mac game files, then start a
test save. Both apps can access a folder you select. Use separate folders for Steam downloads
and repairs. Experimental defaults to `Games/Winter Experimental` for new downloads.

**[Seamless Interiors](mods/README.md#seamless-interiors)** is an experimental native adaptation of
[karsontr13’s mod](https://github.com/karsontr13/TLD-Seamless-Interiors). Enable it in
**More → Mods**. Outdoors in Mystery Lake, tap **Travel to cabin** or walk to a lake cabin.
Tap **Enter cabin**, then **Leave cabin** to step outside. **Return** takes you back to the spot
where you tapped Travel. One cabin is available per launch.
**This mode uses a temporary save copy. Progress ends when you quit.**

## English

**Engine: [Machlator](https://github.com/K1rAQu/Machlator) by K1rAQu** (MIT). Winter is built on it: the engine runs the Mac
game on Android, and here it was tuned for one game and given a launcher of its own.

Winter runs the macOS version of **The Long Dark** (Steam, 2.61, Apple silicon) on Android. The game, its add-on and
WINTERMUTE 1–5 run on the device's processor directly, without emulation: the engine loads the game's own code, stands in for
the part of macOS it needs, and translates Metal to Vulkan.

> [!IMPORTANT]
> **You need your own official copy of the game for Mac from Steam. The Windows version will not work.**
>
> "Download from Steam" in the launcher takes the Mac version from your account by itself. If you copy a folder, it must hold
> the Mac version, not the one from a Windows PC. There are no game files in the launcher.

![Main screen](screenshots/menu-en.jpg)

| The game, 1280 × 720 | Graphics |
| --- | --- |
| ![The game](screenshots/game.jpg) | ![Graphics](screenshots/graphics-en.jpg) |

### Mods (experimental)

[More → Mods](mods/README.md) offers two optional native Survival plugins, Safe Mode,
pre-launch save backups and restoration. The native cabin mode is exclusive to Winter Experimental.

### Touch controls

New installs show the on-screen controller when no physical gamepad is connected. Existing installs keep their
saved setting. If the buttons are missing, enable **On-screen buttons** in the launcher and disconnect any controller.

Touch open space on the left to move or on the right to look. Drag away from where you touched and hold to keep
moving or turning. Lift to stop. Touches starting near the crosshair are ignored. The walk stick stays centered where you first touch until you lift. Only the camera stick follows long drags.
Tap + by the eye for the D-pad, L3, R3 and Options. Tap − to put them away. Hold LT to aim while adjusting your view, use RT
to fire, and follow the game's Xbox prompts for interactions and menus. Tap the eye to hide or restore controls.

#### Experimental native touch

Tap the top-left PAD button to cycle through AUTO, PLAY, MENU and back to PAD.
AUTO uses cursor lock for gameplay and treats a free or unknown cursor as a menu.
Use PLAY or MENU manually if the game doesn't report the right state. Tap to wake faded controls.

In PLAY, drag on the left for eight-way WASD movement and swipe on the right to look.
The movement circle stays where you touched down. Slide straight up beyond its rim to reveal Run.
Keep your thumb on Run to hold Shift. Slide back to the rim to walk or lift to stop.
Hold Wheel and slide the same thumb toward a slice. Lift to select, or slide back to the starting
point to cancel. Selection requires a free game cursor. A second look thumb switches to manual
selection for that hold. The wheel stays drawn in the center of the game.
Hold Aim for right click and slower camera swipes. Use/Fire holds left click, so check your
equipped item before pressing it. Run sends Shift, Crouch C, Bag I, Wheel Space, Map M,
Reload R and Esc Escape. These assume default Mac bindings. In MENU, tap to click or
swipe vertically to scroll. Return to PAD for controller-only screens.

### Experimental manual save

Back up your existing saves under More → Export before testing. Open the in-game pause
menu with Esc or controller Start. If Winter recognizes an active gameplay scene and
an enabled pause panel, a Save Game overlay appears at bottom right. Stay paused while
Winter backs up existing saves. A backup error cancels the request. Winter keeps the last
three manual backups in the private game folder under `data/save_backups/manual/`,
separate from pre-import backups. The launcher cannot browse these yet. Keep an external
export before uninstalling or clearing data. After backup, Save Game resumes play
and requests the game's normal save, which can overwrite your current checkpoint.
Wait for the game's confirmation before quitting. A request alone does not confirm a write.
If unavailable, use normal autosaves. More → Share log contains WinterSave diagnostics.

The method names and pause sequence come from the public
[Save Anytime mod](https://github.com/GlobalGamer2015/tld-save-anytime) for 2.55.
The Mac 2.61 implementation is experimental. No mod loader is required.

### Battery Saver

Enable **More → Power → Battery Saver** before launching. It caps the game at 30 FPS
(or your lower limit), requests the same-resolution display mode nearest 60 Hz, disables
GPU Turbo and enables the heat guard. Android decides the actual refresh rate. Turn it
off and relaunch to use your saved settings. For less GPU work, lower Resolution in Graphics.

### Frame rate

**60 fps outdoors in Survival** at 1280 × 720 on Ultra.

**All performance tests were run with the Turnip Gen8 V39-patched driver.** Results with other drivers may differ.

| Scene | Before | Now |
| --- | --- | --- |
| Survival, outdoors, camera turning | 57–59 fps, 7–15 % of frames uneven, gaps up to 50 ms | **60 fps**, about 3000 frames in a row even, longest gap 16.5 ms |
| WINTERMUTE, episode 5, the heaviest scene | 31–33 fps | **54–55 fps** |
| Survival menu | | **60 fps**, about 55 in red light |

Measured on the AYN Odin 3 with the frame limit at 60, on engine builds
0.3.73–0.3.89. "Before" is the same engine ahead of the change.

### What was optimised

The engine went through a deep optimisation for The Long Dark:

- **Light on the GPU.** The game blends every lamp into a separate light buffer. These passes now run in the GPU's own fast
  tile memory where that pays off. In the heaviest scene of episode 5 a frame takes the GPU 16–17 ms instead of 30–32.
- **Even frames.** Each frame starts on a refresh of the screen and is shown on a refresh chosen for it. Before, the game kept
  a rhythm of its own: two frames a second were drawn and never shown, and the picture jerked when the camera turned.
- **Shorter way to the screen.** Showing a frame no longer waits for the next one: three command buffers a frame instead of
  four, 10 ms instead of 23 at full GPU load.
- **Processor cores.** Unity's helper threads moved to the cores below the fastest two, which are left to the main and render
  threads. The main thread is interrupted 947 times a second instead of 6054.
- **Processor clocks.** Android is asked to finish the processor's work in 75 % of the frame, so the clocks rise before a frame is late.
- **Memory.** A leak of about 120 MB a minute is fixed.

From Machlator itself: shaders built before the game starts, and the FSR 1 and SGSR 1 upscalers that bring 720p to 1080p.

### Where it was tested

**Only on the AYN Odin 3** (Snapdragon 8 Elite, Adreno 830, Android 15). It may not start on other devices.

**All tests were done with the Turnip Gen8 V39-patched driver.** Other drivers may behave differently.

### What you need

- Your own official copy of The Long Dark for Mac from Steam, version 2.61. The Windows version will not work.
- Android 12 or newer, arm64, no root.
- A Snapdragon with Adreno 7xx or 8xx and Vulkan 1.3.
- About 35 GB for the game with its add-ons and a couple of gigabytes for shaders.

### Getting started

1. Install `Winter.apk`.
2. Press "Choose folder" if the game for Mac is already on the device, or "Download from Steam". The launcher asks for
   access to files.
3. Under "Driver" choose the system driver or add your own from a file.
4. Pick the game. The first start builds shaders and takes longer.

An update installs over the old version and keeps the saves. You can also export them: "More" → "Export".

### What is where

| Folder | What is in it |
| --- | --- |
| `android-app/src/main/kotlin` | the launcher: `Winter*.kt` is the screen, the start and the loading picture, `GameActivity.kt` the game's screen, `Pad*.kt` the on-screen buttons, `Steam*.kt` and `Store*.kt` the download |
| `android-app/src/main/assets/ui` | the launcher's page (HTML, fonts, pictures) |
| `runtime` | the engine: Mach-O loader, Darwin system layer, Objective-C, frameworks, Metal on top of Vulkan |
| `tools` | the build and file inspection |
| `tests` | checks that run on a PC |
| `screenshots` | pictures for this page |

Logs: `Android/data/com.winter.tld/files/logs/winter_<date>.log`.

### Building

`python tools/build_apk.py` (or `build.bat`, `build.sh`) builds `work/Winter.apk`. It needs Python 3.9+; the script finds the
JDK, the Kotlin compiler and the Android SDK / NDK itself or downloads them into `.deps/`. Every build gets a new version.

An update installs over the app only if it is signed with the same key. The first build makes the key in
`work/debug.keystore`; it never goes into the repository. The `WINTER_KEYSTORE` variable names another file.

### Authors and licences

The engine is [Machlator](https://github.com/K1rAQu/Machlator) (MIT, © 2026 K1rAQu and the CyPort-Android contributors),
which grew out of [CyPort-Android](https://github.com/K1rAQu/CyPort-Android) and
[CyPort](https://github.com/Thijs2004/CyPort).

**Winter is open under the same MIT licence:** the launcher, its pictures, the adaptation and the optimisation. You may use,
change and share them if you keep the licence text. It is in [LICENSE](LICENSE), other third-party code in
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

This is an unofficial project, not connected with Hinterland Studio, Valve, Apple or Qualcomm. Names belong to their owners.
The launcher's pictures were painted for it; the picture of the game belongs to Hinterland Studio.

---

## Русский

**Движок: [Machlator](https://github.com/K1rAQu/Machlator), автор K1rAQu** (MIT). «Зима» сделана на нём: движок запускает игру
для Mac на Android, а здесь он настроен под одну игру и получил свой лаунчер.

«Зима» запускает macOS-версию **The Long Dark** (Steam, 2.61, Apple silicon) на Android. Игра, её дополнение и WINTERMUTE 1–5
идут на процессоре устройства напрямую, без эмуляции: движок загружает её собственный код и заменяет нужную ей часть macOS,
а Metal переводит в Vulkan.

> [!IMPORTANT]
> **Нужна своя официальная копия игры для Mac из Steam. Версия для Windows не подойдёт.**
>
> «Скачать из Steam» в лаунчере само берёт версию для Mac из твоего аккаунта. Если переносишь папку, в ней должна быть
> версия для Mac, а не с компьютера на Windows. Файлов игры в лаунчере нет.

![Главный экран](screenshots/menu.jpg)

| Игра, 1280 × 720 | Графика |
| --- | --- |
| ![Игра](screenshots/game.jpg) | ![Графика](screenshots/graphics.jpg) |

### Сколько кадров

**60 к/с на улице в Выживании** при 1280 × 720 на «Ультра».

**Все тесты производительности проводились на драйвере Turnip Gen8 V39-patched.** С другими драйверами результат может
отличаться.

| Сцена | Было | Стало |
| --- | --- | --- |
| Выживание, улица, поворот камеры | 57–59 к/с, 7–15 % кадров неровные, паузы до 50 мс | **60 к/с**, около 3000 кадров подряд ровные, самая долгая пауза 16,5 мс |
| WINTERMUTE, эпизод 5, самая тяжёлая сцена | 31–33 к/с | **54–55 к/с** |
| Меню выживания | | **60 к/с**, при красном свете около 55 |

Замеры на AYN Odin 3 с лимитом 60 кадров, на сборках движка 0.3.73–0.3.89. «Было» — тот же движок до правки.

### Что оптимизировано

Движок прошёл глубокую оптимизацию под The Long Dark:

- **Свет на видеокарте.** Каждую лампу игра накладывает на отдельный буфер света. Теперь эти проходы идут в собственной
  быстрой памяти видеокарты там, где это выгодно. В самой тяжёлой сцене эпизода 5 кадр занимает у неё 16–17 мс вместо 30–32.
- **Ровные кадры.** Каждый кадр начинается с обновлением экрана и показывается в назначенное ему обновление. Раньше игра шла
  в своём ритме: два кадра в секунду рисовались и не показывались, и картинка дёргалась при повороте камеры.
- **Короче путь до экрана.** Показ кадра больше не ждёт следующего: три буфера команд на кадр вместо четырёх, 10 мс вместо 23
  при полной загрузке видеокарты.
- **Ядра процессора.** Вспомогательные потоки Unity ушли с двух самых быстрых ядер, они остались главному потоку и потоку
  отрисовки. Главный поток прерывается 947 раз в секунду вместо 6054.
- **Частоты процессора.** Android получает просьбу укладывать работу процессора в 75 % кадра, и частоты растут до того, как кадр опоздает.
- **Память.** Исправлена утечка около 120 МБ в минуту.

От самого Machlator: сборка шейдеров до запуска игры и апскейлеры FSR 1 и SGSR 1, которые доводят 720p до 1080p.

### Где проверено

**Только на AYN Odin 3** (Snapdragon 8 Elite, Adreno 830, Android 15). На других устройствах может не запуститься.

**Все тесты проводились с драйвером Turnip Gen8 V39-patched.** С другими драйверами игра может вести себя иначе.

### Что нужно

- Своя официальная копия The Long Dark для Mac из Steam, версия 2.61. Версия для Windows не подойдёт.
- Android 12 или новее, arm64, без root.
- Snapdragon с Adreno 7xx или 8xx и Vulkan 1.3.
- Около 35 ГБ для игры с дополнениями и пара гигабайт для шейдеров.

### Как начать

1. Установить `Winter.apk`.
2. Нажать «Выбрать папку», если игра для Mac уже на устройстве, или «Скачать из Steam». Лаунчер попросит доступ к файлам.
3. В разделе «Драйвер» выбрать системный или добавить свой из файла.
4. Выбрать игру. При первом запуске собираются шейдеры, это дольше обычного.

Обновление ставится поверх прежней версии, сохранения остаются. Их можно и выгрузить: «Ещё» → «Выгрузить».

### Что где

| Папка | Что в ней |
| --- | --- |
| `android-app/src/main/kotlin` | лаунчер: `Winter*.kt` — экран, запуск и картинка загрузки, `GameActivity.kt` — экран игры, `Pad*.kt` — кнопки на экране, `Steam*.kt` и `Store*.kt` — загрузка |
| `android-app/src/main/assets/ui` | страница лаунчера (HTML, шрифты, картинки) |
| `runtime` | движок: загрузчик Mach-O, системный слой Darwin, Objective-C, фреймворки, Metal поверх Vulkan |
| `tools` | сборка и разбор файлов |
| `tests` | проверки на ПК |
| `screenshots` | картинки для этой страницы |

Журналы: `Android/data/com.winter.tld/files/logs/winter_<дата>.log`.

### Сборка

`python tools/build_apk.py` (или `build.bat`, `build.sh`) собирает `work/Winter.apk`. Нужен Python 3.9+; JDK, компилятор
Kotlin и Android SDK / NDK скрипт находит сам или скачивает в `.deps/`. Каждая сборка получает новую версию.

Обновление ставится поверх, только если подписано тем же ключом. Ключ создаётся при первой сборке в
`work/debug.keystore`, в репозиторий он не попадает. Другой файл указывает переменная `WINTER_KEYSTORE`.

### Авторы и лицензии

Движок — [Machlator](https://github.com/K1rAQu/Machlator) (MIT, © 2026 K1rAQu and the CyPort-Android contributors),
выросший из [CyPort-Android](https://github.com/K1rAQu/CyPort-Android) и
[CyPort](https://github.com/Thijs2004/CyPort).

**«Зима» открыта под той же лицензией MIT:** лаунчер, его картинки, адаптация и оптимизация. Их можно использовать, менять и
распространять, если сохранить текст лицензии. Он в [LICENSE](LICENSE), остальной код третьих сторон — в
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

Это неофициальный проект, не связанный с Hinterland Studio, Valve, Apple или Qualcomm. Названия принадлежат их
владельцам. Картинки лаунчера нарисованы для него, снимок игры принадлежит Hinterland Studio.
