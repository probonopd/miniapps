#!/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Regenerates photo/ from clean/ using only ImageMagick.
set -eu
cd "$(dirname "$0")"
mkdir -p photo
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

# degrade IN OUT.miff ROT PERSP_PCT BLUR LONGSIDE DARK_PCT NOISE
# Rotates, applies a keystone distortion, scales, blurs, shades (side
# gradient plus vignette) and adds noise. JPEG encoding is up to the caller.
degrade() {
  in=$1 out=$2 rot=$3 pct=$4 blur=$5 long=$6 dark=$7 noise=$8
  convert "$in" -background 'gray(205)' -rotate "$rot" +repage "$tmp/rot.miff"
  w=$(identify -format %w "$tmp/rot.miff")
  h=$(identify -format %h "$tmp/rot.miff")
  # Corners move inwards by pct percent, unevenly, like a phone held at an angle
  coords=$(awk -v w="$w" -v h="$h" -v p="$pct" 'BEGIN {
    d = p / 100.0
    printf "0,0 %d,%d  %d,0 %d,%d  %d,%d %d,%d  0,%d %d,%d",
      w*d, h*d*0.8, w, w*(1-d*0.4), h*d*0.3, w, h, w*(1-d), h*(1-d*0.6), h, w*d*0.3, h*(1-d*0.2)
  }')
  convert "$tmp/rot.miff" -virtual-pixel background -background 'gray(205)' \
    -distort Perspective "$coords" +repage \
    -resize "${long}x${long}" -blur "0x$blur" "$tmp/geo.miff"
  w=$(identify -format %w "$tmp/geo.miff")
  h=$(identify -format %h "$tmp/geo.miff")
  light=$((100 - dark))
  # Horizontal gradient: one side darker by dark percent
  convert -size "${h}x${w}" "gradient:white-gray$light" -rotate 90 +repage "$tmp/grad.miff"
  convert -size "${w}x${h}" radial-gradient:white-gray70 "$tmp/vig.miff"
  convert "$tmp/geo.miff" "$tmp/grad.miff" -compose Multiply -composite \
    "$tmp/vig.miff" -compose Multiply -composite \
    -attenuate "$noise" +noise Gaussian "$out"
}

for f in clean/*.png; do
  n=$(basename "$f" .png)
  degrade "$f" "$tmp/mild.miff" 1.5 3 0.8 3000 12 0.4
  convert "$tmp/mild.miff" -quality 85 "photo/$n-mild.jpg"
  convert "$tmp/mild.miff" -rotate 90 -quality 85 "photo/$n-rot90.jpg"
  convert "$tmp/mild.miff" -rotate 180 -quality 85 "photo/$n-rot180.jpg"
  degrade "$f" "$tmp/harsh.miff" 3 6 1.4 2400 35 0.8
  convert "$tmp/harsh.miff" -quality 70 "photo/$n-harsh.jpg"
done
