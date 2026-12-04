#!/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Rebuilds data/blz.txt from the Deutsche Bundesbank's Bankleitzahlendatei (TXT format, from
# https://www.bundesbank.de/de/aufgaben/unbarer-zahlungsverkehr/serviceangebot/bankleitzahlen/download-bankleitzahlen-602592),
# which changes every three months: only the main entry of each bank code, as "BLZ;BIC;check method;short name"
# (the check method is the Bundesbank's code of how the bank's account numbers carry their check digit).
# Usage: sh tools/blz.sh URL-OR-FILE "valid from"
set -eu
here=$(cd "$(dirname "$0")/.." && pwd)
src=${1:?usage: blz.sh URL-OR-FILE "valid from"}
valid=${2:?usage: blz.sh URL-OR-FILE "valid from"}
tmp=$(mktemp)
trap 'rm -f "$tmp"' EXIT
case $src in
http*) curl -fsSL -o "$tmp" "$src" ;;
*) cp "$src" "$tmp" ;;
esac
{
	echo "# Deutsche Bundesbank, Bankleitzahlendatei valid from $valid: bank code;BIC;check method;short name (main entries)"
	# Fixed columns: BLZ 1-8, main entry flag 9, short name 108-134, BIC 140-150, check method 151-152.
	iconv -f ISO-8859-1 -t UTF-8 "$tmp" | tr -d '\r' | awk '
		substr($0, 9, 1) == "1" {
			name = substr($0, 108, 27); sub(/ +$/, "", name)
			bic = substr($0, 140, 11); sub(/ +$/, "", bic)
			print substr($0, 1, 8) ";" bic ";" substr($0, 151, 2) ";" name
		}' | sort -u
} >"$here/data/blz.txt"
wc -l "$here/data/blz.txt"
