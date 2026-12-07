#!/bin/sh
# Makes the PNG icons from tessera-source.png, the drawing with a transparent background. Needs ImageMagick.
set -eu

here=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
output="$here/../../src/main/resources/app/tessera/icons"

for size in 16 24 32 48 64 128 256 512; do
    convert "$here/tessera-source.png" -filter Lanczos -resize "${size}x${size}" -strip "PNG32:$output/tessera-$size.png"
done

cp "$output/tessera-512.png" "$here/../tessera.png"
echo "Icons written to $output"
