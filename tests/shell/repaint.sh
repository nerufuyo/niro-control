#!/bin/bash
# How much of the screen GNOME Shell draws again for a small change, in a headless one with the blur of whole windows, the glass island and
# the rounded corners on: a spinner in a window redraws the spinner, not the blur behind the window nor the island's glass; what does change
# behind a blur or under the glass still reaches all of it at once; no window preview is filtered while the overview moves; and the glass of
# the island and of the circles beside it stays put while the island opens, so it is blurred once and not on every frame.
# The island has a circle on each side all along, whose glass overlaps its own: the two must not take turns at redrawing each other.
# It counts redrawn areas, not milliseconds, so a busy computer does not change the result. Run: tests/shell/run-staged.sh repaint
set -u
cd "$(dirname "$0")/../.."
[ -n "${NIRO_TEST_ISOLATED:-}" ] || { echo "run it with tests/shell/run-staged.sh repaint"; exit 1; }
WORK=$(mktemp -d); trap 'rm -rf "$WORK"' EXIT
# A window titled by its first argument, with a 24 px square that changes colour on every frame, at the place the others give.
cat > "$WORK/spinner.js" <<'J'
imports.gi.versions.Gtk = '4.0'; const {GLib, Gtk} = imports.gi; Gtk.init();
const [title, x, y] = ARGV, fixed = new Gtk.Fixed(), dot = new Gtk.DrawingArea({content_width: 24, content_height: 24});
dot.set_draw_func((_dot, cr) => { cr.setSourceRGB(GLib.get_monotonic_time() / 1e6 % 1, 0.5, 0.5); cr.paint(); cr.$dispose(); });
fixed.put(dot, Number(x), Number(y)); new Gtk.Window({title, default_width: 300, default_height: 300, child: fixed, decorated: false}).present();
dot.add_tick_callback(() => { dot.queue_draw(); return true; }); new GLib.MainLoop(null, false).run();
J
cat > "$WORK/probe.js" <<'J'
(function () {
    const {GLib, Mtk} = imports.gi;
    const ext = name => Main.extensionManager.lookup(`${name}@niro.local`).stateObj;
    ext('blur').getSettings('org.gnome.shell.extensions.blur-my-shell.applications').set_boolean('blur', true);
    ext('island').getSettings().set_string('island-theme', 'glass');
    const win = title => global.get_window_actors().map(a => a.meta_window).find(w => w.title === title);
    const P = globalThis.__repaint = {clips: [], on: false};
    global.stage.connect('paint-view', (_stage, _view, clip) => {
        if (!P.on)
            return;
        const rects = [], it = new Mtk.RegionIterator();
        for (it.init(clip); !it.at_end(); it.next())
            rects.push([it.rectangle.x, it.rectangle.y, it.rectangle.width, it.rectangle.height]);
        P.clips.push(rects);
    });
    P.place = (title, x, y, width, height) => { const w = win(title); w.move_resize_frame(true, x, y, width, height); w.raise(); };
    // Of the frames just drawn, how many percent drew at least half of this rectangle again.
    P.share = ([x, y, width, height]) => {
        const drawn = clip => clip.reduce((sum, [cx, cy, cw, ch]) => sum +
            Math.max(0, Math.min(cx + cw, x + width) - Math.max(cx, x)) * Math.max(0, Math.min(cy + ch, y + height) - Math.max(cy, y)), 0);
        return P.clips.length < 20 ? `only ${P.clips.length} frames`
            : Math.round(100 * P.clips.filter(clip => drawn(clip) > width * height / 2).length / P.clips.length);
    };
    P.frame = title => { const r = win(title).get_frame_rect(); return [r.x, r.y, r.width, r.height]; };
    const C = ext('island')._controller, place = ({stageX, stageY, width, height}) => [stageX, stageY, width, height];
    P.glass = () => place(C._island._backdrop._rect);
    P.circle = () => place(C._circles._slots.left.glass._rect);
    C._liveThings = () => ['focus', 'recording'];
    C._syncCircles();
    // Something small beside the left circle, under its glass's frame but not under the island's, that changes now and then.
    P.blink = () => {
        const dot = new imports.gi.St.Widget({style: 'background: red', width: 6, height: 6}), {x} = C._circles._slots.left.glass._frameRect();
        Main.uiGroup.add_child(dot);
        dot.set_position(Math.ceil(x) + 2, 34);
        P.beside = Math.floor(C._island._backdrop._frameRect().x - dot.x - dot.width);
        P.blinks = GLib.timeout_add(0, 400, () => { dot.opacity = 255 - dot.opacity; return true; });
    };
    // Every frame of the overview's way in and out: how many filtered previews, and how many stood still and were not.
    P.watchOverview = () => {
        P.moving = P.still = P.filteredMoving = P.filteredStill = 0;
        const filters = actor => [...actor.windowContainer?.get_first_child()?.get_effects() ?? [], ...actor.get_children().flatMap(filters)];
        global.stage.connect('after-paint', () => {
            const still = Number.isInteger(Main.overview._overview.controls._stateAdjustment.value);
            const on = filters(Main.layoutManager.overviewGroup).filter(effect => effect.enabled).length;
            if (still && Main.overview.visible) { P.still++; P.filteredStill += on ? 1 : 0; } else if (!still) { P.moving++; P.filteredMoving += on ? 1 : 0; }
        });
    };
    // Where the island's glass and that of a circle beside it lay, each new place blurred anew.
    P.places = {island: new Set(), circle: new Set()};
    P.watchOpening = () => {
        const glasses = {island: C._island._backdrop, circle: C._circles._slots.left.glass};
        global.stage.connect('after-paint', () => Object.entries(glasses).forEach(([name, {_rect}]) => _rect && P.places[name].add(Object.values(_rect).join())));
    };
    return 1;
})()
J
export WORK GSETTINGS_BACKEND=keyfile   # read by the shell as it starts; in the scratch XDG_CONFIG_HOME of run-staged.sh
timeout 110 dbus-run-session -- bash -c '
gsettings set org.gnome.shell welcome-dialog-last-shown-version "99.0"
gsettings set org.gnome.shell enabled-extensions "[\"blur@niro.local\", \"corners@niro.local\", \"island@niro.local\"]"
gnome-shell --headless --wayland --no-x11 --unsafe-mode --wayland-display=niro-repaint --virtual-monitor 1600x900 > "$WORK/shell.log" 2>&1 & SP=$!; PIDS=$SP
ev() { gdbus call --session --dest org.gnome.Shell --object-path /org/gnome/Shell --method org.gnome.Shell.Eval "$1" 2>&1 | grep -oP "\x27\K.*(?=\x27)" | tr -d "\\\\\""; }
until_true() { for _ in $(seq 60); do [ "$(ev "$1")" = true ] && return; sleep 0.5; done; }
C="Main.extensionManager.lookup(\"island@niro.local\").stateObj._controller"
until_true "Main.overview.hide(); Boolean($C._compact && $C._warmedAt !== undefined)"
ev "$(< "$WORK/probe.js")" > /dev/null
window() { WAYLAND_DISPLAY=niro-repaint GDK_BACKEND=wayland gjs "$WORK/spinner.js" "$@" > /dev/null 2>&1 & PIDS="$PIDS $!"; until_true "global.get_window_actors().some(a => a.meta_window.title === \"$1\")"; sleep 1; }
# record <name> <rectangle>: half a second to settle, two of frames
record() { sleep 0.5; ev "__repaint.clips = []; __repaint.on = true; 1" > /dev/null; sleep 2; echo "$1=$(ev "__repaint.on = false; __repaint.share(__repaint.$2)")"; }
window low 200 0
ev "__repaint.place(\"low\", 400, 40, 800, 700); 1" > /dev/null
record own_blur "frame(\"low\")"; record own_glass "glass()"
ev "__repaint.blink(); 1" > /dev/null; echo "beside=$(ev "__repaint.beside")"
record turns "glass()"; record turns_circle "circle()"; ev "imports.gi.GLib.source_remove(__repaint.blinks); 1" > /dev/null
ev "__repaint.place(\"low\", __repaint.circle()[0] - 200, 40, 800, 700); 1" > /dev/null
record under_circle "circle()"
ev "__repaint.place(\"low\", 400, 40, 800, 700); 1" > /dev/null
ev "$C.expand(\"calendar\"); 1" > /dev/null; sleep 1.5
record under_glass "glass()"
ev "$C.collapse(); __repaint.watchOpening(); 1" > /dev/null; sleep 1.5
ev "Object.values(__repaint.places).forEach(each => each.clear()); $C.expand(\"calendar\"); 1" > /dev/null; sleep 1.5
echo "opening=$(ev "Object.values(__repaint.places).map(each => each.size > 1 && each.size <= 3).join()")"; echo "places=$(ev "Object.values(__repaint.places).map(each => each.size).join()")"
ev "$C.collapse(); 1" > /dev/null; sleep 1
window top 400 400
ev "__repaint.place(\"top\", 500, 60, 600, 600); 1" > /dev/null
record behind_blur "frame(\"top\")"
kill ${PIDS##* }; sleep 1   # closed while it draws: nothing of its blur may run after it
ev "__repaint.watchOverview(); Main.overview.show(); 1" > /dev/null; sleep 2; ev "Main.overview.hide(); 1" > /dev/null; sleep 1.5
echo "overview=$(ev "[__repaint.moving > 5, __repaint.filteredMoving, __repaint.still > 5, __repaint.filteredStill > 0].join()")"
echo "errors=$(grep -cE "JS ERROR|TypeError|ReferenceError" "$WORK/shell.log")"
kill $PIDS 2>/dev/null; wait $SP 2>/dev/null' 2>/dev/null > "$WORK/out"
cat "$WORK/out"; [ -n "${NIRO_REPAINT_LOG:-}" ] && cp "$WORK/shell.log" "$NIRO_REPAINT_LOG"
rc=0
check() { local got; got=$(grep "^$2=" "$WORK/out" | cut -d= -f2); if [ "$got" "$3" "$4" ] 2>/dev/null; then echo "ok   $1"; else echo "FAIL $1 (got: ${got:-nothing}, want $3 $4)"; rc=1; fi; }
check "a spinner does not blur again what is behind its own window" own_blur -lt 25
check "a spinner away from the island does not blur the island's glass again" own_glass -lt 25
check "(what changes beside the circle is not under the island's glass)" beside -gt 0
check "the glass of the island and of a circle do not take turns at redrawing each other, seen on the island" turns -lt 25
check "... and on the circle" turns_circle -lt 25
check "what changes under the glass of a circle shows in all of it within two frames" under_circle -gt 40
check "what changes under the glass shows in all of it within two frames" under_glass -gt 40
check "what changes behind a blurred window that draws too shows in all of its blur within two frames" behind_blur -gt 40
check "the glass of the island and of its circles lies in three places at most while the island opens" opening = "true,true"
check "window previews are filtered only while the overview stands still" overview = "true,0,true,true"
check "no errors in the shell's log" errors -eq 0
exit $rc
