#!/usr/bin/env python3
"""PC test of what the launcher reads from a macOS bundle: Plist.kt, MacBundle.kt, BundleLinks.kt.

Compiles the three Android-free sources with tests/test_library/LibraryTest.kt and runs them on this machine's JVM, on
property lists written here with Python's plistlib. No game file is needed.
"""
import plistlib
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
import toolchain  # noqa: E402

WORK = ROOT / "work" / "test_library"
KT = ROOT / "android-app" / "src" / "main" / "kotlin" / "com" / "K1rAQu" / "Machlator"
SOURCES = [KT / "Plist.kt", KT / "MacBundle.kt", KT / "BundleLinks.kt", Path(__file__).resolve().parent / "LibraryTest.kt"]
def write_plists(out: Path) -> None:
    synthetic = {
        "ascii": "Stray-Mac-Shipping",
        "unicode": "Киберпанк 2077 — «Ultimate» ✓",
        "escaped": 'a < b & c > "d"',
        "int": 5814786,
        "negative": -42,
        "big": 1 << 40,
        "real": 15.5,
        "yes": True,
        "no": False,
        "long": "x" * 300,
        "array": ["arm64", "x86_64"],
        "nested": {"inner": {"leaf": "ok"}},
        "data": bytes([0, 1, 2, 255]),
        "many": {f"key{i:02d}": i for i in range(40)},
    }
    (out / "synthetic.xml.plist").write_bytes(plistlib.dumps(synthetic, fmt=plistlib.FMT_XML))
    (out / "synthetic.bin.plist").write_bytes(plistlib.dumps(synthetic, fmt=plistlib.FMT_BINARY))


def main() -> int:
    tc = toolchain.find()
    if WORK.exists():
        shutil.rmtree(WORK)
    plists = WORK / "plists"
    plists.mkdir(parents=True)
    write_plists(plists)

    jar = WORK / "library_test.jar"
    cmd = [str(tc.kotlinc), "-jvm-target", "17", "-nowarn", "-d", str(jar), *[str(s) for s in SOURCES]]
    print(">>", " ".join(cmd), flush=True)
    subprocess.run(cmd, check=True, env=tc.env())
    java = Path(tc.env()["JAVA_HOME"]) / "bin" / ("java.exe" if sys.platform == "win32" else "java")
    run = [str(java), "-cp", f"{jar}{';' if sys.platform == 'win32' else ':'}{tc.kotlin_stdlib}", "LibraryTestKt",
           str(plists)]
    print(">>", " ".join(run), flush=True)
    return subprocess.run(run).returncode


if __name__ == "__main__":
    sys.exit(main())
