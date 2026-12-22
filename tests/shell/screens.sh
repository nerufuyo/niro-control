#!/bin/bash
# Every surface at the smallest screens Niro supports: opened in a headless shell and measured against the monitor and the dock.
#   usage: [SCREENS="1280x720 1366x768 2560x1080"] [WINDOWS=20] [OUT=<dir for pictures>] tests/shell/run-staged.sh screens
# The screens are looked at side by side, each in a shell of its own.
set -u
cd "$(dirname "$0")/../.."
[ -n "${NIRO_TEST_ISOLATED:-}" ] || { echo "run it as: tests/shell/run-staged.sh screens"; exit 1; }
export ROOT=$PWD WINDOWS="${WINDOWS:-20}" OUT="${OUT:-}"

one() {
    export SCREEN=$1 WORK; WORK=$(mktemp -d); mkdir -m 700 "$WORK/run"; export XDG_RUNTIME_DIR="$WORK/run"
    # the panel would read the settings of an installed Niro, which may be older than these pages
    mkdir "$WORK/schemas"; cp "$ROOT"/control/*.gschema.xml "$ROOT"/shell/*/schemas/*.gschema.xml "$WORK/schemas/"; glib-compile-schemas "$WORK/schemas"
    timeout 150 dbus-run-session -- bash -c '
    export WAYLAND_DISPLAY=niro-screen
    gsettings set org.gnome.shell welcome-dialog-last-shown-version "99.0" 2>/dev/null
    gnome-shell --headless --wayland --no-x11 --unsafe-mode --wayland-display=niro-screen --virtual-monitor "$SCREEN" > "$WORK/shell.log" 2>&1 & SP=$!
    ev() { gdbus call --session --dest org.gnome.Shell --object-path /org/gnome/Shell --method org.gnome.Shell.Eval "$1" 2>&1; }
    for i in $(seq 60); do sleep 0.5; ev "1" | grep -q true && break; done; sleep 3
    ev "$(< "$ROOT/tests/shell/padding.js")" > /dev/null
    E=$(ev "$(< "$ROOT/tests/shell/screens.js")"); echo "$E" | grep -q "^(true" || { echo "FAIL $SCREEN: $E"; kill $SP; exit; }
    for i in $(seq 100); do sleep 1; R=$(ev "globalThis.__screens?.done ? __screens.text : null"); echo "$R" | grep -q "SCREEN" && break
        W=$(ev "globalThis.__screens?.want ?? null")
        case "$W" in
            *windows*) gjs -m "$ROOT/tests/shell/win.js" "$WINDOWS" > /dev/null 2>&1 & ev "__screens.want = 0" > /dev/null;;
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
for s in ${SCREENS:-1280x720 1366x768 2560x1080}; do one "$s" & done > "$LOG"; wait
cat "$LOG"; ! grep -q FAIL "$LOG"
