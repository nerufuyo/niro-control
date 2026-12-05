# Smaller dock fixes in a real shell: a cancelled drag puts the icon back in its place, the icons are built once at start-up (not three
# or four times over), a right click raises no error, "Bounce on launch" off means the launch bounce is off too, and a side dock does not
# magnify (it would grow every icon together). Sourced by dock-session.sh:
#   tests/shell/dock-session.sh shell/dock tests/shell/dock-order-steps.sh <outdir>      (prints ok/FAIL lines and DOCK_ORDER_FAILS n)
HERE_STEPS=$(dirname "$STEPS")
T="global.__t"
E() { ev "$1"; }
FAILS=0
ok() { if [ "$2" = 1 ]; then echo "ok   $1"; else echo "FAIL $1 ($3)"; FAILS=$((FAILS + 1)); fi; }
sleep 4
E "eval(imports.byteArray.toString(imports.gi.Gio.File.new_for_path('$HERE_STEPS/dock-helper.js').load_contents(null)[1]))" > /dev/null
E "$T.out = '$OUT'; $T.patch(); 1" > /dev/null
DS="Main.extensionManager.lookup('dock@niro.local').stateObj.getSettings()"
E "$DS.set_boolean('auto-hide', false); $DS.set_boolean('magnification-enabled', true); 1" > /dev/null
sleep 2
M 500 500; sleep .3; M 500 500; sleep .3
E "Main.overview.hide(); 1" > /dev/null; sleep 1.5
# the apps in the order the container shows them
ORDER="(function(){ const im = $T.im(), ids = [...im._icons.entries()]; return im._container.get_children().map(c => (ids.find(([, a]) => a === c) || ['-'])[0].replace('.desktop', '').replace(/^org[.]gnome[.]/, '')).filter(id => id !== '-').join(','); })()"
# ---- a cancelled drop re-appends the icon at the end: it goes back where the stored order has it
WANT=$(E "$ORDER")
E "(function(){ const im = $T.im(), a = im._icons.get('org.gnome.Nautilus.desktop'); im._container.remove_child(a); im._container.add_child(a); im._restoreFavoriteSlot('org.gnome.Nautilus.desktop'); return 1; })()" > /dev/null
GOT=$(E "$ORDER")
ok "a cancelled drag: the icon is back in its place" "$([ "$GOT" = "$WANT" ] && echo 1 || echo 0)" "$GOT, was $WANT"
# ---- start-up builds every icon once (the settings applied before start() each rebuilt them all)
E "(function(){ const P = Object.getPrototypeOf($T.im()); global.__built = 0; const add = P._addIcon; P._addIcon = function (...a) { global.__built++; return add.apply(this, a); }; return 1; })()" > /dev/null
E "Main.extensionManager.disableExtension('dock@niro.local'); 1" > /dev/null; sleep 1.5
E "global.__built = 0; Main.extensionManager.enableExtension('dock@niro.local'); 1" > /dev/null; sleep 3
BUILT=$(E "global.__built"); ICONS=$(E "$T.im()._icons.size")
ok "enabling the dock builds each icon once" "$([ "$BUILT" -ge 1 ] && [ "$BUILT" -le "$ICONS" ] && echo 1 || echo 0)" "$BUILT built for $ICONS icons"
E "eval(imports.byteArray.toString(imports.gi.Gio.File.new_for_path('$HERE_STEPS/dock-helper.js').load_contents(null)[1])); $T.out = '$OUT'; $T.patch(); 1" > /dev/null
E "$DS.set_boolean('auto-hide', false); 1" > /dev/null; sleep 1.5
# ---- a right click on an icon opens its menu without an error (GNOME 50 and later have no ignoreRelease)
read BX BY BW BH <<< "$(E "(function(){ const g = $T.geom(); return [g.bx, g.by, g.bw, g.bh].join(' '); })()")"
YB=$((BY + BH / 2))
CX=$(E "(function(){ const g = $T.geom(); const k = g.kids.find(k => k.name === 'dock-icon'); return Math.round(g.bx + k.x + k.w / 2); })()")
M $CX $YB; sleep 1
E "(function(){ const t = imports.gi.GLib.get_monotonic_time(), C = imports.gi.Clutter; global.__ptr.notify_button(t, C.BUTTON_SECONDARY, C.ButtonState.PRESSED); global.__ptr.notify_button(t + 40000, C.BUTTON_SECONDARY, C.ButtonState.RELEASED); return 1; })()" > /dev/null; sleep 1.5
OPEN=$(E "!!$T.im()._contextMenu"); N=$(grep -c "ignoreRelease" "$WORK/shell.log")
ok "a right click opens the menu, and nothing is logged" "$([ "$OPEN" = true ] && [ "$N" = 0 ] && echo 1 || echo 0)" "menu open $OPEN, $N lines about ignoreRelease"
E "$T.im()._closeContextMenu(); 1" > /dev/null; sleep 0.5
# ---- a side dock does not magnify
E "$DS.set_int('dock-position', 1); 1" > /dev/null; sleep 2.5
read BX BY BW BH <<< "$(E "(function(){ const g = $T.geom(); return [g.bx, g.by, g.bw, g.bh].join(' '); })()")"
M $((BX + BW / 2)) $((BY + BH / 2)); sleep 0.05; M $((BX + BW / 2 + 1)) $((BY + BH / 2)); sleep 1.5
SCALES=$(E "JSON.stringify($T.geom().kids.map(k => [k.s, k.tx]))")
ok "a dock on the left: the icons keep their size under the pointer" "$([ "$(E "$T.geom().kids.every(k => k.s === 1 && k.tx === 0)")" = true ] && echo 1 || echo 0)" "$SCALES"
E "$DS.set_int('dock-position', 0); 1" > /dev/null; sleep 2.5; M 500 300; sleep 1
# ---- "Bounce on launch" off: a click that starts an app does not bounce its icon
E "$DS.set_boolean('bounce-on-launch', false); 1" > /dev/null
read BX BY BW BH <<< "$(E "(function(){ const g = $T.geom(); return [g.bx, g.by, g.bw, g.bh].join(' '); })()")"
YB=$((BY + BH / 2)); CX=$(E "(function(){ const g = $T.geom(); const k = g.kids.find(k => k.name === 'dock-icon'); return Math.round(g.bx + k.x + k.w / 2); })()")
M $CX $YB; sleep 1.2
E "const a = $T.im().getIconActor(imports.gi.Shell.AppSystem.get_default().lookup_app('org.gnome.Calculator.desktop')); $T.watchBounce(a, 10, 2500); $T.click(); 1" > /dev/null; sleep 5
LOW=$(E "Math.min(...$T.bounce.map(b => b[1]))")
ok "bounce on launch off: the icon stays put while the app starts" "$(awk "BEGIN{exit !($LOW > -3)}" && echo 1 || echo 0)" "the icon rose to $LOW"
E "global.get_window_actors().forEach(a => a.meta_window.delete(global.get_current_time())); 1" > /dev/null; sleep 1
N=$(grep -ciE 'already disposed|JS ERROR|Exception|TypeError|CRITICAL' "$WORK/shell.log"); ok "shell log clean" "$([ "$N" = 0 ] && echo 1 || echo 0)" "$N error lines"
echo "DOCK_ORDER_FAILS $FAILS"
