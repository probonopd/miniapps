#!/bin/sh
# Host test of adding contacts to the settings. Usage: tests/settings-test.sh
set -eu
here=$(cd "$(dirname "$0")" && pwd)
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
javac -cp "$out" -Xlint:all -Werror -encoding UTF-8 -d "$out" "$here/../java/org/minicall/SettingsFile.java" "$here/SettingsFileTest.java"
java -cp "$out" org.minicall.SettingsFileTest "$out"
