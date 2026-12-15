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
# The Echo Show runs Android 7.1 (API 25), but javac sees Android 11's classes: only a check of the dex finds a
# newer class, method or field before it crashes the helper on the device (File.toPath did). The jar is unpacked
# from the pinned platform-25 zip of minible's build. Methods that D8 backports (String.join) pass.
API25=$LIB/android-25.jar
[ -f "$LIB/platform-25_r03.zip" ] || { echo "run sh minible/build.sh first, for $LIB/platform-25_r03.zip" >&2; exit 1; }
[ -s "$API25" ] || { unzip -p "$LIB/platform-25_r03.zip" "*/android.jar" >"$API25.part" && mv "$API25.part" "$API25"; }
java -cp "$LIB"/r8-*.jar com.android.tools.r8.tracereferences.TraceReferences --check --lib "$API25" \
    --source "$OUT/classes.dex"
(cd "$OUT" && jar cf blescan.jar classes.dex)
cp "$OUT/blescan.jar" blescan.jar
