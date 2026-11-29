#!/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Build and sign minimirror.apk without the Android SDK.
# Needs: JDK 17+ (javac, jar), apktool with a framework installed, python3 + "cryptography", curl, unzip, zip, and
# zig for the control helper (ZIG, default: the one in ~/opt/zig-venv; CI installs it with pip).
set -eu
here=$(cd "$(dirname "$0")" && pwd)
b=$here/build
lib=$b/libs
. "$here/../common/apk.sh"
apk_fetch "$here"

stubs=$lib/android-all-11-robolectric-6757853.jar
JAVAC_FLAGS=-Werror apk_compile "$b" "$stubs" 24 "" "" "$here"/java/org/minimirror/*.java \
	"$here"/../common/java/org/miniapps/ui/*.java
# FreeSans Bold, the typeface of all texts (as in minitv), as an asset.
rm -rf "$b/font"
mkdir -p "$b/font/assets/fonts"
unzip -j -q "$lib"/freefont-ttf-*.zip "*/FreeSansBold.ttf" -d "$b/font/assets/fonts"

# The control helper (helper/v4l2ctl.c) as one static musl program per processor. Only lib*.so files are extracted
# at install, so it travels under that name. ARCHS: the processors to build for (CI: armv7 arm64 x86_64).
ZIG=${ZIG:-$HOME/opt/zig-venv/lib/python3.13/site-packages/ziglang/zig}
[ -x "$ZIG" ] || { echo "zig not found at $ZIG" >&2; exit 1; }
rm -rf "$b/native"
for arch in ${ARCHS:-armv7 arm64}; do
	case $arch in
	armv7) target="arm-linux-musleabihf -mcpu=generic+v7a+neon" ;;
	arm64) target=aarch64-linux-musl ;;
	x86_64) target=x86_64-linux-musl ;;
	*) echo "unknown architecture $arch" >&2; exit 1 ;;
	esac
	abi=$(apk_abi "$arch")
	mkdir -p "$b/native/lib/$abi"
	# shellcheck disable=SC2086 # the target carries its CPU flag
	"$ZIG" cc -target $target -Os -static -s -Wall -Wextra -Werror -o "$b/native/lib/$abi/libv4l2ctl.so" \
		"$here/helper/v4l2ctl.c"
done
apk_package_abis "$here/src" 24 "$here/minimirror" "$b" "$b/native" "$b/font"
