# Smaller dock fixes in a real shell: a cancelled drag puts the icon back in its place, the icons are built once at start-up (not three
# or four times over), a right click raises no error, nor does a click on one of its items, the Trash empties on a second click in the
# same menu, a stack setting changed under an open stack menu leaves nothing destroyed for the dock to read, a rebuild keeps the stacks
# in the dock's size, a 0 in the background colour stays 0, keyboard navigation gets Super+N from GNOME and gives it back, "Bounce on
# launch" off means the launch bounce is off too, and a side dock does not magnify (it would grow every icon together). Sourced by dock-session.sh:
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
RCLICK() { E "(function(){ const t = imports.gi.GLib.get_monotonic_time(), C = imports.gi.Clutter; global.__ptr.notify_button(t, C.BUTTON_SECONDARY, C.ButtonState.PRESSED); global.__ptr.notify_button(t + 40000, C.BUTTON_SECONDARY, C.ButtonState.RELEASED); return 1; })()" > /dev/null; }
RCLICK; sleep 1.5
OPEN=$(E "!!$T.im()._contextMenu"); N=$(grep -c "ignoreRelease" "$WORK/shell.log")
ok "a right click opens the menu, and nothing is logged" "$([ "$OPEN" = true ] && [ "$N" = 0 ] && echo 1 || echo 0)" "menu open $OPEN, $N lines about ignoreRelease"
# ---- a real click on its "Unpin from dock" (the icon goes with it), then the next menu: it was destroyed mid-click, and the next one met it
FAV="new imports.gi.Gio.Settings({schema_id: 'org.gnome.shell'})"; PINS=$(E "$FAV.get_strv('favorite-apps').join()")
ITEMS=$(E "$T.im()._contextMenu._getMenuItems().map(i => i.label?.text).join()")
ok "an app that is not running has no Close, a pinned one can be unpinned, and the dock's settings are there" "$([[ $ITEMS == *"Unpin from dock,Dock settings" ]] && echo 1 || echo 0)" "$ITEMS"
TWICE=$(E "(function(){ const app = imports.gi.Shell.AppSystem.get_default().lookup_app('org.gnome.Nautilus.desktop'); $T.im()._showContextMenu($T.im()._icons.get('org.gnome.Nautilus.desktop'), {get_app_info: () => ({list_actions: () => ['new-window'], get_action_name: () => 'Jendela Baru'}), get_id: () => app.get_id(), is_window_backed: () => false, get_n_windows: () => 0}); return $T.im()._contextMenu._getMenuItems().map(i => i.label?.text).join(); })()")
ok "a launcher's own New Window, in any language, is not there twice" "$([ "$TWICE" = "New Window,Unpin from dock,Dock settings" ] && echo 1 || echo 0)" "$TWICE"
M 500 300; sleep .3; E "$T.click(); 1" > /dev/null; sleep 1; M $CX $YB; sleep 1; RCLICK; sleep 1.5
read IX IY <<< "$(E "$T.ctr($T.im()._contextMenu._getMenuItems().find(i => i.label?.text === 'Unpin from dock')).join(' ')")"
M $IX $IY; sleep .5; E "$T.click(); 1" > /dev/null; sleep 1
LEFT=$(E "!!$T.im()._contextMenu"); NOW=$(E "$FAV.get_strv('favorite-apps').join()")
ok "one press unpins it" "$([ -n "$NOW" ] && [ "$NOW" != "$PINS" ] && [ "${#NOW}" -lt "${#PINS}" ] && echo 1 || echo 0)" "$PINS -> $NOW"
E "$FAV.set_strv('favorite-apps', '$PINS'.split(',')); 1" > /dev/null; sleep 1
M $CX $YB; sleep 1; RCLICK; sleep 1.5; M 500 300; sleep .3; E "$T.click(); 1" > /dev/null; sleep 1
N=$(grep -c "already disposed" "$WORK/shell.log")
ok "a click on a menu item closes the menu, and the next menu uses nothing disposed" "$([ "$LEFT" = false ] && [ "$N" = 0 ] && echo 1 || echo 0)" "menu left open $LEFT, $N 'already disposed' lines"
# ---- the Trash stack. Its files and the subprocess are stubbed in the shell: nothing is listed, and no real `gio trash --empty` can run
# (it would empty the trash of every mount, not only this session's).
E "$DS.set_boolean('magnification-enabled', false); $T.im()._stackFiles = async () => [{file: imports.gi.Gio.File.new_for_path('/nonexistent'), name: 'trashed.txt', icon: null}]; $T.gio = []; $T.sub = imports.gi.Gio.Subprocess.new; $T.stub = argv => { $T.gio.push(argv.join(' ')); return null; }; imports.gi.Gio.Subprocess.new = $T.stub; import('gi://Gio').then(m => { $T.sameGio = m.default.Subprocess.new === $T.stub; }); $DS.set_boolean('stack-trash', true); 1" > /dev/null; sleep 1.5
STACK() { read SX SY <<< "$(E "(function(){ const im = $T.im(); return $T.ctr(im._stackActors[im._stackFolders.filter(f => im._stackSpec(f).file).indexOf('trash')]).join(' '); })()")"; M $SX $SY; sleep .5; E "$T.click(); 1" > /dev/null; sleep 1; }
EMPTY() { read EX EY <<< "$(E "$T.ctr($T.im()._stackMenu._getMenuItems().find(i => /Empty Trash|Click again/.test(i.label?.text))).join(' ')")"; M $EX $EY; sleep .5; E "$T.click(); 1" > /dev/null; sleep 1; }
STUBBED() { [ "$(E "$T.sameGio")" = true ]; } # nothing that could empty the Trash is clicked unless the dock sees the stub
STUBBED && { STACK; EMPTY; }
ARMED="$(E "$T.im()._stackMenu?.isOpen") $(E "$T.im()._stackMenu?._getMenuItems().some(i => i.label?.text === 'Click again to empty it for good')") $(E "$T.gio.length")"
ok "Empty Trash, first click: the menu stays open and asks again, nothing emptied" "$([ "$ARMED" = "true true 0" ] && echo 1 || echo 0)" "open, asks again, gio calls: $ARMED"
STUBBED && EMPTY
ok "Empty Trash, second click: emptied once (stubbed), and the menu closes" "$([ "$(E "$T.gio.join()")" = "gio trash --empty" ] && [ "$(E "!!$T.im()._stackMenu")" = false ] && echo 1 || echo 0)" "gio [$(E "$T.gio.join()")], stub seen by the dock $(E "$T.sameGio"), menu $(E "!!$T.im()._stackMenu")"
W0=$(E "$T.box().width"); E "$T.im()._reload(); 1" > /dev/null; sleep 1
ok "a rebuild keeps the stacks in the dock's size" "$([ "$(E "$T.box().width")" = "$W0" ] && echo 1 || echo 0)" "width $W0 -> $(E "$T.box().width")"
STACK; E "$DS.set_boolean('stack-trash', false); 1" > /dev/null; sleep 1
ok "a stack setting changed under its open menu: the dock lets go of the menu" "$(E "$T.vis()._contextMenuActor === null ? 1 : 0")"
E "imports.gi.Gio.Subprocess.new = $T.sub; $DS.set_boolean('magnification-enabled', true); 1" > /dev/null; M 500 300; sleep 1
# ---- a 0 channel in the background colour
E "$DS.set_string('dock-background-color', '#ff0000'); 1" > /dev/null; sleep .5
ok "background #ff0000 stays pure red" "$(E "$T.dm()._bg.style.includes('rgba(255, 0, 0,') ? 1 : 0")" "$(E "$T.dm()._bg.style.trim()")"
E "$DS.reset('dock-background-color'); 1" > /dev/null
# ---- keyboard navigation: Super+2 is the dock's while it is on (GNOME's own Super+2 took it first), GNOME's again when off; GNOME's setting never changes
KS="new imports.gi.Gio.Settings({schema_id: 'org.gnome.shell.keybindings'}).get_strv('switch-to-application-2').join()"
K0=$(E "$KS")
E "$T.fi = []; $T.dm()._focusAppByIndex = i => { $T.fi.push(i); }; $T.sw = 0; Main.wm._switchToApplication = () => { $T.sw++; }; $DS.set_boolean('enable-keyboard-nav', true); 1" > /dev/null; sleep .5
E "$T.keys('Shift_L')" > /dev/null; sleep .3; E "$T.keys('Super_L+2')" > /dev/null; sleep 1
ON=$(E "JSON.stringify($T.fi)")
E "$DS.set_boolean('enable-keyboard-nav', false); 1" > /dev/null; sleep .5; E "$T.keys('Super_L+2')" > /dev/null; sleep 1; E "Main.overview.hide(); 1" > /dev/null
OFF="$(E "JSON.stringify($T.fi)") $(E "$T.sw")"; N=$(grep -c "Overwriting existing binding" "$WORK/shell.log") # mutter's word for a clash; which one wins is chance
ok "keyboard navigation: Super+2 is the dock's while on, GNOME's when off, GNOME's setting untouched" "$([ "$ON" = "[1]" ] && [ "$OFF" = "[1] 1" ] && [ "$N" = 0 ] && [ "$(E "$KS")" = "$K0" ] && echo 1 || echo 0)" "dock calls on $ON, off: dock calls and GNOME calls $OFF, $N clashing bindings, setting $K0 -> $(E "$KS")"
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
