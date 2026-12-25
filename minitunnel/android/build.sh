#!/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Build and sign minitunnel.apk, for devices without root, without the Android SDK.
# Needs: JDK 17+ (javac, jar), apktool with a framework installed, python3 + "cryptography", curl, zip, Go.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
b=$here/build
lib=$b/libs
# common/apk.sh takes the repository to be the parent of $here, which for this app is one level further up.
app=$here
here=$(dirname "$app")
. "$here/../common/apk.sh"
apk_fetch "$app"
stubs=$lib/android-all-14-robolectric-10818077.jar

rm -rf "$b/native"
for arch in ${ARCHS:-armv7 arm64}; do
	abi=$(apk_abi "$arch")
	mkdir -p "$b/native/lib/$abi"
	# CI builds the Go binaries in a job of its own and drops them here, so the APK job needs no Go (as minicall does).
	[ -x "$here/build/minitunnel-$arch" ] || make -C "$here" "build/minitunnel-$arch"
	cp "$here/build/minitunnel-$arch" "$b/native/lib/$abi/libminitunnel.so"
done

# Wireless debugging needs Android 11 (API 30), but apktool raises targetSdk to minSdk, and that has to be 27 here and
# in minitv for minitv to reach the gateway's socket (common/apk.sh).
JAVAC_FLAGS=-Werror apk_compile "$b" "$stubs" 28 "" "" "$app"/java/org/minitunnel/*.java
APK_TARGET=27 apk_package_abis "$app/src" 27 "$app/minitunnel" "$b" "$b/native"
