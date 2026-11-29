#!/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Sends one request to the camera minicam shows and prints the answer, through the diagnostics of a debuggable
# build (DEBUG=1 sh build.sh). Usage: sh tools/request.sh METHOD 'PARAMS_JSON'   (ANDROID_SERIAL picks the device)
# Example: sh tools/request.sh getAudioConfig '{"audio_config":{"name":["microphone"]}}'
set -eu
method=${1:?usage: request.sh METHOD PARAMS_JSON}
params=${2:-'{}'}
adb logcat -c
# The extras go through the device's shell: quoted once more for it.
adb shell am start -n org.minicam/.MainActivity --es request "$method" \
	--es params "'$(printf '%s' "$params" | sed "s/'/'\\\\''/g")'" >/dev/null
for _ in $(seq 1 25); do
	sleep 1
	line=$(adb logcat -d -s minicam:I | grep "request: $method" || true)
	if [ -n "$line" ]; then
		echo "$line" | sed 's/.*request: //'
		exit 0
	fi
done
echo "no answer in 25 s" >&2
exit 1
