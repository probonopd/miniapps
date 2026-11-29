#!/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Build and sign minicam.apk without the Android SDK.
# Needs: JDK 17+ (javac, jar), apktool with a framework installed, python3 + "cryptography", curl, unzip, zip.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
b=$here/build
lib=$b/libs
. "$here/../common/apk.sh"
apk_fetch "$here"

# AAR -> classes.jar
rm -rf "$b/jars"
mkdir -p "$b/jars"
for aar in "$lib"/*.aar; do
	unzip -p "$aar" classes.jar >"$b/jars/$(basename "$aar" .aar).jar"
done
cp "$lib"/guava-*.jar "$lib"/failureaccess-*.jar "$b/jars/"
stubs=$lib/android-all-11-robolectric-6757853.jar
cp_all=$(ls "$b"/jars/*.jar | tr '\n' ':')

# The annotations only for javac: Media3's classes name them, the app does not need them at run time.
JAVAC_FLAGS=-Werror apk_compile "$b" "$stubs" 24 "${cp_all}$lib/annotation-1.3.0.jar" "$(ls "$b"/jars/*.jar | tr '\n' ' ')" "$here"/java/org/minicam/*.java \
	"$here"/../common/java/org/miniapps/ui/*.java
# FreeSans Bold, the typeface of all texts (as in minitv), as an asset.
rm -rf "$b/font"
mkdir -p "$b/font/assets/fonts"
unzip -j -q "$lib"/freefont-ttf-*.zip "*/FreeSansBold.ttf" -d "$b/font/assets/fonts"

# DEBUG=1: a debuggable minicam-debug.apk, the only kind in which the diagnostics are on (see Diagnostics.java).
if [ "${DEBUG:-0}" = 1 ]; then
	rm -rf "$b/src-debug"
	cp -r "$here/src" "$b/src-debug"
	sed -i 's|android:allowBackup="false"|android:allowBackup="false" android:debuggable="true"|' \
		"$b/src-debug/AndroidManifest.xml"
	grep -q 'android:debuggable="true"' "$b/src-debug/AndroidManifest.xml"
	apk_package "$b/src-debug" 24 "$APK_VERSION_CODE" "$APK_VERSION_NAME" "$here/minicam-debug.apk" "$b" "$here/assets" \
		"$b/font"
else
	apk_package "$here/src" 24 "$APK_VERSION_CODE" "$APK_VERSION_NAME" "$here/minicam.apk" "$b" "$here/assets" "$b/font"
fi
