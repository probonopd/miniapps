#!/bin/bash
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Builds minigiro's text recognition helper (Tesseract with Leptonica) as one static musl program with zig, no
# NDK: a musl program cannot live inside the app's Dalvik process (other libc ABI), so the app runs it as a child.
#
#   ./build.sh host|x86_64|armv7|arm64     ->  out/<arch>/ocr
set -euo pipefail
cd "$(dirname "$0")"
HERE=$(pwd)

case "${1:?usage: build.sh host|x86_64|armv7|arm64}" in
	host|x86_64) TARGET=x86_64-linux-musl; CPU=; PROC=x86_64;;
	armv7) TARGET=arm-linux-musleabihf; CPU=-mcpu=generic+v7a+neon; PROC=armv7-a;;
	arm64) TARGET=aarch64-linux-musl; CPU=; PROC=aarch64;;
	*) echo "unknown target $1" >&2; exit 1;;
esac
ARCH=$1
./fetch.sh >/dev/null
ZIG=${ZIG:-$HOME/opt/zig-venv/lib/python3.13/site-packages/ziglang/zig}
[ -x "$ZIG" ] || { echo "zig not found at $ZIG" >&2; exit 1; }

OUT=$HERE/out/$ARCH
PREFIX=$OUT/prefix
BIN=$OUT/bin
mkdir -p "$PREFIX" "$BIN" "$OUT/build"

# CMake wants plain program names, not "zig cc -target".
printf '#!/bin/sh\nexec "%s" cc -target %s %s "$@"\n' "$ZIG" "$TARGET" "$CPU" > "$BIN/cc"
printf '#!/bin/sh\nexec "%s" c++ -target %s %s "$@"\n' "$ZIG" "$TARGET" "$CPU" > "$BIN/c++"
printf '#!/bin/sh\nexec "%s" ar "$@"\n' "$ZIG" > "$BIN/ar"
printf '#!/bin/sh\nexec "%s" ranlib "$@"\n' "$ZIG" > "$BIN/ranlib"
chmod +x "$BIN"/*
CC=$BIN/cc CXX=$BIN/c++

CMAKE_COMMON=(
	-G Ninja
	-DCMAKE_SYSTEM_NAME=Linux
	# Tesseract picks its SIMD code (NEON, AVX) by the target processor; without it, it takes the build host's.
	-DCMAKE_SYSTEM_PROCESSOR=$PROC
	-DCMAKE_C_COMPILER="$CC" -DCMAKE_CXX_COMPILER="$CXX"
	-DCMAKE_AR="$BIN/ar" -DCMAKE_RANLIB="$BIN/ranlib"
	-DCMAKE_BUILD_TYPE=Release
	-DCMAKE_INSTALL_PREFIX="$PREFIX"
	-DCMAKE_PREFIX_PATH="$PREFIX"
	-DCMAKE_FIND_ROOT_PATH="$PREFIX"
	-DCMAKE_FIND_ROOT_PATH_MODE_LIBRARY=ONLY
	-DCMAKE_FIND_ROOT_PATH_MODE_INCLUDE=ONLY
	-DCMAKE_FIND_ROOT_PATH_MODE_PACKAGE=ONLY
	-DBUILD_SHARED_LIBS=OFF
)

stamp() { [ -f "$OUT/build/$1.done" ]; }
done_() { touch "$OUT/build/$1.done"; }

# LEPT_TIFF_RESULT: Tesseract asks by running a test program, which a cross build cannot; 1 = no TIFF.
# The app hands over raw grayscale pixels, so Leptonica needs none of its image format libraries.
if ! stamp leptonica; then
	cmake -S src/leptonica -B "$OUT/build/leptonica" "${CMAKE_COMMON[@]}" \
		-DSW_BUILD=OFF -DBUILD_PROG=OFF -DENABLE_ZLIB=OFF -DENABLE_PNG=OFF -DENABLE_GIF=OFF \
		-DENABLE_JPEG=OFF -DENABLE_TIFF=OFF -DENABLE_WEBP=OFF -DENABLE_OPENJPEG=OFF >/dev/null
	cmake --build "$OUT/build/leptonica" >/dev/null
	cmake --install "$OUT/build/leptonica" >/dev/null
	done_ leptonica
fi

if ! stamp tesseract; then
	cmake -S src/tesseract -B "$OUT/build/tesseract" "${CMAKE_COMMON[@]}" \
		-DSW_BUILD=OFF -DBUILD_TRAINING_TOOLS=OFF -DBUILD_TESTS=OFF -DDISABLE_ARCHIVE=ON -DDISABLE_CURL=ON \
		-DDISABLE_TIFF=ON -DGRAPHICS_DISABLED=ON -DENABLE_OPENCL=OFF -DOPENMP_BUILD=OFF -DINSTALL_CONFIGS=OFF \
		-DLEPT_TIFF_RESULT=1 -DLEPT_TIFF_RESULT__TRYRUN_OUTPUT= -DLeptonica_DIR="$PREFIX/lib/cmake/leptonica" >/dev/null
	cmake --build "$OUT/build/tesseract" >/dev/null
	cmake --install "$OUT/build/tesseract" >/dev/null
	done_ tesseract
fi

"$CXX" -std=c++17 -O2 -Wall -Wextra -Werror -I"$PREFIX/include" ocr.cpp -o "$OUT/ocr" \
	-L"$PREFIX/lib" -ltesseract -lleptonica -static -s -pthread
echo "$OUT/ocr"
