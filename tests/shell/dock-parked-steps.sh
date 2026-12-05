# A pointer that rests on the dock: no frame is asked for while nothing moves, the icons sit exactly on their Gaussian, and they follow when
# the row changes under the resting pointer (an icon more, an icon less) though no motion event tells of it. Sourced by dock-session.sh:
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
N=$(grep -ciE 'already disposed|JS ERROR|Exception|TypeError|CRITICAL' "$WORK/shell.log"); ok "shell log clean" "$([ "$N" = 0 ] && echo 1 || echo 0)" "$N error lines"
echo "DOCK_PARKED_FAILS $FAILS"
