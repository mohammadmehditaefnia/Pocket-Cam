#!/bin/bash
set -eu
cd "$(dirname "$0")"
mkdir -p ../build/native
out=$PWD/../build/native
deps=../build/codecs
if [[ ! -f $deps/yuv/libyuv.a ]]; then ./deps.sh; fi
flags=(-std=c++17 -O3 -static -s -DUNICODE -D_UNICODE -fno-exceptions -fno-rtti -Wall -Wno-dll-attribute-on-redeclaration)
for arch in x86_64 i686; do
    "$arch-w64-mingw32-clang++" "${flags[@]}" -shared camera.cpp -o "$out/$arch.dll" -Wl,--kill-at -lstrmiids -lole32 -luuid
done
printf '101 RCDATA "%s/x86_64.dll"\n102 RCDATA "%s/i686.dll"\n' "$out" "$out" > "$out/camera.rc"
echo "103 RCDATA \"$PWD/ThirdParty.txt\"" >> "$out/camera.rc"
x86_64-w64-mingw32-windres "$out/camera.rc" "$out/camera.o"
x86_64-w64-mingw32-clang++ "${flags[@]}" -mwindows -municode receiver.cpp -I$deps/avc/codec/api/wels -I$deps/yuv/include $deps/avc/libdecoder.a $deps/avc/libcommon.a $deps/yuv/libyuv.a "$out/camera.o" -o "$out/PocketCam-Portable.exe" -lgdiplus -lwinhttp -lole32 -lshlwapi -lshell32 -lgdi32 -ladvapi32 -lstrmiids -luuid -loleaut32 -lws2_32 -liphlpapi
