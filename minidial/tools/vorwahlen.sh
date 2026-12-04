#!/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Rebuilds data/vorwahlen.txt, the German area codes (without the 0), from the Bundesnetzagentur's
# Vorwahlverzeichnis (a zip with one CSV, linked from
# https://www.bundesnetzagentur.de/DE/Fachthemen/Telekommunikation/Nummerierung/ONRufnr/Einteilung_ONB/start.html).
# The phone numbers are shown with the area code set apart (DIN 5008), and area codes have 2 to 5 digits.
# Usage: sh tools/vorwahlen.sh URL-OR-FILE
set -eu
here=$(cd "$(dirname "$0")/.." && pwd)
src=${1:?usage: vorwahlen.sh URL-OR-FILE}
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
case $src in
http*) curl -fsSL -o "$tmp/v.zip" "$src" ;;
*) cp "$src" "$tmp/v.zip" ;;
esac
unzip -q -d "$tmp" "$tmp/v.zip"
csv=$(ls "$tmp"/*.csv)
{
	echo "# Bundesnetzagentur, $(basename "$csv"): German area codes without the leading 0"
	# Inactive codes too: they are reserved and never the start of a longer one (the codes are prefix-free).
	tr -d '\r' <"$csv" | awk -F';' 'NR > 1 && $1 ~ /^[0-9]+$/ { print $1 }' | sort -u
} >"$here/data/vorwahlen.txt"
wc -l <"$here/data/vorwahlen.txt"
