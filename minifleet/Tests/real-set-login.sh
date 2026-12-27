#!/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: BSD-2-Clause
#
# Fleet's reader (FLLoginChange) against the real `minitunnel NAME set-login`: minitunnel's own test broker and a
# device on the loopback interface, configuration in temporary directories (Tests/Real). Never a real broker,
# device or configuration. Needs go and a built ../minitunnel/build/minitunnel.

set -eu
here=$(cd "$(dirname "$0")" && pwd)
tunnel=$(cd "$here/../../minitunnel" && pwd)
[ -x "$tunnel/build/minitunnel" ] || { echo "build $tunnel/build/minitunnel first (gmake in minifleet does)" >&2; exit 1; }
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
# The harness uses minitunnel's internal packages, which Go lets only files of that module import: it is laid
# over the module for this run instead of being written into it.
printf '{"Replace": {"%s": "%s"}}\n' "$tunnel/cmd/minitunnel/fleet_harness_test.go" "$here/Real/fleet_harness_test.go" > "$work/overlay.json"
cd "$tunnel"
FLEET_REAL_MINITUNNEL="$tunnel/build/minitunnel" \
FLEET_READER_COMMAND="cd '$here/..' && gnustep-tests Tests/Real/t_FLLoginReal.m" \
  GOTOOLCHAIN=local go test -count=1 -overlay "$work/overlay.json" -run '^TestFleetReader$' -v ./cmd/minitunnel
# gnustep-tests leaves its log where it was started.
grep -q "Failed test" "$here/../tests.log" && { echo "FAILED, see $here/../tests.log" >&2; exit 1; }
grep -E "Passed|Dashed" "$here/../tests.sum"
