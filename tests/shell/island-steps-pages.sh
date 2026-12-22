# Every page of the open island, one picture each, and the texts that do not fit where they stand: to look at after a change of style, beside
# the same run on the code before it.
#   MONITOR=1366x768 [THEME=black] tests/shell/island-session.sh tests/shell/island-steps-pages.sh <outdir>      (pictures page-<name>.png)
source "$HERE/island-steps-lib.sh"
isl_set string auto-hide "'off'"
[ -n "${THEME:-}" ] && isl_set string island-theme "'$THEME'"
[ -n "${SHAPE:-}" ] && isl_set string island-shape "'$SHAPE'"
start_player; sleep 2; PLAY Play; sleep 2
ev "globalThis.__cut = a => { const o = []; const go = c => { if (!c.mapped || c.get_paint_opacity() < 20) return; if (c.clutter_text?.get_layout?.().is_ellipsized()) o.push(c.text); c.get_children().forEach(go); }; go(a); return o.join(' | '); }; 1" > /dev/null
for p in $(ev "$C._expanded._pages.filter(p => !p.hidden).map(p => p.name).join(' ')" | tr -d '"'); do
    ev "$C.expand('$p'); 1" > /dev/null; sleep 1.6; shot "page-$p"
    echo "page $p: $(ev "$C._island.width + 'x' + $C._island.height + ' cut: ' + __cut($C._expanded.pageNamed('$p').actor ?? $C._expanded.pageNamed('$p'))" | tr -d '"')"
done
