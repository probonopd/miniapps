#!/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Rebuilds src/, clean/ and photo/ from sources.txt (name|url|sha256|note).
set -eu
cd "$(dirname "$0")"
mkdir -p src clean photo

while IFS='|' read -r name url sha note; do
  [ -n "$name" ] || continue
  curl -fsSL "$url" -o "src/$name.pdf"
  got=$(sha256sum "src/$name.pdf" | cut -d' ' -f1)
  if [ "$got" != "$sha" ]; then
    echo "sha256 mismatch for $name: $got" >&2
    exit 1
  fi
  # Payment details are on page 2 for the two-page e-invoice renderings
  case $name in
    i2-*|zf-*) page=2 ;;
    *) page=1 ;;
  esac
  pdftoppm -r 300 -png -f "$page" -l "$page" -singlefile "src/$name.pdf" "clean/$name"
done < sources.txt

sh ./degrade.sh
