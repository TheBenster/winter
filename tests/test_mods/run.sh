#!/bin/sh
set -eu
cd "$(dirname "$0")/../.."
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
for name in scene windows; do
    c++ -std=c++20 -Wall -Wextra -Werror -fPIC -shared "mods/$name.cpp" -o "$out/libwinter_$name.so"
done
c++ -std=c++20 -Wall -Wextra -Werror tests/test_mods/loader.cpp -ldl -o "$out/test"
LD_LIBRARY_PATH="$out" "$out/test"
c++ -std=c++20 -Wall -Wextra -Werror tests/test_mods/camera.cpp -o "$out/camera"
"$out/camera"
c++ -std=c++20 -Wall -Wextra -Werror tests/test_mods/camera_bridge.cpp -o "$out/bridge"
"$out/bridge"
c++ -std=c++20 -Wall -Wextra -Werror tests/test_mods/cabins.cpp -o "$out/cabins"
"$out/cabins"
