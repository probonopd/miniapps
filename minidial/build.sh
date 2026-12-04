#!/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Build and sign minidial.apk without the Android SDK.
# Needs: JDK 17+ (javac, jar), apktool with a framework installed, python3 + "cryptography", curl, unzip, zip, and
# for the text recognition helper cmake, ninja and zig (helper/build.sh).
set -eu
here=$(cd "$(dirname "$0")" && pwd)
b=$here/build
lib=$b/libs
. "$here/../common/apk.sh"
apk_fetch "$here"

stubs=$lib/android-all-11-robolectric-6757853.jar
JAVAC_FLAGS=-Werror apk_compile "$b" "$stubs" 24 "" "" "$here"/java/org/minidial/*.java

# Tesseract's German and English models as assets; the app copies them to files for the helper.
rm -rf "$b/assets"
mkdir -p "$b/assets/assets/tessdata"
cp "$lib/deu.traineddata" "$lib/eng.traineddata" "$b/assets/assets/tessdata/"
# The German area codes, to write numbers with the area code apart (see tools/vorwahlen.sh).
cp "$here/data/vorwahlen.txt" "$b/assets/assets/"

# The helper (helper/ocr.cpp with Tesseract) as one static musl program per processor. Only lib*.so files are
# extracted at install, so it travels under that name. Phones only: ARCHS defaults to the two ARM ones.
rm -rf "$b/native"
for arch in ${ARCHS:-armv7 arm64}; do
	abi=$(apk_abi "$arch")
	mkdir -p "$b/native/lib/$abi"
	[ -x "$here/helper/out/$arch/ocr" ] || "$here/helper/build.sh" "$arch" >/dev/null
	cp "$here/helper/out/$arch/ocr" "$b/native/lib/$abi/libocr.so"
done
apk_package_abis "$here/src" 24 "$here/minidial" "$b" "$b/native" "$b/assets"
