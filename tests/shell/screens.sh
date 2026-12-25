#!/bin/bash
# Every surface at the smallest screens Niro supports: opened in a headless shell and measured against the monitor and the dock.
#   usage: [SCREENS="1280x720 3840x2160@2 3840x2160@2p"] [WINDOWS=20] [OUT=<dir for pictures>] [ONLY="dock|search"] tests/shell/run-staged.sh screens
# @2: at a scale of 200%; @2p: as GNOME 46 to 49 do that, in the display's own pixels; 2560x1080+1920x1080: two displays, the first the main one.
# Three at a time, each in a shell of its own (more fill a small graphics card: its programs then stop).
set -u
cd "$(dirname "$0")/../.."
[ -n "${NIRO_TEST_ISOLATED:-}" ] || { echo "run it as: tests/shell/run-staged.sh screens"; exit 1; }
export ROOT=$PWD WINDOWS="${WINDOWS:-20}" OUT="${OUT:-}" ONLY="${ONLY:-.}"

one() {
    export SCREEN=$1 WORK; WORK=$(mktemp -d); mkdir -m 700 "$WORK/run"; export XDG_RUNTIME_DIR="$WORK/run"
    # the panel would read the settings of an installed Niro, which may be older than these pages
    mkdir "$WORK/schemas"; cp "$ROOT"/control/*.gschema.xml "$ROOT"/shell/*/schemas/*.gschema.xml "$WORK/schemas/"; glib-compile-schemas "$WORK/schemas"
    timeout 420 dbus-run-session -- bash -c '
    export WAYLAND_DISPLAY=niro-screen; M=${SCREEN%@*}
    gsettings set org.gnome.shell welcome-dialog-last-shown-version "99.0" 2>/dev/null
    gnome-shell --headless --wayland --no-x11 --unsafe-mode --wayland-display=niro-screen --virtual-monitor ${M//+/ --virtual-monitor } > "$WORK/shell.log" 2>&1 & SP=$!
    ev() { gdbus call --session --dest org.gnome.Shell --object-path /org/gnome/Shell --method org.gnome.Shell.Eval "$1" 2>&1; }
    for i in $(seq 60); do sleep 0.5; ev "1" | grep -q true && break; done; sleep 3
    S=${SCREEN#*@}; [[ $S = *p ]] && L=physical || L=logical
    [[ $SCREEN = *@* ]] && { gdctl set -l $L --logical-monitor --primary --monitor "$(gdctl show | grep -oP "Monitor \K\S+" | head -1)" --scale "${S%p}" > /dev/null || echo "FAIL $SCREEN: no such scale"; sleep 2; }
    ev "$(< "$ROOT/tests/shell/padding.js")" > /dev/null; ev "globalThis.__screen = {name: \"$SCREEN\", shots: ${#OUT} > 0, only: /${ONLY:-.}/}" > /dev/null
    E=$(ev "$(< "$ROOT/tests/shell/screens.js")"); echo "$E" | grep -q "^(true" || { echo "FAIL $SCREEN: $E"; kill $SP; exit; }
    while [ $SECONDS -lt 300 ]; do sleep 0.2; R=$(ev "globalThis.__screens?.done ? __screens.text : null"); echo "$R" | grep -q "SCREEN" && break
        W=$(ev "globalThis.__screens?.want ?? null")
        case "$W" in
            *windows*) GSK_RENDERER=cairo gjs -m "$ROOT/tests/shell/win.js" "$WINDOWS" > /dev/null 2>&1 & ev "__screens.want = 0" > /dev/null;;
            *panel*) NIRO_SCHEMA_DIR="$WORK/schemas" NIRO_NOBANNER=1 niro-control > "$WORK/panel.log" 2>&1 & ev "__screens.want = 0" > /dev/null;;
            *shot*) n=$(ev "__screens.name" | grep -oP "[a-z]+(?=\\\\*\"+)" | tail -1)
                [ -n "$OUT" ] && gdbus call --session --dest org.gnome.Shell.Screenshot --object-path /org/gnome/Shell/Screenshot --method org.gnome.Shell.Screenshot.Screenshot false false "$OUT/$SCREEN-$n.png" > /dev/null 2>&1
                ev "__screens.want = 0" > /dev/null;;
        esac
    done
    printf "%b\n" "$(echo "$R" | sed -E "s/^\(true, .//; s/.\)\$//; s/^\"//; s/\"\$//; s/\\\\\\\\n/\\\\n/g")"
    grep -q "SCREEN" <<< "$R" || { echo "FAIL $SCREEN: no answer"; ev "globalThis.__screens?.at"; }
    kill $(jobs -p) 2>/dev/null; wait $SP 2>/dev/null' 2> /dev/null
    grep -E "JS ERROR" "$WORK/shell.log" | grep -v "Extension.*no longer" | sed "s/^/FAIL $1: /" | head -5
    [ -n "$OUT" ] && cp "$WORK/panel.log" "$OUT/$1-panel.log" 2>/dev/null; rm -rf "$WORK"
}
LOG=$(mktemp); trap 'rm -f "$LOG"' EXIT
for s in ${SCREENS:-1280x720 1366x768 1920x1080 2560x1080+1920x1080 1080x1920 3840x2160@2 3840x2160@2p}; do
    while [ "$(jobs -rp | wc -l)" -ge 3 ]; do wait -n; done; one "$s" & done > "$LOG"; wait
cat "$LOG"; ! grep -q FAIL "$LOG"
