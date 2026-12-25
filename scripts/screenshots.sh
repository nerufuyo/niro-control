#!/bin/bash
# Regenerates the README screenshots in docs/images from this checkout, in a private headless GNOME Shell with an empty account: the pictures show the
# defaults, never your own settings, windows, files or meetings. Needs a build (npm run build; cargo build --release -p island-daemon).
#   usage: [OUT=<dir>] scripts/screenshots.sh
set -u
cd "$(dirname "$0")/.."
[ -n "${NIRO_TEST_ISOLATED:-}" ] || { export OUT="${OUT:-$PWD/docs/images}"; exec tests/shell/run-staged.sh ../../scripts/screenshots; }
export ROOT=$PWD OUT WORK; WORK=$(mktemp -d); trap 'rm -rf "$WORK"' EXIT
mkdir "$WORK/schemas" "$WORK/home"; cp control/*.gschema.xml shell/*/schemas/*.gschema.xml "$WORK/schemas/"; glib-compile-schemas "$WORK/schemas"
export HOME="$WORK/home" NIRO_SCHEMA_DIR="$WORK/schemas"
timeout 280 dbus-run-session -- bash -c '
export WAYLAND_DISPLAY=niro-shots
gnome-shell --headless --wayland --no-x11 --unsafe-mode --wayland-display=niro-shots --virtual-monitor 1280x720 > "$WORK/shell.log" 2>&1 & SP=$!
ev() { gdbus call --session --dest org.gnome.Shell --object-path /org/gnome/Shell --method org.gnome.Shell.Eval "$1" 2>&1; }
shot() { ev "Main.overview.hide(); 1" > /dev/null; sleep 1.5; gdbus call --session --dest org.gnome.Shell.Screenshot --object-path /org/gnome/Shell/Screenshot --method org.gnome.Shell.Screenshot.Screenshot false false "$OUT/$1.png" > /dev/null 2>&1; }
panel() { NIRO_PAGE=$1 NIRO_NOBANNER=1 GDK_BACKEND=wayland gjs -m scripts/screenshot-panel.js > /dev/null 2>&1 & P=$!; sleep 5; }
unpanel() { kill $P 2>/dev/null; wait $P 2>/dev/null; sleep 0.5; }
for i in $(seq 60); do sleep 0.5; ev "1" | grep -q true && break; done; sleep 3
# (a memory settings backend is one per process, so what the shell shows is set from inside it)
ev "(() => { const G = imports.gi.Gio, set = (id, k, v) => new G.Settings({schema_id: id}).set_string(k, v);
  for (const k of [\"picture-uri\", \"picture-uri-dark\"]) set(\"org.gnome.desktop.background\", k, \"file://$ROOT/docs/images/src/wallpaper.svg\");
  set(\"org.gnome.desktop.interface\", \"color-scheme\", \"prefer-dark\");
  global.settings.set_strv(\"favorite-apps\", [\"org.gnome.Nautilus.desktop\", \"org.mozilla.firefox.desktop\", \"org.gnome.Calendar.desktop\", \"org.gnome.TextEditor.desktop\", \"org.gnome.Software.desktop\", \"org.gnome.Settings.desktop\"]);
  for (const e of [\"island\", \"dock\", \"search\", \"tile\", \"emoji\", \"blur\", \"corners\", \"emulator\"]) Main.extensionManager.enableExtension(e + \"@niro.local\"); return 1; })()" > /dev/null
sleep 9; ev "Main.welcomeDialog?.close(); Main.overview.hide(); const d = Main.extensionManager.lookup(\"dock@niro.local\").stateObj._dockManager; for (const k of [\"auto-hide\", \"hide-when-maximized\"]) d._settings.set_boolean(k, false); 1" > /dev/null; sleep 2
S="Main.extensionManager.lookup(\"search@niro.local\").stateObj"; C="Main.extensionManager.lookup(\"island@niro.local\").stateObj._controller"
gjs -m commercial/capture/fake-player.js "$ROOT/commercial/assets/album.png" > /dev/null 2>&1 & MP=$!; sleep 2
gdbus call --session --dest org.mpris.MediaPlayer2.niro_demo --object-path /org/mpris/MediaPlayer2 --method org.mpris.MediaPlayer2.Player.Play > /dev/null 2>&1
gdbus call --session --dest org.niro.island.Daemon --object-path /org/niro/island/Daemon --method org.niro.island.Pomodoro1.Start > /dev/null 2>&1; sleep 2
ev "$C.expand(\"music\"); 1" > /dev/null; sleep 1; shot island-active; ev "$C.collapse(); 1" > /dev/null; sleep 1
ev "$S._open(); 1" > /dev/null; shot search-open; ev "$S._close(); 1" > /dev/null
kill $MP; sleep 1
for page in start home profiles look-all island about dock; do panel $page; shot panel-${page%-all}; unpanel; done
panel home
for q in "dock position" "2*pi+17" "profile"; do case "$q" in dock*) n=settings;; 2*) n=calculator;; *) n=profiles;; esac
  ev "$S._open(); $S._entry.set_text(\"$q\"); 1" > /dev/null; sleep 1; shot search-$n; ev "$S._close(); 1" > /dev/null; sleep 0.5
done
unpanel; kill $SP 2>/dev/null; wait $SP 2>/dev/null' 2> /dev/null
grep -E "JS ERROR" "$WORK/shell.log" | head -5
echo "pictures in $OUT"
