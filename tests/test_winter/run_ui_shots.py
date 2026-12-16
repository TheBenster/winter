#!/usr/bin/env python3
"""Draws the screens of "Winter" (android-app/src/main/assets/ui) in headless Edge / Chrome with a stand-in for the
app (mock.js) and puts them on sheets: work/test_winter/sheet-<lang>.jpg. `python run_ui_shots.py [lang] [screen ...]`"""
import os
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
if os.environ.get("MACHLATOR_PYLIB"):  # a folder with Pillow, when it is not installed
    sys.path.insert(0, os.environ["MACHLATOR_PYLIB"])
from PIL import Image  # noqa: E402

BROWSERS = ["C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe", "C:/Program Files/Google/Chrome/Application/chrome.exe"]
SCREENS = ["main", "first", "files", "wrong", "sign", "pw", "code", "pick", "load", "gfx", "drv", "more",
           "lic", "ask", "signbad", "part", "noown", "fail", "prep", "drv0", "fresh"]


def main() -> int:
    lang = sys.argv[1] if len(sys.argv) > 1 else "ru"
    screens = sys.argv[2:] or SCREENS
    out = ROOT / "work" / "test_winter"
    ui = out / "ui"
    shutil.rmtree(ui, ignore_errors=True)
    shutil.copytree(ROOT / "android-app" / "src" / "main" / "assets" / "ui", ui)
    shutil.copy(Path(__file__).with_name("mock.js"), ui)
    browser = next(b for b in BROWSERS if Path(b).exists())
    shots = []
    for s in screens:
        name, _, query = s.partition("?")
        png = out / f"{lang}-{name}.png"
        png.unlink(missing_ok=True)
        subprocess.run([browser, "--headless=new", "--disable-gpu", "--hide-scrollbars", f"--user-data-dir={out / 'profile'}",
                        "--allow-file-access-from-files", "--window-size=1600,900", "--virtual-time-budget=1500",
                        f"--screenshot={png}", f"{ui.as_uri()}/index.html?at={name}&lang={lang}&{query}"],
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=60, check=False)
        shots.append(png)
    cols, w, h = 3, 800, 450
    sheet = Image.new("RGB", (cols * w, (len(shots) + cols - 1) // cols * h), "#808080")
    for i, p in enumerate(shots):
        if p.exists():
            sheet.paste(Image.open(p).convert("RGB").resize((w - 6, h - 6), Image.LANCZOS), (i % cols * w, i // cols * h))
        else:
            print("no picture:", p)
    sheet.save(out / f"sheet-{lang}.jpg", quality=88)
    print(out / f"sheet-{lang}.jpg", sheet.size)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
