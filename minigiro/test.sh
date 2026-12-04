#!/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Host tests of the parts that need no device. Usage: sh test.sh
set -eu
here=$(cd "$(dirname "$0")" && pwd)
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
j=$here/java/org/minigiro
# ZXing (fetched by build.sh) for the QR code round trip.
zxing=$here/build/libs/core-3.5.3.jar
[ -s "$zxing" ] || sh "$here/../common/fetch.sh" "$here"
javac --release 11 -encoding UTF-8 -Xlint:all,-options -Werror -cp "$zxing" -d "$out" "$j/QrCodes.java" "$j/Iban.java" "$j/Bic.java" "$j/Rf.java" \
	"$j/Payment.java" "$j/GiroCode.java" "$j/Page.java" "$j/InvoiceReader.java" "$j/Evidence.java" \
	"$j/TransferForm.java" "$j/Gray.java" "$j/Zoom.java" "$j/Banks.java" "$j/Redact.java" "$j/InvoiceList.java" "$j/Orientation.java" "$j/Labels.java" "$j/Dates.java" "$j/EInvoice.java" "$here/test/EInvoiceTest.java" "$here/test/IbanCountryTest.java" "$j/AccountCheck.java" "$here/test/AccountCheckTest.java" "$here/test/MinigiroTest.java"
java -cp "$out" org.minigiro.AccountCheckTest "$here/test/accounts.txt"
java -cp "$out" org.minigiro.EInvoiceTest
java -cp "$out" org.minigiro.IbanCountryTest
java -cp "$out:$zxing" org.minigiro.MinigiroTest "$here/data/blz.txt"
