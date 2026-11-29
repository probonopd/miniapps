#!/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Host tests of the parts that need no device. Usage: sh test.sh (after sh build.sh, which fetches the jars).
set -eu
here=$(cd "$(dirname "$0")" && pwd)
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
# org.json and android.util.Base64 from the Android jar, Media3 for G711's reader: what build.sh fetches and unpacks.
android=$here/build/libs/android-all-11-robolectric-6757853.jar
cp=$(ls "$here"/build/jars/*.jar | tr '\n' ':')$here/build/libs/annotation-1.3.0.jar:$android
j=$here/java/org/minicam
javac --release 11 -encoding UTF-8 -cp "$cp" -d "$out" "$j/LoginSignature.java" "$j/RelayStream.java" "$j/CloudException.java" \
	"$j/Wake.java" "$j/Cloud.java" "$j/Http.java" "$j/Tls.java" "$j/G711.java" "$j/Ptz.java" "$j/DayNight.java" "$j/VideoQuality.java" "$j/Microphone.java" "$j/Diagnostics.java" "$here/../common/java/org/miniapps/ui/Ui.java" "$here/test/MinicamTest.java"
java -cp "$out:$cp" org.minicam.MinicamTest
