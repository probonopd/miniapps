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
j=$here/java/org/minimirror
javac --release 11 -encoding UTF-8 -d "$out" "$j/Picture.java" "$j/Control.java" "$here/test/MinimirrorTest.java"
java -cp "$out" org.minimirror.MinimirrorTest
# The helper on the host, for its protocol: without a camera it answers "find" with nothing.
zig=${ZIG:-$HOME/opt/zig-venv/lib/python3.13/site-packages/ziglang/zig}
"$zig" cc -Os -Wall -Wextra -Werror -o "$out/v4l2ctl" "$here/helper/v4l2ctl.c"
answer=$(printf 'nonsense\nset /nonexistent 1 2\n' | "$out/v4l2ctl")
echo "$answer" | grep -q '^err 22 unknown command$' && echo "ok   helper refuses an unknown command"
echo "$answer" | grep -q '^err 2 ' && echo "ok   helper reports a missing device"
[ "$(echo "$answer" | grep -c '^\.$')" = 2 ] && echo "ok   helper ends each answer with a dot"
