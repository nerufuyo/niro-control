# A pointer that rests on the dock: no frame is asked for while nothing moves, the icons sit exactly on their Gaussian, and they follow when
# the row changes under the resting pointer (an icon more, an icon less) though no motion event tells of it. And no bump is left behind
# where the dock hears nothing of the pointer, nor is a new icon's own animation written over. Sourced by dock-session.sh:
#   tests/shell/dock-session.sh shell/dock tests/shell/dock-parked-steps.sh <outdir>      (prints ok/FAIL lines and DOCK_PARKED_FAILS n)
HERE_STEPS=$(dirname "$STEPS")
T="global.__t"
E() { ev "$1"; }
FAILS=0
ok() { if [ "$2" = 1 ]; then echo "ok   $1"; else echo "FAIL $1 ($3)"; FAILS=$((FAILS + 1)); fi; }
sleep 4
E "eval(imports.byteArray.toString(imports.gi.Gio.File.new_for_path('$HERE_STEPS/dock-helper.js').load_contents(null)[1]))" > /dev/null
E "$T.out = '$OUT'; $T.patch(); 1" > /dev/null
DS="Main.extensionManager.lookup('dock@niro.local').stateObj.getSettings()"
E "$DS.set_int('icon-size', 60); $DS.set_boolean('auto-hide', false); $DS.set_boolean('magnification-enabled', true); 1" > /dev/null
sleep 2
M 500 500; sleep .3; M 500 500; sleep .3   # (the first motion of a virtual pointer lands on the top edge and opens the overview)
E "Main.overview.hide(); 1" > /dev/null; sleep 1.5
# the largest |scale - Gaussian| over the icons, for the pointer where it is now, from the dock's own numbers
ERR="(function(){ const m = $T.mag(), b = $T.box(), [px] = global.get_pointer(), dx = b.get_position()[0], sg = m._falloffDistance * 0.62;
  return Math.max(...b.get_children().map(c => { const d = c.get_position()[0] + c.get_width() / 2 - (px - dx);
    return Math.abs(c.scale_x - (1 + (m._maxScale - 1) * Math.exp(-(d * d) / (2 * sg * sg)))); })).toFixed(4); })()"
FRAMES() { E "$T.reset(); $T.mark = $T.now(); 1" > /dev/null; sleep 2; E "$T.frameStats($T.mark, $T.now()).frames"; }
exact() { awk "BEGIN{exit !($1 < 0.002)}" && echo 1 || echo 0; }
still() { [ "$1" -le 2 ] && echo 1 || echo 0; }
read BX BY BW BH <<< "$(E "(function(){ const g = $T.geom(); return [g.bx, g.by, g.bw, g.bh].join(' '); })()")"
YB=$((BY + BH / 2)); X=$((BX + BW / 2 + 20))
M 500 300; sleep 1.5
N=$(FRAMES); ok "pointer away: no frames in 2 s" "$(still "$N")" "$N frames"
M $X $YB; sleep 0.05; M $((X + 1)) $YB; sleep 1.8
N=$(FRAMES); ok "pointer resting on the dock: no frames in 2 s" "$(still "$N")" "$N frames"
ok "  and the loop is stopped" "$([ "$(E "$T.mag()._timeline === null")" = true ] && echo 1 || echo 0)" "timeline still runs"
V=$(E "$ERR"); ok "  and the icons sit on their Gaussian" "$(exact "$V")" "off by $V"
MAX=$(E "Math.max(...$T.geom().kids.map(k => k.s)).toFixed(3)"); ok "  and are magnified" "$(awk "BEGIN{exit !($MAX > 1.2)}" && echo 1 || echo 0)" "largest scale $MAX"
# the row changes under the resting pointer: one favourite more, then back
FAV="new imports.gi.Gio.Settings({schema_id: 'org.gnome.shell'})"
OLD=$(E "JSON.stringify($FAV.get_strv('favorite-apps'))")
E "(function(){ const f = $FAV.get_strv('favorite-apps'), S = imports.gi.Shell.AppSystem.get_default(); const a = S.get_installed().map(i => i.get_id()).find(id => !f.includes(id) && S.lookup_app(id)); $FAV.set_strv('favorite-apps', [a, ...f]); return 1; })()" > /dev/null
sleep 2.5
V=$(E "$ERR"); ok "an icon added under the resting pointer: the icons follow" "$(exact "$V")" "off by $V, $(E "$T.box().get_n_children()") icons"
E "$FAV.set_strv('favorite-apps', $OLD); 1" > /dev/null; sleep 2.5
V=$(E "$ERR"); ok "an icon removed under the resting pointer: the icons follow" "$(exact "$V")" "off by $V"
N=$(FRAMES); ok "  and no frames afterwards" "$(still "$N")" "$N frames"
M $((X + 40)) $YB; sleep 1.5
V=$(E "$ERR"); ok "the pointer moves on: the icons follow" "$(exact "$V")" "off by $V"
M 500 300; sleep 1.5
REST=$(E "$T.geom().kids.every(k => k.s === 1 && k.tx === 0)"); ok "the pointer leaves: every icon back at rest" "$([ "$REST" = true ] && echo 1 || echo 0)" "$(E "JSON.stringify($T.geom().kids.map(k => [k.s, k.tx]))")"
# Leaving by the strip just above the dock: still near enough to magnify, but the dock hears nothing of a pointer there. Resting
# there and then going away in one jump must not leave the bump behind.
M $X $YB; sleep 1.2
M $X $((BY - 25)); sleep 1.5
MAX=$(E "Math.max(...$T.geom().kids.map(k => k.s)).toFixed(3)"); ok "resting just above the dock: still magnified" "$(awk "BEGIN{exit !($MAX > 1.1)}" && echo 1 || echo 0)" "largest scale $MAX"
M 500 300; sleep 1.5
REST=$(E "$T.geom().kids.every(k => k.s === 1 && k.tx === 0)"); ok "  and gone from there in one jump: every icon back at rest" "$([ "$REST" = true ] && echo 1 || echo 0)" "$(E "JSON.stringify($T.geom().kids.map(k => [k.s, k.tx]))")"
N=$(FRAMES); ok "  and no frames afterwards" "$(still "$N")" "$N frames"
# The dock hidden while magnified (the Overview) comes back at rest when the pointer has gone meanwhile.
M $X $YB; sleep 1.5
E "Main.overview.show(); 1" > /dev/null; sleep 1.5; M 500 300; sleep 0.3
E "Main.overview.hide(); 1" > /dev/null; sleep 2
REST=$(E "$T.geom().kids.every(k => k.s === 1 && k.tx === 0)"); ok "hidden while magnified, back with the pointer elsewhere: at rest" "$([ "$REST" = true ] && echo 1 || echo 0)" "$(E "JSON.stringify($T.geom().kids.map(k => [k.s, k.tx]))")"
# An app that starts while the pointer is away: its icon grows in over a third of a second (the idle loop must not write over it).
E "$FAV.set_strv('favorite-apps', $FAV.get_strv('favorite-apps').filter(id => id !== 'org.gnome.TextEditor.desktop')); 1" > /dev/null; sleep 2
E "(function(){ const b = $T.box(); $T.pop = []; $T.popId = global.stage.connect('after-paint', () => $T.pop.push(Math.min(...b.get_children().map(c => c.scale_x)))); return 1; })()" > /dev/null
E "imports.gi.Gio.AppInfo.create_from_commandline('gnome-text-editor', null, 0).launch([], null); 1" > /dev/null; sleep 7
GROW=$(E "(function(){ global.stage.disconnect($T.popId); return $T.pop.filter(s => s < 0.95).length; })()")
echo "     ($GROW painted frames below full size; the least scale seen $(E "Math.min(...$T.pop).toFixed(2)"))"
ok "an app starting with the pointer away: its icon grows in" "$([ "$GROW" -ge 5 ] && echo 1 || echo 0)" "$GROW painted frames below full size"
E "global.get_window_actors().forEach(a => a.meta_window.delete(global.get_current_time())); 1" > /dev/null; sleep 1.5
E "$FAV.set_strv('favorite-apps', $OLD); 1" > /dev/null; sleep 1
# "No magnification": the settings offer 1.0 as the least, and a bump of nothing must not come out as 0 / 0.
SCALE=$(E "$DS.get_double('magnification-scale')"); E "$DS.set_double('magnification-scale', 1.0); 1" > /dev/null; sleep 1
M $X $YB; sleep 0.05; M $((X + 1)) $YB; sleep 1.5
OK1=$(E "$T.geom().kids.every(k => k.s === 1 && Number.isFinite(k.tx))"); ok "largest scale 1.0, the pointer on the dock: nothing grows, nothing is NaN" "$([ "$OK1" = true ] && echo 1 || echo 0)" "$(E "JSON.stringify($T.geom().kids.map(k => [k.s, k.tx]))")"
E "$DS.set_double('magnification-scale', $SCALE); 1" > /dev/null; M 500 300; sleep 1
N=$(grep -ciE 'already disposed|JS ERROR|Exception|TypeError|CRITICAL' "$WORK/shell.log"); ok "shell log clean" "$([ "$N" = 0 ] && echo 1 || echo 0)" "$N error lines"
echo "DOCK_PARKED_FAILS $FAILS"
