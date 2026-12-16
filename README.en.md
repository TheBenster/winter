# Winter / Зима

[Русский](README.md)

A launcher that runs the macOS version of **The Long Dark** (Steam, 2.61, Apple silicon) on Android. The game, its add-on
and WINTERMUTE 1–5 run on the device's processor directly, without emulation: the engine loads the game's own code, stands
in for the part of macOS it needs, and translates Metal to Vulkan.

There are no game files in the launcher: you need your own copy, as a folder or downloaded from your own Steam account.

![Main screen](screenshots/menu.jpg)

| The game, 1280 × 720 | Graphics |
| --- | --- |
| ![The game](screenshots/game.jpg) | ![Graphics](screenshots/graphics.jpg) |

The launcher speaks English and Russian; the Y button switches.

## Where it was tested

**Only on the AYN Odin 3** (Snapdragon 8 Elite, Adreno 830, Android 15) with the Turnip driver. It may not start on other
devices.

## What you need

- Android 12 or newer, arm64, no root.
- A Snapdragon with Adreno 7xx or 8xx and Vulkan 1.3.
- About 35 GB for the game with its add-ons and a couple of gigabytes for shaders.

## Getting started

1. Install `Winter.apk`.
2. Press "Choose folder" if the game for Mac is already on the device, or "Download from Steam". The launcher asks for
   access to files.
3. Under "Driver" you can add a driver from a file.
4. Pick the game. The first start builds shaders and takes longer.

An update installs over the old version and keeps the saves. You can also export them: "More" → "Export".

## What is where

| Folder | What is in it |
| --- | --- |
| `android-app/src/main/kotlin` | the launcher: `Winter*.kt` is the screen, the start and the loading picture, `GameActivity.kt` the game's screen, `Pad*.kt` the on-screen buttons, `Steam*.kt` and `Store*.kt` the download |
| `android-app/src/main/assets/ui` | the launcher's page (HTML, fonts, pictures) |
| `runtime` | the engine: Mach-O loader, Darwin system layer, Objective-C, frameworks, Metal on top of Vulkan |
| `tools` | the build and file inspection |
| `tests` | checks that run on a PC |
| `screenshots` | pictures from the AYN Odin 3 |

Logs: `Android/data/com.winter.tld/files/logs/winter_<date>.log`.

## Building

`python tools/build_apk.py` (or `build.bat`, `build.sh`) builds `work/Winter.apk`. It needs Python 3.9+; the script finds the
JDK, the Kotlin compiler and the Android SDK / NDK itself or downloads them into `.deps/`. Every build gets a new version.

An update installs over the app only if it is signed with the same key. The first build makes the key in
`work/debug.keystore`; it never goes into the repository. The `WINTER_KEYSTORE` variable names another file.

## Authors and licences

The engine is [Machlator](https://github.com/K1rAQu/Machlator) (MIT, © 2026 K1rAQu and the CyPort-Android contributors),
which grew out of [CyPort-Android](https://github.com/K1rAQu/CyPort-Android) and
[CyPort](https://github.com/Thijs2004/CyPort). The licence is in [LICENSE](LICENSE), other third-party code in
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md); the app carries the same texts.

This is an unofficial project, not connected with Hinterland Studio, Valve, Apple or Qualcomm. Names belong to their owners.
The launcher's pictures were painted for it; the picture of the game belongs to Hinterland Studio.
