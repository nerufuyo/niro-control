# The open island changing size while it stays open (the lyrics opened and closed; a page of another width), in a real shell: on every painted
# frame, the screen box of the stage (the island's clip), of the first tab, of the header's status and how opaque the header and the page are,
# so a tab strip that lurches or sits outside the clip, a status that jumps, or a header that blanks shows; and, one page flipped to and back to
# within its slide, the first page's opacity and place on every frame. Judged by tests/shell/island-views.py.
# Most pages are hidden, so the header is narrower than the lyrics and opening or closing them really changes the island's width.
source "$HERE/island-steps-lib.sh"
FR="$OUT/views.json"
isl_set string auto-hide "'off'"
start_player; sleep 3; PLAY Play; sleep 3
for n in calendar reminders shelf system power usage; do ev "$C._expanded.pageNamed('$n').hidden = true; 1" > /dev/null; done; sleep 2
ev "$C.expand('music'); 1" > /dev/null; sleep 3
echo "WIDTH $(ev "$C._expanded._width + ' header ' + $C._expanded._headerWidth()")"
ev "(function(){ globalThis.__bx = (n, a) => { if (!a || !a.get_stage()) return [n, 0, 0, 0, 0, 0, 0]; const [x, y] = a.get_transformed_position(), [w, h] = a.get_transformed_size();
    return [n, x, y, w, h, a.get_paint_opacity(), a.mapped && a.visible ? 1 : 0]; };
  globalThis.__rows = () => { const e = $C._expanded; return [__bx('stage', $C._island._stage), __bx('tab0', (e._tabs.find(t => t.tab.visible) || e._tabs[0]).tab), __bx('status', e._status),
    __bx('header', e._header), __bx('pager', e._pagerArea), __bx('first', e.pageNamed('notifications'))]; };
  return 1; })()" > /dev/null
ev "(function(){ const GLib = imports.gi.GLib; globalThis.__fr = {rows: [], label: 'start', expr: () => __rows()};
  __fr.id = global.stage.connect('after-paint', () => __fr.rows.push([GLib.get_monotonic_time() / 1000, __fr.label, __fr.expr()])); return 1; })()" > /dev/null
MUSIC="$C._expanded.pageNamed('music')"
frames_label lyrics_closes;   ev "$MUSIC._toggleMode('lyrics'); 1" > /dev/null; sleep 2.5
frames_label lyrics_opens;    ev "$MUSIC._toggleMode('lyrics'); 1" > /dev/null; sleep 2.5
frames_label lyrics_to_page;  ev "$C.expand('notifications'); 1" > /dev/null; sleep 2.5
# the page just left is flipped back to 40 ms later, while it is still sliding out
frames_label flip_back;       ev "$C._expanded.showPage('focus'); 1" > /dev/null; sleep 0.04; ev "$C._expanded.showPage('notifications'); 1" > /dev/null; sleep 2.5
frames_label page_to_lyrics;  ev "$C.expand('music'); 1" > /dev/null; sleep 2.5
frames_label end; sleep 0.3
ev "global.stage.disconnect(__fr.id); imports.gi.GLib.file_set_contents('$FR', JSON.stringify(__fr.rows)); 1" > /dev/null
python3 "$HERE/island-views.py" "$FR"
