# Every card of the open island, "All" and the circles beside it, a picture each, with their size and the texts that do not fit: to look
# at after a change of style.
#   MONITOR=1366x768 [THEME=black] tests/shell/island-session.sh tests/shell/island-steps-cards.sh <outdir>      (pictures card-<name>.png)
source "$HERE/island-steps-lib.sh"
isl_set string auto-hide "'off'"
isl_set string island-shape "'${SHAPE:-pill}'"
[ -n "${THEME:-}" ] && isl_set string island-theme "'$THEME'"
[ -n "${TINT:-}" ] && isl_set int glass-tint "$TINT"
start_player; sleep 2; PLAY Play; sleep 2
D() { gdbus call --session --dest org.niro.island.Daemon --object-path /org/niro/island/Daemon --method "org.niro.island.$@" > /dev/null 2>&1; }
D Todo1.Add 'Send the invoice'; D Todo1.Add 'Water the plants'; D Todo1.Add 'Call the bank'; D Pomodoro1.Start; sleep 2
ev "globalThis.__cut = a => { const o = []; const go = c => { if (!c.mapped || c.get_paint_opacity() < 20) return; if (c.clutter_text?.get_layout?.().is_ellipsized()) o.push(c.text); c.get_children().forEach(go); }; go(a); return o.join(' | '); }; 1" > /dev/null
shot closed
echo "closed: circles $(ev "Object.values($C._circles._slots).map(s => s.shown ? s.name : '-').join(' ')")"
# ONLY="music focus": those alone, so two sessions can share the work.
for p in ${ONLY:-$(ev "$C._expanded._pages.filter(p => !p.hidden).map(p => p.name).join(' ')" | tr -d '"')}; do
    ev "$C.expand('$p', {card: true}); 1" > /dev/null; sleep 1; shot "card-$p"
    echo "card $p: $(ev "$C._island.width + 'x' + $C._island.height + ' content ' + $C._cards.first_child?.get_preferred_height(-1)[1] + ' line ' + (l => l ? [l.width, l.height, l.opacity, l.get_transformed_position()[1]].join() : '-')($C._cards._parts.line) + ' cut: ' + __cut($C._cards)" | tr -d '"')"
done
# Things this session has none of, made up: two phones, headphones, two AI plans, app time.
if [ -n "${DEMO:-}" ]; then
    ev "(function(){ const d = $C._daemon, now = Date.now(), H = 3600000; const put = (key, value) => { d.state[key] = value; d.emit('changed', key); };
      put('phones', {phones: [{id: 'a', name: 'Phone A', connected: true, owner: true, notifications: 3, status: {battery: 82, wifi: true}}, {id: 'b', name: 'Phone B', connected: true, status: {battery: 41, charging: true, wifi: true}}], servers: []});
      put('system', {...d.state.system, bluetooth: [{path: '/x', name: 'Studio headphones', icon: 'audio-headphones', battery: 74}, {path: '/y', name: 'Mouse', icon: 'input-mouse', battery: 55}]});
      put('usage', {providers: [{id: 'claude', name: 'Claude', windows: [{label: 'Session', percent: 62, resets_at_ms: now + 1.3 * H}], updated_ms: now}, {id: 'codex', name: 'ChatGPT', windows: [{label: 'Week', percent: 88, resets_at_ms: now + 3.1 * H}], updated_ms: now}]});
      const apps = $C._expanded.pageNamed('apps'); apps._stats = {today: [{id: '1', name: 'Editor', ms: 1.7 * H}, {id: '2', name: 'Browser', ms: H}, {id: '3', name: 'Music', ms: 0.7 * H}, {id: '4', name: 'Files', ms: 0.6 * H}, {id: '5', name: 'Mail', ms: 0.2 * H}]}; apps._refresh = () => {};
      for (const name of ['niro', 'devices', 'apps', 'usage']) $C._expanded.pageNamed(name).hidden = false; return 1; })()" > /dev/null
    sleep 1; shot demo-closed
    for p in niro devices usage apps; do
        ev "$C.expand('$p', {card: true}); 1" > /dev/null; sleep 1; shot "demo-$p"
        echo "demo $p: $(ev "$C._expanded.page.name + ' ' + $C._cards.first_child?.get_preferred_height(-1)[1] + ' cut: ' + __cut($C._cards)" | tr -d '"')"
    done
fi
ev "$C._showCard('all'); 1" > /dev/null; sleep 1.6; shot card-all
ev "$C.collapse(); 1" > /dev/null; sleep 1.5; shot closed-again
