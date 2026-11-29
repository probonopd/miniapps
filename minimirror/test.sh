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
javac --release 11 -encoding UTF-8 -d "$out" "$here/java/org/minimirror/Picture.java" "$here/test/MinimirrorTest.java"
java -cp "$out" org.minimirror.MinimirrorTest
