#!/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Host tests of the advertisement decoder. Usage: sh test.sh
set -eu
here=$(cd "$(dirname "$0")" && pwd)
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
j=$here/java/org/minible
javac -Werror --release 11 -encoding UTF-8 -d "$out" "$j/Decoder.java" "$j/BtHome.java" "$j/Category.java" "$j/Linker.java" "$j/Role.java" "$j/Presence.java" "$j/Together.java" "$j/Coverage.java" "$j/Household.java" "$j/Anomaly.java" "$j/Routine.java" "$j/Motion.java" "$j/Weighers.java" "$j/Visits.java" "$here/test/MinibleTest.java"
java -cp "$out" org.minible.MinibleTest
