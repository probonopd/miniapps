#!/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Build and sign minimirror.apk without the Android SDK.
# Needs: JDK 17+ (javac, jar), apktool with a framework installed, python3 + "cryptography", curl, unzip, zip.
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
apk_package "$here/src" 24 "$APK_VERSION_CODE" "$APK_VERSION_NAME" "$here/minimirror.apk" "$b" "$b/font"
