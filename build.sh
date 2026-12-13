#!/usr/bin/env sh
# Winter build for Linux and macOS (the same steps as build.bat; needs python3 3.9+ on PATH).
# The JDK, Kotlin compiler and Android SDK / NDK are found or downloaded by tools/toolchain.py.
#
#   ./build.sh            build work/Winter.apk
#   ./build.sh install    build, install on the phone connected over USB and start it
#   ./build.sh deps       only check / download the toolchain
#   ./build.sh clean      rebuild every native object
# Further arguments go to tools/build_apk.py (e.g. --accept-licenses, --no-download).
set -eu
cd "$(dirname "$0")"

mode="${1:-build}"
[ "$#" -gt 0 ] && shift

case "$mode" in
    build)   set -- "$@" ;;
    install) set -- --install --launch "$@" ;;
    deps)    set -- --deps-only "$@" ;;
    clean)   set -- --clean "$@" ;;
    *) echo "Unknown mode '$mode'. Use: build, install, deps or clean." >&2; exit 2 ;;
esac

PY="${PYTHON:-python3}"
if ! "$PY" -c 'import sys; sys.exit(0 if sys.version_info >= (3, 9) else 1)' 2>/dev/null; then
    echo "Python 3.9 or newer is required (python3 on PATH, or set PYTHON=/path/to/python3)." >&2
    exit 1
fi
exec "$PY" tools/build_apk.py "$@"
