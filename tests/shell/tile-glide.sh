#!/bin/bash
# The tiling's glide in a real GNOME Shell (headless): where each tiled window is drawn on every painted frame while layouts change, alone and
# one over another, judged by tests/shell/tile-glide.py. Hermetic like dock-session.sh: its own HOME, XDG folders, runtime dir, D-Bus session,
# key-file settings and wayland socket, with only the tile extension of this checkout (plain JavaScript: no build needed).
#   usage: tests/shell/tile-glide.sh [outdir]     (NIRO_ROOT=<another checkout> to measure that one instead; exit 0 when every check passes)
set -u
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(readlink -f "${NIRO_ROOT:-$HERE/../..}"); OUT=$(readlink -f "${1:-$(mktemp -d)}"); mkdir -p "$OUT"
WORK=$(mktemp -d); trap 'rm -rf "$WORK"' EXIT
mkdir -p "$WORK"/{config,cache,home,data,run,state,share/glib-2.0/schemas}; chmod 700 "$WORK/run"
# The headless shell writes gnome-shell-disable-extensions into its runtime dir, and in the real one a later crash of the real shell would switch off every extension.
export HOME="$WORK/home" XDG_CONFIG_HOME="$WORK/config" XDG_CACHE_HOME="$WORK/cache" XDG_DATA_HOME="$WORK/data" XDG_STATE_HOME="$WORK/state" XDG_RUNTIME_DIR="$WORK/run" GSETTINGS_BACKEND=keyfile
EXT="$XDG_DATA_HOME/gnome-shell/extensions/tile@niro.local"; mkdir -p "$EXT/shared"
cp -r "$ROOT/shell/tile/." "$EXT/"; cp "$ROOT"/shell/shared/{windowGroups,snapshot,monitorManager,motionEngine}.js "$EXT/shared/"
rm -f "$EXT/schemas/gschemas.compiled"; glib-compile-schemas "$EXT/schemas"
cp "$ROOT/control/org.niro.control.gschema.xml" "$WORK/share/glib-2.0/schemas/"; glib-compile-schemas "$WORK/share/glib-2.0/schemas"
export XDG_DATA_DIRS="$WORK/share:${XDG_DATA_DIRS:-/usr/local/share:/usr/share}"
cat > "$WORK/app.js" <<'J'
imports.gi.versions.Gtk = "4.0"; const {Gtk} = imports.gi; Gtk.init(); const id = ARGV[0];
const a = new Gtk.Application({application_id: "org.niro.TileTest" + id});
a.connect("activate", () => { const w = new Gtk.ApplicationWindow({application: a, title: "w" + String(id).padStart(2, "0")}); w.set_default_size(300, 200); w.set_child(new Gtk.Label({label: "window " + id})); w.present(); });
a.run([]);
J
export WORK OUT
timeout 200 dbus-run-session -- bash -c '
gsettings set org.gnome.shell welcome-dialog-last-shown-version "'"'"'99.0'"'"'"
gsettings set org.gnome.shell enabled-extensions "['"'"'tile@niro.local'"'"']"
gnome-shell --headless --wayland --no-x11 --unsafe-mode --wayland-display=niro-tileglide --virtual-monitor 1920x1080 > "$WORK/shell.log" 2>&1 & SP=$!
sleep 14
ev() { gdbus call --session --dest org.gnome.Shell --object-path /org/gnome/Shell --method org.gnome.Shell.Eval "$1" 2>&1 | sed -E "s/^\((true|false), ?\x27?//; s/\x27?\)\$//"; }
TS="Main.extensionManager.lookup(\"tile@niro.local\").stateObj._settings"
ev "Main.overview.hide(); 1" > /dev/null
for i in 1 2 3; do (WAYLAND_DISPLAY=niro-tileglide GDK_BACKEND=wayland gjs "$WORK/app.js" $i > /dev/null 2>&1 & echo $! >> "$WORK/app.pids"); sleep 2.5; ev "Main.overview.hide(); 1" > /dev/null; done
echo "tile extension state=$(ev "Main.extensionManager.lookup(\"tile@niro.local\").state") windows=$(ev "global.get_window_actors().length") animate=$(ev "$TS.get_boolean(\"animate\")")"
ev "$TS.set_boolean(\"enabled\", true); $TS.set_string(\"layout\", \"master-left\"); 1" > /dev/null; sleep 2.5
# one row for every painted frame: the test windows in title order
ev "(function(){ const G = imports.gi.GLib; const T = global.__tg = {rows: [], on: false, label: \"\"};
  const wins = () => global.get_window_actors().filter(a => /^w[0-9][0-9]\$/.test(a.meta_window.title)).sort((a, b) => a.meta_window.title < b.meta_window.title ? -1 : 1);
  T.id = global.stage.connect(\"after-paint\", () => { if (!T.on) return; T.rows.push([G.get_monotonic_time() / 1000, T.label, wins().map(a => { const f = a.meta_window.get_frame_rect(); return [a.x, a.translation_x, f.x, f.width, a.y, a.translation_y, f.y, f.height]; })]); });
  return 1; })()" > /dev/null
L() { ev "global.__tg.label = \"$1\"; global.__tg.on = true; 1" > /dev/null; }
LAYOUT() { ev "$TS.set_string(\"layout\", \"$1\"); 1" > /dev/null; }
# windows that only change place: they move at once
L swap;       LAYOUT master-right; sleep 1.2
L back;       LAYOUT master-left; sleep 1.2
# windows that change size as well: they move when the client has drawn the new size
L resize;     LAYOUT horizontal; sleep 1.2
L unresize;   LAYOUT master-left; sleep 1.2
# another layout while the first glide still runs (the retile waits 60 ms, the glide lasts 200 ms)
L interrupt;  ev "(function(){ const s = $TS; s.set_string(\"layout\", \"master-right\"); imports.gi.GLib.timeout_add(0, 150, () => { s.set_string(\"layout\", \"horizontal\"); return false; }); return 1; })()" > /dev/null; sleep 1.5
# five layouts 110 ms apart: each placement is overtaken before its own follow-up (a window bigger than its tile is put back at the corner, 120 ms later)
L flurry;     ev "(function(){ const s = $TS; const seq = [\"master-left\", \"vertical\", \"master-right\", \"grid\", \"master-left\"]; let i = 0; imports.gi.GLib.timeout_add(0, 110, () => { s.set_string(\"layout\", seq[i++]); return i < seq.length; }); return 1; })()" > /dev/null; sleep 2
# The lock screen: GNOME disables the extension there and enables it again on unlock. The tiles stay whose they were (the third window
# made the main one, so that the tile order is not the stacking order) and nothing moves.
L promote;    ev "(function(){ const w = global.get_window_actors().map(a => a.meta_window).find(m => m.title === \"w03\"); w.activate(global.get_current_time()); imports.gi.GLib.timeout_add(0, 300, () => { Main.extensionManager.lookup(\"tile@niro.local\").stateObj._promote(); return false; }); return 1; })()" > /dev/null; sleep 1.5
L lock;       ev "(function(){ Main.sessionMode.pushMode(\"unlock-dialog\"); imports.gi.GLib.timeout_add(0, 700, () => { Main.sessionMode.popMode(\"unlock-dialog\"); return false; }); return 1; })()" > /dev/null; sleep 2.5
# Scrolling: the focus walks along the strip
FOCUS() { ev "global.get_window_actors().map(a => a.meta_window).find(m => m.title === \"$1\").activate(global.get_current_time()); 1" > /dev/null; }
FOCUS w01; sleep 1
L ribbon-in;    LAYOUT scrolling; sleep 1.5
L ribbon-right; FOCUS w03; sleep 1.5
L ribbon-left;  FOCUS w01; sleep 1.5
L ribbon-out;   LAYOUT master-left; sleep 1.5
ev "global.stage.queue_redraw(); 1" > /dev/null; sleep 0.3
ev "global.__tg.on = false; global.stage.disconnect(global.__tg.id); imports.gi.GLib.file_set_contents(\"$OUT/glide.json\", JSON.stringify(global.__tg.rows)); 1" > /dev/null
echo "SHELL_LOG_ERRORS $(grep -ciE "JS ERROR|TypeError|ReferenceError|Gjs-CRITICAL" "$WORK/shell.log")"
[ -s "$WORK/app.pids" ] && kill $(cat "$WORK/app.pids") 2>/dev/null; kill $SP; wait $SP 2>/dev/null' 2>&1 | grep -vE "Gtk-WARNING|WARNING \*\*|portal|dbus-daemon|goa-|evolution|fusermount|fuse|keyring|SSH_AUTH|discover_other|activated service|Gdk-Message|bus can|^$" | tee "$OUT/session.log"
cp "$WORK/shell.log" "$OUT/shell.log" 2>/dev/null
[ -s "$OUT/glide.json" ] || { echo "FAIL no frames were recorded"; exit 1; }
grep -q "^SHELL_LOG_ERRORS 0$" "$OUT/session.log" || { echo "FAIL the shell log holds errors (see $OUT/shell.log)"; exit 1; }
python3 "$HERE/tile-glide.py" "$OUT/glide.json"
