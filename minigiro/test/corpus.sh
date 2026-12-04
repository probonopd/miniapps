#!/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Reads the invoice photos of test/web (fetched with test/web/fetch.sh, not in git) the way the app does, on the
# host, and compares with test/web/expected.tsv. Usage: sh test/corpus.sh [PHOTO...] (default: all photos).
set -eu
here=$(cd "$(dirname "$0")/.." && pwd)
out=$(mktemp -d)
td=$(mktemp -d)
trap 'rm -rf "$out" "$td"' EXIT
[ -x "$here/helper/out/host/ocr" ] || "$here/helper/build.sh" host >/dev/null
sh "$here/../common/fetch.sh" "$here" >/dev/null
cp "$here/build/libs/deu.traineddata" "$td/"
lib=$here/build/libs
cp="$lib/core-3.5.3.jar:$lib/android-all-11-robolectric-6757853.jar"
# The Android jar only provides the Context type Ocr names; nothing of it runs here.
javac --release 11 -encoding UTF-8 -nowarn -cp "$cp" -d "$out" "$here"/java/org/minigiro/*.java "$here/test/CorpusRun.java" \
	2>&1 | grep -v "^Note:\|UnsupportedAppUsage\|warning:\|^[0-9]* warning" || true
if [ $# -eq 0 ]; then
	set -- "$here"/test/web/photo/*.jpg
fi
# The downloaded samples' values and those of the synthetic invoices (test/web/synth.sh) in one table.
if [ -z "${EXPECTED:-}" ]; then
	EXPECTED=$out/expected.tsv
	cat "$here"/test/web/expected*.tsv >"$EXPECTED"
fi
java -cp "$out:$cp" org.minigiro.CorpusRun "$here/helper/out/host/ocr" "$td" "$here/data/blz.txt" "$EXPECTED" "$@"
