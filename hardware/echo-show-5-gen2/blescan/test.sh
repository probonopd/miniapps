#!/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Host tests of the helper's parts that need no device. Usage: sh test.sh
set -eu
here=$(cd "$(dirname "$0")" && pwd)
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
# S200 needs Android's classes only to compile: the stubs that build.sh uses.
stubs=$here/../../../minible/build/libs/android-all-11-robolectric-6757853.jar
javac -Werror -Xlint:all,-options,-classfile --release 11 -cp "$stubs" -d "$out" "$here/MiBeacon.java" "$here/S200.java" "$here/Recovery.java" \
	"$here/test/MiBeaconTest.java" "$here/test/S200Test.java"
java -cp "$out" MiBeaconTest
java -cp "$out:$stubs" S200Test
