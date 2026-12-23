# The two dock styles in a real shell: Windows 11 sits flush on the bottom edge (also for a dock set to a side) with small
# icons in its middle, nothing painted behind them and no magnification; switching back gives the macOS dock as it was. Sourced by dock-session.sh:
#   tests/shell/dock-session.sh shell/dock tests/shell/dock-style-steps.sh <outdir>      (prints ok/FAIL lines and DOCK_STYLE_FAILS n)
HERE_STEPS=$(dirname "$STEPS")
T="global.__t"
E() { ev "$1"; }
FAILS=0
ok() { if [ "$2" = 1 ]; then echo "ok   $1"; else echo "FAIL $1 ($3)"; FAILS=$((FAILS + 1)); fi; }
sleep 4
E "eval(imports.byteArray.toString(imports.gi.Gio.File.new_for_path('$HERE_STEPS/dock-helper.js').load_contents(null)[1]))" > /dev/null
DS="Main.extensionManager.lookup('dock@niro.local').stateObj.getSettings()"
E "$DS.set_boolean('auto-hide', false); Main.overview.hide(); 1" > /dev/null
sleep 3
# shelf: x, width, gap to the screen's bottom; then the icons' size, whether they are centred, and whether magnification is on
LOOK="(function(){ const d = $T.dm(), b = d._bg, c = d._container, m = Main.layoutManager.primaryMonitor; return [b.x - m.x, b.width, m.height - (b.y - m.y + b.height), $T.im()._iconSize, Math.abs(c.x + c.width / 2 - m.x - m.width / 2) <= 1, $T.mag()._enabled].join(' '); })()"
WIDTH=$(E "Main.layoutManager.primaryMonitor.width")
MAC=$(E "$LOOK"); shot mac
read -r X W GAP ICON CENTRED MAG <<< "$MAC"
# the room between the dock's edge and its icons: left, right, above and below
EVEN=$(E "(function(){ const b = $T.dm()._bg, box = a => { const [x, y] = a.get_transformed_position(); return [x, y, a.width, a.height]; }; const cells = $T.dm()._container.get_children().filter(c => c.visible && c.width > 20).map(box), f = cells[0], l = cells[cells.length - 1]; const [x, y, W, H] = box(b); return [f[0] - x, x + W - l[0] - l[2], f[1] - y, y + H - f[1] - f[3]].map(Math.round).join(' '); })()")
ok "macOS: the same room on every side of the icons" "$([ "$(tr ' ' '\\n' <<< "$EVEN" | sort -u | wc -l)" = 1 ] && echo 1 || echo 0)" "$EVEN"
ok "macOS: a floating dock that magnifies" "$([ "$W" -lt "$WIDTH" ] && [ "$GAP" = 12 ] && [ "$MAG" = true ] && echo 1 || echo 0)" "$MAC"

E "$DS.set_int('dock-position', 1); $DS.set_int('dock-style', 1); 1" > /dev/null; sleep 2
E "$T.im()._apps.values().next().value.activate(); 1" > /dev/null; sleep 4
E "Main.overview.hide(); 1" > /dev/null; sleep 1.5
WIN=$(E "$LOOK"); shot windows11
read -r X W GAP ICON CENTRED MAG <<< "$WIN"
ok "Windows 11: the bar runs along the whole bottom edge" "$([ "$X" = 0 ] && [ "$W" = "$WIDTH" ] && [ "$GAP" = 0 ] && echo 1 || echo 0)" "$WIN"
ok "Windows 11: small centred icons, no magnification" "$([ "$ICON" -le 24 ] && [ "$CENTRED" = true ] && [ "$MAG" = false ] && echo 1 || echo 0)" "$WIN"
BARE=$(E "(function(){ const d = $T.dm(), n = d._bg.get_theme_node(); return [n.get_background_color().alpha, n.get_border_width(imports.gi.St.Side.TOP), d._bg.reactive, d._container.has_style_class_name('niro-dock-blur')].join(' '); })()")
ok "Windows 11: no background, edge or blur, and clicks pass its empty ends" "$([ "$BARE" = "0 0 false false" ] && echo 1 || echo 0)" "$BARE"
FOCUS=$(E "[...$T.im()._icons.values()].filter(a => a.has_style_pseudo_class('checked')).length")
ok "Windows 11: the focused app's icon is marked" "$([ "$FOCUS" = 1 ] && echo 1 || echo 0)" "$FOCUS icons marked"

E "$DS.set_int('dock-position', 0); $DS.set_int('dock-style', 0); 1" > /dev/null; sleep 2
BACK=$(E "$LOOK")
read -r X W GAP ICON CENTRED MAG <<< "$BACK"
ok "back to macOS: floating, magnifying, its own icon size" "$([ "$W" -lt "$WIDTH" ] && [ "$GAP" = 12 ] && [ "$ICON" = 40 ] && [ "$MAG" = true ] && echo 1 || echo 0)" "$BACK"
ERRORS=$(grep -c "JS ERROR" "$WORK/shell.log")
ok "no error in the shell's log" "$([ "$ERRORS" = 0 ] && echo 1 || echo 0)" "$ERRORS"
# the theme is loaded anew (light to dark), then the accent changes: the rules must reach the theme in use, and the next load must not miss a file
SHEETS=$(E "(function(){ const css = c => $DS.set_string('custom-css', '.niro-test { color: ' + c + '; }'), theme = () => imports.gi.St.ThemeContext.get_for_stage(global.stage).get_theme(); css('red'); Main.loadTheme(); css('blue'); const files = theme().get_custom_stylesheets(), gone = files.filter(f => !f.query_exists(null)).length, blue = files.some(f => f.query_exists(null) && imports.byteArray.toString(f.load_contents(null)[1]).includes('blue')); let again = 'loads'; try { Main.loadTheme(); } catch (e) { again = 'breaks'; } return [gone, blue, again].join(' '); })()")
ok "a new accent reaches the theme in use, and the theme can be loaded again" "$([ "$SHEETS" = "0 true loads" ] && echo 1 || echo 0)" "$SHEETS"
echo "DOCK_STYLE_FAILS $FAILS"
