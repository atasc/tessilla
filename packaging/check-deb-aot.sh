#!/bin/sh
# Run a locally built package after relocation, with the JVM's normal AOT fallback disabled.
set -eu
if [ "$#" -ne 1 ]; then
    echo "Usage: $0 path/to/tessilla.deb" >&2
    exit 2
fi

work=$(mktemp -d /tmp/tessilla-aot.XXXXXXXX)
trap 'rm -rf "$work"' EXIT
dpkg-deb -x "$1" "$work/root"
app="$work/root/opt/tessilla"
if [ ! -s "$app/lib/app/tessilla.aot" ]; then
    echo "The package has no AOT cache." >&2
    exit 1
fi

# Reuse the self-closing startup sequence without the user's settings, keys or shell history.
home="$work/home"
mkdir -p "$home/.config/tessilla"
touch "$home/.tessilla-aot-training"
cat > "$home/.config/tessilla/settings.json" <<'EOF'
{"version":1,"fontFamily":"","fontSize":14,"lockMinutes":15,"restoreLayout":false,
 "shortcuts":{},"checkUpdates":false,"confirmClose":false}
EOF
cd "$home"
options="-Duser.home=$home -Dtessilla.aotTraining=true -XX:AOTMode=on -Xlog:aot=info,class+load=info"
if ! env -i PATH="$PATH" HOME="$home" SHELL=/bin/sh HISTFILE= LANG=C.UTF-8 JAVA_TOOL_OPTIONS="$options" \
    xvfb-run -a timeout 60s "$app/bin/tessilla" > "$work/log" 2>&1; then
    tail -n 40 "$work/log" >&2
    exit 1
fi
for class in app.tessilla.TessillaApp app.tessilla.ui.WorkspaceView app.tessilla.terminal.ProgramOutput; do
    if ! grep -F "$class source: shared objects file" "$work/log"; then
        echo "$class was not loaded from the packaged cache." >&2
        exit 1
    fi
done
grep -F 'AOT training done' "$work/log"
