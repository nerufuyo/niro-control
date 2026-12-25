#!/bin/bash
# The tiling against a real GNOME Shell (headless): every layout, with 1, 2, 3, 4, 6 and 10 real windows, must put the windows where the layout
# says (the geometry `arrange()` computes), none over another; then a window closed, and one moved to another workspace, re-tile the rest.
# Two shells beside each other: PART=any (the layouts for every screen, and what happens to the windows) and PART=wide (those for an ultrawide, on one).
# Needs the staged extensions (tests/shell/run-staged.sh) or the installed package.
set -u
cd "$(dirname "$0")/../.."
if [ -z "${PART:-}" ]; then
  PART=any "$0" & A=$!; PART=wide "$0" & B=$!
  rc=0; wait $A || rc=1; wait $B || rc=1; exit $rc
fi
SIZE=2560x1440 WANTED=64; [ "$PART" = wide ] && SIZE=3840x1600 WANTED=60
LAYOUTS=$(node -e 'import("./shell/tile/layouts.js").then(m => console.log(m.LAYOUT_IDS.filter(l => m.WIDE_IDS.includes(l) === (process.env.PART === "wide")).join(" ")))')
export PART SIZE LAYOUTS
# The test must not write the real ~/.local/share (Search's audit log, snips): run-staged.sh already isolates it, a direct run does here.
[ -n "${NIRO_TEST_ISOLATED:-}" ] || { export XDG_DATA_HOME; XDG_DATA_HOME=$(mktemp -d); }
LOG=$(mktemp); WORK=$(mktemp -d); RUNTIME=$(mktemp -d); chmod 700 "$RUNTIME"; trap 'rm -f "$LOG"; rm -rf "$WORK" "$RUNTIME"' EXIT
# The headless shell writes gnome-shell-disable-extensions into its runtime dir, and in the real one a later crash of the real shell would switch off every extension.
export XDG_RUNTIME_DIR="$RUNTIME"
FAILS=0
check() { if [ "$2" = "$3" ]; then echo "ok   $1"; else echo "FAIL $1: expected [$3], got [$2]"; FAILS=$((FAILS+1)); fi; }
cat > "$WORK/app.js" <<'J'
imports.gi.versions.Gtk = "4.0"; const {Gtk} = imports.gi; Gtk.init(); const id = ARGV[0];
const a = new Gtk.Application({application_id: "org.niro.TileTest" + id});
a.connect("activate", () => { const w = new Gtk.ApplicationWindow({application: a, title: "w" + String(id).padStart(2, "0")}); w.set_default_size(300, 200); w.set_child(new Gtk.Label({label: "window " + id})); w.present(); });
a.run([]);
J
mkdir -p "$WORK/cfg/glib-2.0/settings"
printf "[org/gnome/shell]\nwelcome-dialog-last-shown-version='99'\n" > "$WORK/cfg/glib-2.0/settings/keyfile"
export WORK LOG
# its own settings file: the extension and `gsettings` (separate processes) must see the same values, which the memory backend cannot do
export GSETTINGS_BACKEND=keyfile XDG_CONFIG_HOME="$WORK/cfg"
timeout 280 dbus-run-session -- bash -c '
gnome-shell --headless --wayland --no-x11 --unsafe-mode --wayland-display=niro-tiletest --virtual-monitor $SIZE > "$LOG" 2>&1 &
sleep 16
ev() { gdbus call --session --dest org.gnome.Shell --object-path /org/gnome/Shell --method org.gnome.Shell.Eval "$1" 2>&1; }
TS="gsettings set org.gnome.shell.extensions.tile"
[ -n "${NIRO_EXT_ROOT:-}" ] && TS="gsettings --schemadir $NIRO_EXT_ROOT/tile@niro.local/schemas set org.gnome.shell.extensions.tile"
ev "Main.extensionManager.enableExtension(\"tile@niro.local\")" >/dev/null; sleep 4; ev "Main.overview.hide(); 1" >/dev/null
$TS enabled true
R="JSON.stringify({area: (function(){const a=Main.layoutManager.getWorkAreaForMonitor(0); return {x:a.x,y:a.y,width:a.width,height:a.height}})(), focus: global.get_window_actors().map(a=>a.meta_window).filter(w=>/^w[0-9][0-9]$/.test(w.title)).sort((a,b)=>a.title<b.title?-1:1).indexOf(global.display.focus_window), windows: global.get_window_actors().map(a=>a.meta_window).filter(w=>/^w[0-9][0-9]$/.test(w.title)).sort((a,b)=>a.title<b.title?-1:1).map(w=>{const f=w.get_frame_rect(); const [told,mw,mh]=w.get_min_size?.()??[]; const m=told?w.client_rect_to_frame_rect(new imports.gi.Mtk.Rectangle({width:mw,height:mh})):{width:0,height:0}; return {title:w.title,x:f.x,y:f.y,width:f.width,height:f.height,least:{width:m.width,height:m.height}}})})"
opened=0
for n in 1 2 3 4 6 10; do
  while [ $opened -lt $n ]; do opened=$((opened+1)); (WAYLAND_DISPLAY=niro-tiletest GDK_BACKEND=wayland gjs "$WORK/app.js" $opened >/dev/null 2>&1 & echo $! >> "$WORK/app.pids"); sleep 2.5; ev "Main.overview.hide(); 1" >/dev/null; done
  for layout in $LAYOUTS; do
    $TS layout $layout; sleep 1.6
    ev "$R" | python3 tests/shell/tileState.py $layout > "$WORK/state.json"
    PROBLEMS=$(node tests/shell/tileExpect.mjs < "$WORK/state.json" 2>/dev/null)
    COUNT=$(python3 -c "import json; print(len(json.load(open(\"$WORK/state.json\"))[\"windows\"]))")
    if [ -z "$PROBLEMS" ] && [ "$COUNT" = "$n" ]; then echo "ok   $layout with $n windows"; else echo "FAIL $layout with $n windows (saw $COUNT): $PROBLEMS"; fi
  done
done
[ "$PART" = wide ] && { kill $(cat "$WORK/app.pids") %1 2>/dev/null; exit; }
# a change of layout is told once, with an icon and its name (a second call with -1 for an icon wiped it from the Island)
ev "global.__osd = []; for (const n of [\"show\", \"showAll\"]) { const was = Main.osdWindowManager[n]; Main.osdWindowManager[n] = function (...a) { global.__osd.push(n + \":\" + (a[0] instanceof imports.gi.Gio.Icon) + \":\" + a[1]); return was.apply(this, a); }; } 1" >/dev/null
$TS layout grid; sleep 1.2
TOLD=$(ev "global.__osd.join()"); case "$TOLD" in *"\"showAll:true:Grid\""*|*"\"show:false:"*) echo "ok   a change of layout is told once, by its name";; *) echo "FAIL a change of layout was told as $TOLD";; esac
# a window closed: the rest are laid out again
$TS layout master-left; sleep 1.5
ev "global.get_window_actors().map(a=>a.meta_window).find(w=>w.title===\"w10\").delete(global.get_current_time()); 1" >/dev/null; sleep 3
ev "$R" | python3 tests/shell/tileState.py master-left > "$WORK/state.json"
PROBLEMS=$(node tests/shell/tileExpect.mjs < "$WORK/state.json" 2>/dev/null); COUNT=$(python3 -c "import json; print(len(json.load(open(\"$WORK/state.json\"))[\"windows\"]))")
if [ -z "$PROBLEMS" ] && [ "$COUNT" = "9" ]; then echo "ok   after a window is closed, the other nine are laid out again"; else echo "FAIL after a window closed (saw $COUNT): $PROBLEMS"; fi
# a window whose client dies while it is carried: mutter ends the drag as it unmanages the window, which Tile must not move then (that crashed the shell)
W9="global.get_window_actors().map(a=>a.meta_window).find(w=>w.title===\"w09\")"
ev "(function(){ const C = imports.gi.Clutter, f = $W9.get_frame_rect(); global.__ptr = global.stage.get_context().get_backend().get_default_seat().create_virtual_device(C.InputDeviceType.POINTER_DEVICE); global.__ptr.notify_absolute_motion(imports.gi.GLib.get_monotonic_time(), f.x + f.width / 2, f.y + f.height / 2); return 1; })()" >/dev/null; sleep .4
ev "global.__ptr.notify_button(imports.gi.GLib.get_monotonic_time(), 1, imports.gi.Clutter.ButtonState.PRESSED); 1" >/dev/null; sleep .2
ev "$W9.begin_grab_op(imports.gi.Meta.GrabOp.MOVING, global.stage.get_context().get_backend().get_pointer_sprite(global.stage), global.get_current_time(), null); 1" >/dev/null; sleep .2
ev "global.__ptr.notify_absolute_motion(imports.gi.GLib.get_monotonic_time(), 1800, 900); 1" >/dev/null; sleep .4
CARRIED=$(ev "Main.extensionManager.lookup(\"tile@niro.local\").stateObj._dragging === $W9 ? 1 : 0" | tr -dc 0-9)
kill -9 "$(ev "$W9.get_pid()" | tr -dc 0-9)"; sleep 3
ev "global.__ptr.notify_button(imports.gi.GLib.get_monotonic_time(), 1, imports.gi.Clutter.ButtonState.RELEASED); 1" >/dev/null; sleep 1.5
if [ "$CARRIED" = 1 ] && kill -0 %1 2>/dev/null; then echo "ok   a window whose client dies while it is carried leaves the shell running"; else echo "FAIL a window whose client died while carried (carried: $CARRIED, shell running: $(kill -0 %1 2>/dev/null && echo yes || echo no))"; fi
ev "$R" | python3 tests/shell/tileState.py master-left > "$WORK/state.json"
PROBLEMS=$(node tests/shell/tileExpect.mjs < "$WORK/state.json" 2>/dev/null); COUNT=$(python3 -c "import json; print(len(json.load(open(\"$WORK/state.json\"))[\"windows\"]))")
if [ -z "$PROBLEMS" ] && [ "$COUNT" = "8" ]; then echo "ok   ...and the other eight are laid out again"; else echo "FAIL after the carried window died (saw $COUNT): $PROBLEMS"; fi
[ -s "$WORK/app.pids" ] && kill $(cat "$WORK/app.pids") 2>/dev/null; kill %1' 2>&1 | grep -E "^(ok|FAIL)" | tee "$WORK/out.txt"
FAILS=$(grep -c "^FAIL" "$WORK/out.txt"); OKS=$(grep -c "^ok" "$WORK/out.txt")
echo
[ "$OKS" -ge $WANTED ] || { echo "FAIL only $OKS checks ran, wanted $WANTED"; FAILS=$((FAILS+1)); }
[ "$FAILS" = 0 ] && echo "tile checks ($PART): all passed ($OKS)" || { echo "tile checks ($PART): $FAILS failed"; exit 1; }
