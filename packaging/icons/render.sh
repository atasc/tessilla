#!/bin/sh
# Renders the PNG icons from the SVG files. Needs Chrome or Chromium, and ImageMagick.
# Usage: render.sh [existing folder for temporary files]
set -eu

here=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
output="$here/../../src/main/resources/app/tessera/icons"
browser=$(command -v google-chrome || command -v chromium)
work=${1:-$(mktemp -d)}

for size in 16 24 32 48 64 128 256 512; do
    if [ "$size" -le 32 ]; then drawing=tessera-small.svg; else drawing=tessera.svg; fi
    # Browsers have a minimum window size, so the icon is drawn in a corner and cropped.
    printf '<style>body{margin:0}img{display:block;width:%spx;height:%spx}</style><img src="file://%s/%s">' \
        "$size" "$size" "$here" "$drawing" > "$work/page.html"
    "$browser" --headless --disable-gpu --no-first-run --user-data-dir="$work/profile" --allow-file-access-from-files \
        --hide-scrollbars --force-device-scale-factor=1 --default-background-color=00000000 \
        --window-size=700,700 --screenshot="$work/page.png" "file://$work/page.html" \
        < /dev/null > "$work/browser.log" 2>&1 || { cat "$work/browser.log" >&2; exit 1; }
    convert "$work/page.png" -crop "${size}x${size}+0+0" +repage -strip "PNG32:$output/tessera-$size.png"
done

cp "$output/tessera-512.png" "$here/../tessera.png"
echo "Icons written to $output. Temporary files are in $work"
