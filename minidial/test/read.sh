#!/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Reads a photo or screenshot of an invitation on the host as the phone would, and prints what minidial makes of
# it. Usage: sh test/read.sh IMAGE [CALLING_CODE]   (needs ImageMagick; builds the host helper once)
set -eu
here=$(cd "$(dirname "$0")/.." && pwd)
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
[ -x "$here/helper/out/host/ocr" ] || "$here/helper/build.sh" host >/dev/null
sh "$here/../common/fetch.sh" "$here" >/dev/null
mkdir "$out/tessdata"
cp "$here/build/libs/deu.traineddata" "$here/build/libs/eng.traineddata" "$out/tessdata/"
j=$here/java/org/minidial
javac --release 11 -encoding UTF-8 -Xlint:all,-options -Werror -cp "$out" -d "$out" "$j/Invitation.java" "$j/Countries.java" \
	"$j/Dial.java" "$j/Words.java" "$here/test/Read.java"
# As the app does (Photo.java): upright, longer side at most 3000 px, gray, dark screens inverted.
convert "$1" -auto-orient -resize '3000x3000>' -colorspace Gray -depth 8 "$out/photo.pgm"
mean=$(convert "$out/photo.pgm" -format '%[fx:int(mean*255)]' info:)
[ "$mean" -lt 110 ] && convert "$out/photo.pgm" -negate "$out/photo.pgm"
"$here/helper/out/host/ocr" "$out/tessdata" deu+eng 3 thresholding_method=2 <"$out/photo.pgm" |
	java -cp "$out" org.minidial.Read ${2:-}
