#!/bin/bash
set -eu
cd "$(dirname "$0")"
mkdir -p ../build/codecs/{avc,yuv}
cd ../build/codecs
[ -f avc.tgz ] || curl -fsSL https://codeload.github.com/cisco/openh264/tar.gz/refs/tags/v2.7.0 -o avc.tgz
[ -f yuv.txz ] || curl -fsSL https://deb.debian.org/debian/pool/main/liby/libyuv/libyuv_0.0.1904.20250204.orig.tar.xz -o yuv.txz
sha256sum -c <<'HASH'
5178775c8b440073e70920e97d195efff721c0e56d0a78cc82c919e95d54924d  avc.tgz
958aeeefcae957a7503202fd7f210678b81f68286e7cc915c8b97feaf1e2d3ab  yuv.txz
HASH
tar xzf avc.tgz --strip-components=1 -C avc
tar xf yuv.txz --strip-components=1 -C yuv
make -C avc -j3 OS=mingw_nt ARCH=x86_64 CC=x86_64-w64-mingw32-clang CXX=x86_64-w64-mingw32-clang++ AR=llvm-ar libdecoder.a libcommon.a
cd yuv
find source -name '*.cc' -print0 | xargs -0 -P3 -n1 x86_64-w64-mingw32-clang++ -O3 -Iinclude -c
llvm-ar rcs libyuv.a *.o
