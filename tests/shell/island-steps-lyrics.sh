# The lyrics' timing for one song, with a real pointer and island-daemon: a right click opens the row under the lines, a click on a line
# says it is sung now, Earlier and Later move by half a second, and the song keeps it. The words come from the cache: nothing is looked up.
#   DAEMON=target/debug/island-daemon tests/shell/island-session.sh tests/shell/island-steps-lyrics.sh <outdir>      (pictures lyrics-*.png)
source "$HERE/island-steps-lib.sh"
isl_set string auto-hide "'off'"
gsettings set org.gnome.desktop.interface enable-hot-corners false   # the pointer starts in one
ok() { [ "$2" = "$3" ] && echo "PASS $1" || echo "FAIL $1: $2, not $3"; }
python3 - "$XDG_CACHE_HOME/island/lyrics" <<'PY'
import json, os, sys
# commercial/capture/fake-player.js's song, named as `cache_path` in media/lyrics.rs does
key = '\x1f'.join(['Nightfall Collective', 'Glass Hours', 'Midnight Signal', '213'])
h = 0xcbf29ce484222325
for byte in ('2' + key).encode(): h = (h ^ byte) * 0x100000001b3 % 2 ** 64
words = ['The city hums in silver light', 'We count the hours made of glass', 'And every window holds the night', 'Until the morning lets us pass', '']
lines = [{'time_ms': 6000 + 4000 * i, 'text': words[i % 5] and f'{words[i % 5]} {i}'} for i in range(50)]
os.makedirs(sys.argv[1], exist_ok=True)
json.dump({'track': key, 'status': 'synced', 'lines': lines}, open(f'{sys.argv[1]}/{h:016x}.json', 'w'))
PY
start_player; sleep 2; PLAY Play; sleep 1
ev "$C.expand('music'); $C._expanded.pageNamed('music')._toggleMode('lyrics'); 1" > /dev/null; sleep 2
P="$C._expanded.pageNamed('music')._lyricsPane"
ev "globalThis.__click = (actor, button) => { const {GLib, Clutter} = imports.gi, now = () => GLib.get_monotonic_time();
  const p = globalThis.__ptr ??= global.stage.context.get_backend().get_default_seat().create_virtual_device(Clutter.InputDeviceType.POINTER_DEVICE);
  const [x, y] = actor.get_transformed_position(), [w, h] = actor.get_transformed_size(); [0, 1].forEach(i => p.notify_absolute_motion(now(), x + Math.min(w / 2, 60) + i, y + h / 2));
  [[150, 'PRESSED'], [230, 'RELEASED']].forEach(([ms, state]) => GLib.timeout_add(0, ms, () => { p.notify_button(now(), button, Clutter.ButtonState[state]); return false; })); }; 1" > /dev/null
click() { ev "__click($1, imports.gi.Clutter.BUTTON_${2:-PRIMARY}); 1" > /dev/null; sleep 0.8; }
shift_ms() { ev "$C._daemon.state.lyrics.shift_ms"; }
# The buttons of the row, by what they say.
B() { echo "$P._timing.get_children().find(b => (b.label || b.accessible_name) === '$1')"; }
ok "the song's lines are there, as they came" "$(ev "$C._daemon.state.lyrics.status + ' ' + $P._rows.length + ' ' + $P._timing.visible")" '"synced 51 false"'
shot lyrics-before
click "$P._rows[$P._current]" SECONDARY; sleep 0.6
ok "a right click opens the row, and seeks nowhere" "$(ev "$P._timing.visible + ' ' + $C._presentation")" '"true expanded"'
shot lyrics-timing
ok "all of it in sight" "$(ev "(function(){ const [x, y] = $P.get_transformed_position(), [w, h] = $P.get_transformed_size(); return $P._timing.get_children().every(c => { const [cx, cy] = c.get_transformed_position(), [cw, ch] = c.get_transformed_size(); return cx >= x && cy >= y && cx + cw <= x + w + 0.5 && cy + ch <= y + h + 0.5; }); })()")" true
click "$(B Later)"; click "$(B Later)"; ok "Later twice" "$(shift_ms)" 1000
click "$(B Earlier)"; ok "Earlier" "$(shift_ms)" 500
ev "globalThis.__next = $P._current + 1; while (!$P._lines[__next].text) __next++; 1" > /dev/null
click "$P._rows[__next]"; sleep 0.5
ok "the line clicked is the one sung" "$(ev "($P._current === __next) + ' ' + ($C._daemon.state.lyrics.shift_ms < 500)")" '"true true"'
ok "and the row says by how much" "$(ev "/^\u2212[0-9.]+ s$/.test($P._shiftLabel.text)")" true
sleep 0.5; shot lyrics-aligned
KEPT=$(shift_ms)
# Another program restarts island-daemon: the song plays on, its lines where they were put.
gdbus call --session --dest org.freedesktop.DBus --object-path /org/freedesktop/DBus --method org.freedesktop.DBus.GetConnectionUnixProcessID org.niro.island.Daemon | grep -oE '[0-9]+\b' | tail -1 | xargs kill; sleep 1
ev "$C._daemon.start(); 1" > /dev/null; sleep 3
gdbus call --session --dest org.freedesktop.DBus --object-path /org/freedesktop/DBus --method org.freedesktop.DBus.GetConnectionUnixProcessID org.niro.island.Daemon | grep -oE '[0-9]+\b' | tail -1 >> "$WORK/pids"
ok "the song keeps it" "$(shift_ms)" "$KEPT"
ok "the first line too" "$(ev "$C._daemon.state.lyrics.lines[0].time_ms")" "$((6000 + KEPT))"
click "$P._rows[$P._current]" SECONDARY
click "$(B 'Back to the timing it came with')"; ok "and gives it back" "$(shift_ms)" 0
click "$(B 'Close the timing')"; ok "the row closes" "$(ev "$P._timing.visible")" false
