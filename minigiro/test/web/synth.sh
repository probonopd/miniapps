#!/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Draws the synthetic invoices (SynthInvoices.java: GiroCodes, reminders, debt collection, two accounts, a utility
# bill) into clean/ and expected-synth.tsv, then makes the photo variants of everything in clean/ (degrade.sh).
set -eu
here=$(cd "$(dirname "$0")" && pwd)
app=$(cd "$here/../.." && pwd)
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
sh "$app/../common/fetch.sh" "$app" >/dev/null
j=$app/java/org/minigiro
javac --release 11 -encoding UTF-8 -nowarn -cp "$app/build/libs/core-3.5.3.jar" -d "$out" "$j/QrCodes.java" \
	"$j/GiroCode.java" "$j/Gray.java" "$j/Payment.java" "$j/Iban.java" "$j/Bic.java" "$j/Rf.java" "$j/Banks.java" \
	"$j/AccountCheck.java" "$here/SynthInvoices.java"
java -cp "$out:$app/build/libs/core-3.5.3.jar" org.minigiro.SynthInvoices "$app/data/blz.txt" "$here"
sh "$here/degrade.sh"
