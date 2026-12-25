# The widgets on the desktop: where they stand, what a press and a drag do, what goes while the screen is shared, and that nothing is read for one
# that a window covers.
#   MONITOR=1366x768 tests/shell/island-session.sh tests/shell/island-steps-widgets.sh <outdir>      (pictures widgets-*.png)
source "$HERE/island-steps-lib.sh"
isl_set string auto-hide "'off'"
K="$C._desktopWidgets"
ok() { [ "$2" = "$3" ] && echo "PASS $1" || echo "FAIL $1: $2, not $3"; }
to() { ev "(function(){ const [x, y] = $1; __ptr.notify_absolute_motion(imports.gi.GLib.get_monotonic_time(), x, y); return 1; })()" > /dev/null; sleep 0.15; }
button() { ev "__ptr.notify_button(imports.gi.GLib.get_monotonic_time(), ${2:-imports.gi.Clutter.BUTTON_PRIMARY}, imports.gi.Clutter.ButtonState.$1); 1" > /dev/null; sleep 0.15; }
press() { to "$1"; button PRESSED "${2:-}"; button RELEASED "${2:-}"; }
drag() { to "$1"; button PRESSED; to "$2.map((c, i) => (c + $1[i]) / 2)"; to "$2"; button RELEASED; sleep 0.5; }
# The new pointer starts in the corner that opens the overview.
ev "new imports.gi.Gio.Settings({schema_id: 'org.gnome.desktop.interface'}).set_boolean('enable-hot-corners', false); 1" > /dev/null
ev "(function(){ const {Clutter, St} = imports.gi, d = $C._daemon, H = 3600000, now = Date.now(), put = (key, value) => { d.state[key] = value; d.emit('changed', key); };
  globalThis.__ptr = global.stage.context.get_backend().get_default_seat().create_virtual_device(Clutter.InputDeviceType.POINTER_DEVICE);
  globalThis.__asked = []; globalThis.__called = [];
  $K._get = url => { __asked.push(url); return Promise.resolve(url.includes('geocoding') ? {results: [{name: 'Bandung', country: 'Indonesia', latitude: -6.9, longitude: 107.6}]} : {current: {temperature_2m: 24.4, weather_code: 61, is_day: 1}}); };
  const call = d.call.bind(d); d.call = (path, method, ...rest) => path === 'media' ? __called.push(method) : call(path, method, ...rest);
  put('reminders', [{id: 1, text: 'Call the bank', due_ms: now + 2 * H}, {id: 2, text: 'Water the plants', due_ms: now + 26 * H}, {id: 3, text: 'A third', due_ms: now + 48 * H}]);
  put('nowPlaying', {available: true, status: 'Playing', title: 'A quiet song', artist: 'Someone', identity: 'Player', art_path: '$ROOT/commercial/assets/album.png', can_go_previous: true, can_go_next: true, can_play_pause: true, length_us: 200e6, position_us: 30e6, sampled_at_ms: now, rate: 1});
  globalThis.__widget = key => $K._widgets.get(key);
  globalThis.__shown = () => [...$K._widgets].filter(([, widget]) => widget.mapped).map(([key]) => key).join(' ');
  globalThis.__says = key => { const out = [], go = a => { if (!a.visible) return; if (a instanceof St.Label) out.push(a.text); else a.get_children().forEach(go); }; go(__widget(key)); return out.join(' '); };
  globalThis.__mid = key => { const c = __widget(key); return [c.x + c.width / 2, c.y + 20]; };
  globalThis.__on = actor => { const [x, y] = actor.get_transformed_position(); return [x + actor.width / 2, y + actor.height / 2]; };
  globalThis.__box = () => [...$K._widgets.values()].filter(widget => widget.visible).map(({x, y, width, height}) => ({x, y, width, height})); return 1; })()" > /dev/null
ev "Main.overview.show(); 1" > /dev/null; sleep 1; ok "none in the overview" "$(ev "__shown()")" '""'
ev "Main.overview.hide(); 1" > /dev/null; sleep 1.5; shot widgets-shown
ok "back from it" "$(ev "$K._group.opacity")" 255
ok "all four" "$(ev "__shown()")" '"clock calendar system music"'
ok "same room at both sides and above" "$(ev "(function(){ const a = $K._area(), b = __box(), r = Math.max(...b.map(c => c.x + c.width)); return [Math.min(...b.map(c => c.x)) - a.x, a.x + a.width - r, Math.min(...b.map(c => c.y)) - a.y].join(); })()")" '"16,16,16"'
ok "none over another, none off the screen" "$(ev "(function(){ const a = $K._area(), b = __box(); return b.filter((c, i) => c.x < a.x || c.y < a.y || c.x + c.width > a.x + a.width || c.y + c.height > a.y + a.height || b.some((o, j) => j !== i && c.x < o.x + o.width && o.x < c.x + c.width && c.y < o.y + o.height && o.y < c.y + c.height)).length; })()")" 0
ev "__says('system')" | grep -qE 'Processor [0-9]+% Memory [0-9]+% Storage [0-9]+% (Battery ([0-9]+%|None)|Temperature [0-9]+°)' && echo "PASS readings" || echo "FAIL readings: $(ev "__says('system')")"
ev "__says('calendar')" | grep -qE 'Call the bank .*[0-9][0-9] Water the plants ' && echo "PASS the next two" || echo "FAIL the next two: $(ev "__says('calendar')")"
ok "nothing asked without a city" "$(ev "__asked.length")" 0
isl_set string weather-city "'bandung'"; sleep 2.5; shot widgets-weather
ev "__says('clock')" | grep -q 'Bandung 24° Light rain' && echo "PASS weather" || echo "FAIL weather: $(ev "__says('clock')")"
ok "asked once" "$(ev "__asked.length")" 2
isl_set string weather-city "''"; ev "__says('clock')" | grep -q 'Bandung' && echo "FAIL a city taken away stays" || echo "PASS no city, no weather"

# A press opens the island on that page; a button on a widget is its own.
press "__mid('system')"; sleep 1.2; shot widgets-open
ok "a press opens the page" "$(ev "$C._presentation + ' ' + $C._expanded.page.name")" '"expanded system"'
ev "$C.collapse(); 1" > /dev/null; sleep 1.2
press "__on($K._music.play)"; sleep 0.8
ok "its button alone" "$(ev "__called.join() + ' ' + $C._presentation")" '"PlayPause compact"'

# A right click asks for its settings and opens nothing here (a program in the panel's place notes what it was asked).
mkdir -p "$WORK/bin"; printf '#!/bin/sh\necho "$NIRO_PAGE $NIRO_SEARCH" > "%s/asked"\n' "$WORK" > "$WORK/bin/niro-control"; chmod +x "$WORK/bin/niro-control"
ev "imports.gi.GLib.setenv('PATH', '$WORK/bin:' + imports.gi.GLib.getenv('PATH'), true)" > /dev/null
press "__mid('system')" imports.gi.Clutter.BUTTON_SECONDARY; for _ in $(seq 20); do [ -s "$WORK/asked" ] && break; sleep 0.2; done
ok "a right click goes to the settings" "$(cat "$WORK/asked" 2>&1) $(ev "$C._presentation")" 'island widget "compact"'

# From one workspace to the next they slide along with the wallpaper, a copy on each.
ok "a copy on each workspace" "$(ev "(function(){ const a = Main.wm._workspaceAnimation; global.workspace_manager.append_new_workspace(false, 0); a._prepareWorkspaceSwitch(); const groups = a._switchData.monitors[0]._workspaceGroups;
  const copies = groups.map(group => group._background.get_children().filter(child => child.source === $K._group).length); a._finishWorkspaceSwitch(a._switchData); return copies.length > 1 && copies.every(n => n === 1); })()")" true

# A drag: to a free place, and onto another widget, which goes where it came from. It is remembered; a press after it is a press again.
drag "__mid('clock')" "__mid('system')"; shot widgets-swapped
ok "two change places" "$(ev "JSON.stringify([$K._at.clock, $K._at.system]) + $C._presentation")" '"[[-1,0],[0,0]]compact"'
ok "remembered" "$(ev "(function(){ const kept = $C._settings.get_value('widget-places').recursiveUnpack(); return ['clock', 'calendar', 'system', 'music'].map(key => kept[key].join()).join(' '); })()")" '"-1,0 0,1 0,0 -1,1"'
drag "__mid('system')" "__mid('system').map(c => c + 30)"
ok "dropped near its place, back into line" "$(ev "[__widget('system').x - $K._area().x, __widget('system').y - $K._area().y].join()")" '"16,16"'
ok "in the hand no more" "$(ev "[...$K._widgets.values()].filter(widget => widget._held).length")" 0

# While the screen is shared, what is private goes; a switch takes one away.
ev "$C._privacy.screenShare = true; $C._syncSharing(); 1" > /dev/null; sleep 0.4; shot widgets-sharing
ev "__says('calendar')" | grep -q 'Hidden while sharing' && ! ev "__says('calendar')" | grep -q 'bank' && echo "PASS private while sharing" || echo "FAIL private while sharing: $(ev "__says('calendar')")"
ok "its message is whole" "$(ev "__widget('calendar') && $K._next.get_children().filter(words => words.clutter_text.get_layout().is_ellipsized()).length")" 0
ev "$C._privacy.screenShare = false; $C._syncSharing(); 1" > /dev/null
isl_set boolean widget-music false; sleep 0.4
ok "a switch" "$(ev "__shown()")" '"clock calendar system"'

# Under every window, and read no more while one covers it.
APP='imports.gi.versions.Gtk="4.0"; const {Gtk,GLib}=imports.gi; Gtk.init(); const w=new Gtk.Window({title:"cover"}); w.maximize(); w.present(); GLib.MainLoop.new(null,false).run()'
WAYLAND_DISPLAY="niro-isl-$PPID" GDK_BACKEND=wayland gjs -c "$APP" > /dev/null 2>&1 & W=$!; echo $W >> "$WORK/pids"
for _ in $(seq 20); do [ "$(ev "global.get_window_actors().length > 0 && !$K._seen('system')")" = true ] && break; sleep 0.5; done; shot widgets-covered
ok "under the window" "$(ev "(function(){ const all = global.window_group.get_children(); return all.indexOf($K._group) < all.indexOf(global.get_window_actors()[0]); })()")" true
ev "(function(){ globalThis.__reads = 0; const read = $K._syncSystem; $K._syncSystem = function() { __reads++; read.call(this); }; return 1; })()" > /dev/null; sleep 5
ok "nothing read under it" "$(ev "__reads")" 0
kill $W; sleep 5
[ "$(ev "__reads")" -gt 0 ] && echo "PASS read again without it" || echo "FAIL read again without it"
for key in clock calendar system; do isl_set boolean widget-$key false; done
ok "all off: nothing runs" "$(ev "__shown() + $K._timer")" '"0"'
