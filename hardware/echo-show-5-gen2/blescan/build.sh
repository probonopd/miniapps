#!/bin/bash
# Build blescan.jar. Uses the Android stubs and D8 fetched by minible's build (sh minible/build.sh).
set -euo pipefail
cd "$(dirname "$0")"
LIB=../../../minible/build/libs
STUBS=$LIB/android-all-11-robolectric-6757853.jar
[ -f "$STUBS" ] || { echo "run sh minible/build.sh first, for $STUBS" >&2; exit 1; }
OUT=$(mktemp -d); trap 'rm -rf "$OUT"' EXIT
javac -Werror -Xlint:all,-options,-classfile --release 11 -cp "$STUBS" -d "$OUT" BleScan.java BleLog.java MiBeacon.java S200.java Gateway.java Client.java Recovery.java
JDK=$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")
java -cp "$LIB"/r8-*.jar com.android.tools.r8.D8 --release --min-api 21 --lib "$STUBS" --lib "$JDK" \
    --output "$OUT" "$OUT"/*.class
(cd "$OUT" && jar cf blescan.jar classes.dex)
cp "$OUT/blescan.jar" blescan.jar
