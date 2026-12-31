#!/usr/bin/env bash
# Builds the companion: the module, the manifest and out/0100A5B00BDC6000-FinalFantasyVII-<version>.dsmod.zip
#   ANDROID_NDK=<ndk> ./build.sh [version]       --test also runs ff7_test (needs the runtime built for this host in RT_HOST:
#   cmake -S engine/peanuts/rt -B <RT_HOST> -DPEANUTS_RT_TEST=ON && cmake --build <RT_HOST>); ROMFS=<your romfs folder> adds the art
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd); root=$(cd "$here/../.." && pwd); rt=$root/engine/peanuts/rt
test=0; [ "${1:-}" = --test ] && { test=1; shift; }
version=${1:-0.9.0}; title=0100A5B00BDC6000; out=${OUT:-$here/out}
rm -rf "$out/stage" "$out/test" "$out/test-panel"; mkdir -p "$out/stage" "$out/inc/core"
ln -sfn "$rt/mods" "$out/inc/core/mods"
python3 "$here/gen_manifest.py"
bin=$(ls -d "$ANDROID_NDK"/toolchains/llvm/prebuilt/*/bin); python3 "$here/gen_plan.py" "$bin/clang"
flags="-std=c++20 -O2 -fPIC -shared -fvisibility=hidden -Wall -Wextra -Werror -I$out/inc"
build() { mkdir -p "$out/stage/$1/dualscreen/modules/$1"; cp -r "$here"/dualscreen/* "$out/stage/$1/dualscreen/"
  "${@:2}" $flags "$here/ff7_module.cpp" -o "$out/stage/$1/dualscreen/modules/$1/$title.so"
  python3 -I "$here/pack.py" "$out/stage/$1" "$1" "$version"; }
cxx=$(ls "$ANDROID_NDK"/toolchains/llvm/prebuilt/*/bin/aarch64-linux-android33-clang++)
build android-arm64-v8a "$cxx" -static-libstdc++ -s -Wl,-z,max-page-size=16384
(cd "$out/stage/android-arm64-v8a" && rm -f "$out/$title-FinalFantasyVII-$version.dsmod.zip" && zip -qrX "$out/$title-FinalFantasyVII-$version.dsmod.zip" package.json dualscreen)
if [ $test = 1 ]; then
  build linux-x86_64 g++
  g++ -std=c++20 -O1 -I"$rt" -I"$root/third_party/stb" "$here/ff7_test.cpp" "$RT_HOST/libpeanuts_rt.a" -lpthread -ldl -lz -o "$out/ff7_test"
  FF7_PART=panel "$out/ff7_test" "$out/stage/linux-x86_64" "$out/test-panel" ${ROMFS:+"$ROMFS"} > "$out/panel.log" 2>&1 & panel=$!
  FF7_PART=talks "$out/ff7_test" "$out/stage/linux-x86_64" "$out/test" ${ROMFS:+"$ROMFS"}
  wait $panel || { cat "$out/panel.log"; exit 1; }
fi
sha256sum "$out/$title-FinalFantasyVII-$version.dsmod.zip"
