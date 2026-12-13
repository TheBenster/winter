#!/usr/bin/env python3
"""Test of the add-on list (runtime/frameworks/tld_addons.hpp), on a connected device: /data/local/tmp, nothing installed.

Usage: python tests/test_addons/run_addons_test.py [folder of a game on the device: prints what is found there]
"""
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
import toolchain  # noqa: E402

REMOTE = "/data/local/tmp/addons_test"


def main() -> int:
    tc = toolchain.find()
    work = ROOT / "work" / "test_addons"
    work.mkdir(parents=True, exist_ok=True)
    clang = next(Path(tc.ndk).glob("toolchains/llvm/prebuilt/*/bin/clang++*"))
    out = work / "addons_test"
    subprocess.run([str(clang), "--target=aarch64-linux-android31", "-std=c++20", "-O1", "-Wall", "-Wextra", "-static-libstdc++",
                    str(Path(__file__).with_name("addons_test.cpp")), "-o", str(out)], check=True)
    adb = str(tc.adb)
    subprocess.run([adb, "push", str(out), REMOTE], check=True, stdout=subprocess.DEVNULL)
    args = f"/data/local/tmp '{sys.argv[1]}'" if len(sys.argv) > 1 else "/data/local/tmp"
    rc = subprocess.run([adb, "shell", f"chmod 755 {REMOTE}; {REMOTE} {args}; rc=$?; rm -f {REMOTE}; exit $rc"]).returncode
    return rc


if __name__ == "__main__":
    sys.exit(main())
