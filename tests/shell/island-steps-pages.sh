# Every page of the open island and the circles beside it, one picture each, and the texts that do not fit where they stand: to look at
# after a change of style, beside the same run on the code before it.
#   MONITOR=1366x768 [THEME=black] tests/shell/island-session.sh tests/shell/island-steps-pages.sh <outdir>      (pictures page-<name>.png)
# DEMO=1: with things a session of its own has none of, made up (two phones, headphones, two AI plans, app time, messages).
source "$HERE/island-steps-lib.sh"
isl_set string auto-hide "'off'"
[ -n "${THEME:-}" ] && isl_set string island-theme "'$THEME'"
[ -n "${SHAPE:-}" ] && isl_set string island-shape "'$SHAPE'"
[ -n "${TINT:-}" ] && isl_set int glass-tint "$TINT"
[ -n "${SIZE:-}" ] && isl_set string open-size "'$SIZE'"
start_player; sleep 2; PLAY Play; sleep 2
if [ -n "${DEMO:-}" ]; then
    D() { gdbus call --session --dest org.niro.island.Daemon --object-path /org/niro/island/Daemon --method "org.niro.island.$@" > /dev/null 2>&1; }
    D Todo1.Add 'Send the invoice'; D Todo1.Add 'Water the plants'; D Todo1.Add 'Call the bank'; D Pomodoro1.Start
    gdbus call --session --dest org.freedesktop.Notifications --object-path /org/freedesktop/Notifications --method org.freedesktop.Notifications.Notify Chat 0 '' 'Rani' 'Are we still on for lunch?' "['reply', 'Reply', 'read', 'Mark as read']" '{}' 0 > /dev/null 2>&1
    gdbus call --session --dest org.freedesktop.Notifications --object-path /org/freedesktop/Notifications --method org.freedesktop.Notifications.Notify Mail 0 '' 'Your order is on its way' 'It arrives tomorrow before noon.' "[]" '{}' 0 > /dev/null 2>&1
    ev "(function(){ const d = $C._daemon, now = Date.now(), H = 3600000; const put = (key, value) => { d.state[key] = value; d.emit('changed', key); };
      put('phones', {phones: [{id: 'a', name: 'Phone A', connected: true, owner: true, notifications: 3, status: {battery: 82, wifi: true}}, {id: 'b', name: 'Phone B', connected: true, status: {battery: 41, charging: true, wifi: true}}], servers: []});
      put('system', {...d.state.system, bluetooth: [{path: '/x', name: 'Studio headphones', icon: 'audio-headphones', battery: 74}, {path: '/y', name: 'Mouse', icon: 'input-mouse', battery: 55}]});
      put('usage', {providers: [{id: 'claude', name: 'Claude', plan: 'Max', windows: [{label: 'Session', percent: 62, resets_at_ms: now + 1.3 * H}, {label: 'Week', percent: 31, resets_at_ms: now + 90 * H}], updated_ms: now}, {id: 'codex', name: 'ChatGPT', plan: 'Plus', windows: [{label: 'Week', percent: 88, resets_at_ms: now + 3.1 * H}], updated_ms: now}]});
      const apps = $C._expanded.pageNamed('apps'); apps._stats = {today: [{id: '1', name: 'Editor', ms: 1.7 * H}, {id: '2', name: 'Browser', ms: H}, {id: '3', name: 'Music', ms: 0.7 * H}, {id: '4', name: 'Files', ms: 0.6 * H}, {id: '5', name: 'Mail', ms: 0.2 * H}]}; apps._refresh = () => {};
      for (const name of ['niro', 'devices', 'apps', 'usage']) $C._expanded.pageNamed(name).hidden = false; return 1; })()" > /dev/null
    sleep 6   # the messages' alerts go by
fi
ev "globalThis.__cut = a => { const o = []; const go = c => { if (!c.mapped || c.get_paint_opacity() < 20) return; if (c.clutter_text?.get_layout?.().is_ellipsized()) o.push(c.text); c.get_children().forEach(go); }; go(a); return o.join(' | '); }; 1" > /dev/null
shot closed
# ONLY="music focus": those alone, so two sessions can share the work.
for p in ${ONLY:-$(ev "$C._expanded._pages.filter(p => !p.hidden).map(p => p.name).join(' ')" | tr -d '"')}; do
    ev "$C.expand('$p'); 1" > /dev/null; sleep 1.2; shot "page-$p"
    echo "page $p: $(ev "$C._island.width + 'x' + $C._island.height + ' cut: ' + __cut($C._expanded)" | tr -d '"')"
done
