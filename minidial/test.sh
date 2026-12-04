#!/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Host tests of the parts that need no device. Usage: sh test.sh
set -eu
here=$(cd "$(dirname "$0")" && pwd)
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
j=$here/java/org/minidial
# Android's own jar for org.json (Saved), which it implements in plain Java.
android=$here/build/libs/android-all-11-robolectric-6757853.jar
[ -s "$android" ] || sh "$here/../common/fetch.sh" "$here"
javac --release 11 -encoding UTF-8 -Xlint:all,-options,-classfile -Werror -cp "$out:$android" -d "$out" "$j/Invitation.java" \
	"$j/Countries.java" "$j/Dial.java" "$j/Words.java" "$j/Format.java" "$j/Saved.java" "$here/test/MinidialTest.java"
java -cp "$out:$android" org.minidial.MinidialTest "$here/data/vorwahlen.txt"
