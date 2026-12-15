#!/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Build and sign minible.apk without the Android SDK.
# Needs: JDK 17+ (javac, jar), apktool with a framework installed, python3 + "cryptography", curl, unzip, zip.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
b=$here/build
lib=$b/libs
. "$here/../common/apk.sh"
apk_fetch "$here"

stubs=$lib/android-all-11-robolectric-6757853.jar
JAVAC_FLAGS=-Werror apk_compile "$b" "$stubs" 24 "" "" "$here"/java/org/minible/*.java \
	"$here"/../common/java/org/miniapps/ui/*.java
# The Echo Show runs Android 7.1 (API 25), but javac sees Android 11's classes: only a check of the dex finds a
# newer class, method or field before it crashes on the device. Methods that D8 backports (String.join) pass.
api25=$lib/android-25.jar
[ -s "$api25" ] || { unzip -p "$lib"/platform-25_r03.zip "*/android.jar" >"$api25.part" && mv "$api25.part" "$api25"; }
java -cp "$lib"/r8-*.jar com.android.tools.r8.tracereferences.TraceReferences --check --lib "$api25" \
	--source "$b/dex/classes.dex"
# FreeSans Bold, the typeface of all texts (as in minitv), as an asset.
rm -rf "$b/font"
mkdir -p "$b/font/assets/fonts"
unzip -j -q "$lib"/freefont-ttf-*.zip "*/FreeSansBold.ttf" -d "$b/font/assets/fonts"
apk_package "$here/src" 24 "$APK_VERSION_CODE" "$APK_VERSION_NAME" "$here/minible.apk" "$b" "$b/font"
