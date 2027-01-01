# Orca's agents at work in the island, with a stand-in for Orca's command line: the count beside the closed island, the page it opens,
# and how often Orca is asked (not at all with the page left out, hardly with Orca closed).
#   DAEMON=target/debug/island-daemon tests/shell/island-session.sh tests/shell/island-steps-agents.sh <outdir>      (pictures agents-*.png)
source "$HERE/island-steps-lib.sh"
isl_set string auto-hide "'off'"
gsettings set org.gnome.desktop.interface enable-hot-corners false   # the pointer starts in one
ok() { [ "$2" = "$3" ] && echo "PASS $1" || echo "FAIL $1: $2, not $3"; }
mkdir -p "$HOME/.local/bin" "$XDG_CONFIG_HOME/orca"; touch "$XDG_CONFIG_HOME/orca/orca-runtime.json"
cat > "$HOME/.local/bin/orca-ide" <<'F'
#!/bin/sh
echo "$*" >> "$HOME/asked"; cat "$HOME/orca.json"
F
chmod +x "$HOME/.local/bin/orca-ide"; : > "$HOME/asked"
asked() { wc -l < "$HOME/asked"; }
# agents <how many> <of them waiting>: what Orca answers from now on, with one that is done besides.
agents() { python3 - "$1" "$2" > "$HOME/orca.new" <<'PY'
import json, sys, time
count, waiting = int(sys.argv[1]), int(sys.argv[2])
names = ['Fix the login form', 'Write the release notes', 'Move the invoices to the new table without losing the old numbers', 'Tests', 'Look for the slow query', 'Docs', 'Icons']
tools = ['Bash', 'Edit', 'mcp__github__create_issue', None, 'Read', 'WebSearch', 'Bash']
now = int(time.time() * 1000)
row = lambda i: {'paneKey': f't{i}:a', 'agentType': ['claude', 'codex', 'opencode'][i % 3], 'state': 'waiting' if i < waiting else 'working', 'conversationName': names[i],
    'toolName': tools[i], 'toolInput': 'private', 'stateStartedAt': now - 1000 * (47 + 400 * i * i), 'activity': {'listed': True}}
done = {'paneKey': 'd:a', 'agentType': 'claude', 'state': 'done', 'conversationName': 'Done'}
print(json.dumps({'ok': True, 'result': {'worktrees': [{'repo': ['shop', 'website'][i % 2], 'displayName': 'main', 'agents': [row(i)]} for i in range(count)] + [{'repo': 'shop', 'agents': [done]}]}}))
PY
mv "$HOME/orca.new" "$HOME/orca.json"; }
P="$C._expanded.pageNamed('agents')"
ok "no tab with no Orca" "$(ev "$P.available")" false
agents 3 1
isl_set strv hidden-pages "['meeting']"; sleep 1.5   # said again on a change of settings: Orca came after the island
circle() { ev "(Object.values($C._circles._slots).filter(s => s.shown && s.name === 'agents').map(s => s.count.text + ' ' + s.glyph.visible + ' ' + s.button.accessible_name)[0] ?? 'none')" | tr -d '"'; }
ok "the circle counts them" "$(circle)" "3 false 2 agents working, 1 agent needs you"
shot agents-closed
ev "$C._circles._slots.right.button.emit('clicked', 1); 1" > /dev/null; sleep 1.5
ok "its press opens the page" "$(ev "$C._presentation + ' ' + $C._expanded.page.name" | tr -d '"')" "expanded agents"
texts() { ev "[...$P._cards.values()].map(c => [c._name.text, c._about.text, c._status.text].join(', ')).join(' | ')" | tr -d '"'; }
ok "the one that waits first, and what each does" "$(texts)" "Fix the login form, shop, Needs you | Write the release notes, website · using Edit, Working | Move the invoices to the new table without losing the old numbers, shop · using create issue, Working"
ok "how long" "$(ev "/^[01]:[0-5][0-9]$/.test([...$P._cards.values()][0]._time.text)")" true
shot agents-page
N=$(asked); sleep 6; N=$(($(asked) - N)); ok "asked every two seconds while open ($N in 6 s)" "$([ $N -ge 2 ] && [ $N -le 4 ] && echo yes)" yes
inside() { ev "(function(){ const [x, y] = $P.get_transformed_position(), [w] = $P.get_transformed_size(); return [...$P._cards.values()].every(c => { const go = a => { const [ax] = a.get_transformed_position(), [aw] = a.get_transformed_size(); return ax >= x - 0.5 && ax + aw <= x + w + 0.5 && a.get_children().every(go); }; return go(c); }); })()"; }
ok "all within the page" "$(inside)" true
agents 7 2; sleep 3; ok "seven of them" "$(ev "$P._cards.size")" 7; ok "within the page too" "$(inside)" true; shot agents-many
OTHER=$(gdbus call --session --dest org.niro.island.Daemon --object-path /org/niro/island/Daemon --method org.freedesktop.DBus.Properties.Get org.niro.island.Orca1 Agents 2>&1)
ok "no other program may read them" "$(grep -c AccessDenied <<< "$OTHER") $(grep -c login <<< "$OTHER")" "1 0"
agents 0 0; sleep 3; ok "none left: no tab, no circle" "$(ev "$P.available") $(circle)" "false none"
ev "$C.collapse(); 1" > /dev/null; agents 2 0; sleep 1
isl_set strv hidden-pages "['agents']"; sleep 1; N=$(asked); sleep 7
ok "left out in Settings: no tab, and Orca is not asked" "$(ev "$P.available") $(($(asked) - N))" "false 0"
echo '{"ok": false, "error": {"message": "closed"}}' > "$HOME/orca.json"; isl_set strv hidden-pages "[]"; sleep 2; N=$(asked); sleep 22
ok "Orca closed: asked once" "$(($(asked) - N)) $(ev "$P.available")" "0 false"
