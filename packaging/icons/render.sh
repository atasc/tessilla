#!/bin/sh
# Makes the PNG icons from tessilla-source.png, the drawing with a transparent background. Needs ImageMagick.
set -eu

here=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
output="$here/../../src/main/resources/app/tessilla/icons"

for size in 16 24 32 48 64 128 256 512; do
    convert "$here/tessilla-source.png" -filter Lanczos -resize "${size}x${size}" -strip "PNG32:$output/tessilla-$size.png"
done

cp "$output/tessilla-512.png" "$here/../tessilla.png"
echo "Icons written to $output"
