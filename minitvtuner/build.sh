#!/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Build and sign minitvtuner.apk without the Android SDK. It compiles only against the Android stubs (no third-party
# library): the live picture comes from the system TV input framework through a TvView, not from a bundled player.
# Needs: JDK 17+ (javac, jar), apktool with a framework installed, python3 + "cryptography", curl, unzip, zip.
# Usage: sh build.sh   (MINIAPPS_KEY names the signing key; a local trial build uses keys/test-key.pem)
set -eu
here=$(cd "$(dirname "$0")" && pwd)
b=$here/build
lib=$b/libs
. "$here/../common/apk.sh"
apk_fetch "$here"

stubs=$lib/android-all-11-robolectric-6757853.jar

# The UI typeface, bundled as an asset so the app looks like minitv (Font.java loads assets/fonts/FreeSansBold.ttf).
rm -rf "$b/assets"
mkdir -p "$b/assets/assets/fonts"
unzip -j -q -o "$lib"/freefont-ttf-*.zip "*/FreeSansBold.ttf" -d "$b/assets/assets/fonts"

# Java -> classes -> dex (no extra classpath, no extra dex jars), then manifest, resources and the font into the APK.
apk_compile "$b" "$stubs" 21 "" "" "$here"/java/org/minitv/tuner/*.java
# 27 like the other mini apps: Android 14 then does not nag that the app targets an old version on every start.
APK_TARGET=27 apk_package "$here/src" 21 "$APK_VERSION_CODE" "$APK_VERSION_NAME" "$here/minitvtuner.apk" "$b" "$b/assets"
