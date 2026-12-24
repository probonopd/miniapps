#!/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Build and sign minikeys.apk without the Android SDK.
# Needs: JDK 17+ (javac, jar), apktool with a framework installed, python3 + "cryptography", curl, zip.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
b=$here/build
lib=$b/libs
. "$here/../common/apk.sh"
apk_fetch "$here"
stubs=$lib/android-all-11-robolectric-6757853.jar

JAVAC_FLAGS=-Werror apk_compile "$b" "$stubs" 21 "" "" "$here"/java/org/minikeys/*.java
apk_package "$here/src" 21 "$APK_VERSION_CODE" "$APK_VERSION_NAME" "$here/minikeys.apk" "$b"
