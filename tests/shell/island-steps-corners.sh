# The corners of the screen: what each says, what a press opens, and that nothing of them stands under the open island.
#   MONITOR=1366x768 tests/shell/island-session.sh tests/shell/island-steps-corners.sh <outdir>      (pictures corners-*.png)
source "$HERE/island-steps-lib.sh"
isl_set string auto-hide "'off'"
ok() { [ "$2" = "$3" ] && echo "PASS $1" || echo "FAIL $1: $2, not $3"; }
own() { mkdir -p "$XDG_CONFIG_HOME/niro-control"; printf '#!/bin/sh\n%s\n' "$1" > "$XDG_CONFIG_HOME/niro-control/corner"; chmod +x "$XDG_CONFIG_HOME/niro-control/corner"; ev "$C._corners._syncOwn(); 1" > /dev/null; sleep 1; }
ev "(function(){ const d = $C._daemon, H = 3600000, now = Date.now(); const put = (key, value) => { d.state[key] = value; d.emit('changed', key); };
  put('usage', {providers: [{id: 'claude', name: 'Claude', windows: [{label: 'Session', percent: 50}]}, {id: 'deepseek', name: 'DeepSeek', plan: 'API · \$12.34', windows: []}, {id: 'codex', name: 'ChatGPT', windows: [{label: 'Week', percent: 97}]}]});
  put('reminders', [{id: 1, text: 'Call the bank', due_ms: now + 2 * H}]);
  Object.assign($C._corners._battery, {available: true, percent: 64, state: 'discharging'}); $C._corners._syncBattery();
  globalThis.__says = key => { const {button, content} = $C._corners._items.get(key), out = []; const go = a => { if (a instanceof imports.gi.St.Label) out.push(a.text); else a.get_children().forEach(go); }; go(content); return button.visible ? out.join(' ') : ''; };
  globalThis.__seen = () => [...$C._corners._items.values()].filter(({button}) => button.visible && button.opacity > 0).map(({key}) => key).join(' '); return 1; })()" > /dev/null
own 'echo "{\"text\": \"Backup\", \"detail\": \"3 left\", \"icon\": \"mail-send-symbolic\"}"'
sleep 3; shot corners-closed
ok "AI plans" "$(ev "__says('ai')")" '"50% $12 97%"'
ok "your own" "$(ev "__says('own')")" '"Backup 3 left"'
ev "__says('event')" | grep -q '"Call the bank .*[0-9][0-9]' && echo "PASS next event" || echo "FAIL next event: $(ev "__says('event')")"
ev "__says('network')" | grep -qE '"↓[0-9.]+[BKM] ↑[0-9.]+[BKM]"' && echo "PASS network" || echo "FAIL network: $(ev "__says('network')")"
ev "__says('processor')" | grep -qE '"[0-9]+%( · [0-9]+°)?"' && echo "PASS processor" || echo "FAIL processor: $(ev "__says('processor')")"
ok "battery" "$(ev "__says('battery')")" '"64%"'
# (and 6 px inside the item at the end: 16)
ok "same room at both sides" "$(ev "(function(){ const m = Main.layoutManager.primaryMonitor, c = $C._corners; return [c._left.x - m.x, m.x + m.width - c._right.x - c._right.width].join(); })()")" '"10,10"'
# A press opens the island on that page, and nothing is left half under it.
ev "$C._corners._items.get('processor').button.emit('clicked', 1); 1" > /dev/null; sleep 1.5; shot corners-open
ok "a press opens the page" "$(ev "$C._presentation + ' ' + $C._expanded.page.name")" '"expanded system"'
ok "nothing under the open island" "$(ev "(function(){ const {left, right} = $C._island.bodyEdges, x = $C._island.x; return [...$C._corners._items.values()].filter(({button}) => button.visible && button.opacity > 0).filter(({button}) => { const [bx] = button.get_transformed_position(); return bx + button.width > x + left && bx < x + right; }).length; })()")" 0
ev "$C.collapse(); 1" > /dev/null; sleep 1.5
ok "all back once it closes" "$(ev "__seen()")" '"ai own event network processor battery date"'
# While the screen is shared, what is private goes; a switch takes one away; a program that hangs or fails takes nothing with it.
ev "$C._privacy.screenShare = true; $C._corners.sync(); 1" > /dev/null; sleep 0.5
ok "private while sharing" "$(ev "__seen()")" '"ai network processor battery date"'
ev "$C._privacy.screenShare = false; $C._corners.sync(); 1" > /dev/null
isl_set boolean corner-network false; sleep 0.5; ok "a switch" "$(ev "__says('network')")" '""'
own 'exit 3'; ok "one that fails" "$(ev "__says('own')")" '""'
own 'sleep 60'; own 'echo fine'; ok "one that hung" "$(ev "__says('own')")" '"fine"'
