#!/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Build and sign minigiro.apk without the Android SDK.
# Needs: JDK 17+ (javac, jar), apktool with a framework installed, python3 + "cryptography", curl, unzip, zip, ar, and
# for the text recognition helper cmake, ninja and zig (helper/build.sh).
set -eu
here=$(cd "$(dirname "$0")" && pwd)
b=$here/build
lib=$b/libs
. "$here/../common/apk.sh"
apk_fetch "$here"

stubs=$lib/android-all-11-robolectric-6757853.jar
zxing=$lib/core-3.5.3.jar
JAVAC_FLAGS=-Werror apk_compile "$b" "$stubs" 24 "$zxing" "$zxing" "$here"/java/org/minigiro/*.java

# Tesseract's German model as an asset; the app copies it to a file for the helper.
rm -rf "$b/assets"
mkdir -p "$b/assets/assets/tessdata"
cp "$lib/deu.traineddata" "$b/assets/assets/tessdata/"
# The Bundesbank's bank register (bank code to BIC and name), see tools/blz.sh.
cp "$here/data/blz.txt" "$b/assets/assets/"
# OCR-B out of its Debian package (an ar archive with a tar inside).
mkdir -p "$b/assets/assets/fonts" "$b/ocrb"
(cd "$b/ocrb" && ar x "$lib"/fonts-ocr-b_*.deb && tar -xf data.tar.* ./usr/share/fonts/opentype/ocr-b/OCRB.otf)
cp "$b/ocrb/usr/share/fonts/opentype/ocr-b/OCRB.otf" "$b/assets/assets/fonts/"
rm -rf "$b/ocrb"

# The helper (helper/ocr.cpp with Tesseract) as one static musl program per processor. Only lib*.so files are
# extracted at install, so it travels under that name. Phones only: ARCHS defaults to the two ARM ones.
rm -rf "$b/native"
for arch in ${ARCHS:-armv7 arm64}; do
	abi=$(apk_abi "$arch")
	mkdir -p "$b/native/lib/$abi"
	[ -x "$here/helper/out/$arch/ocr" ] || "$here/helper/build.sh" "$arch" >/dev/null
	cp "$here/helper/out/$arch/ocr" "$b/native/lib/$abi/libocr.so"
done
# DEBUG=1: a debuggable minigiro-debug.apk, so that run-as can fetch the photos and recognized text of a misread
# invoice (files/session, cache/photo.jpg) for the host tests.
if [ "${DEBUG:-0}" = 1 ]; then
	rm -rf "$b/src-debug"
	cp -r "$here/src" "$b/src-debug"
	sed -i 's|android:allowBackup="false"|android:allowBackup="false" android:debuggable="true"|' \
		"$b/src-debug/AndroidManifest.xml"
	grep -q 'android:debuggable="true"' "$b/src-debug/AndroidManifest.xml"
	apk_package_abis "$b/src-debug" 24 "$here/minigiro-debug" "$b" "$b/native" "$b/assets"
else
	apk_package_abis "$here/src" 24 "$here/minigiro" "$b" "$b/native" "$b/assets"
fi
