# The room inside every painted box of the island (cards, "All", pages, alerts, the assistant), left against right and top against bottom:
# see padding.js. ALL=true says every box, not only the uneven ones.
#   MONITOR=1366x768 [PART=cards|pages|alerts] tests/shell/island-session.sh tests/shell/island-steps-padding.sh <outdir>
source "$HERE/island-steps-lib.sh"
isl_set string auto-hide "'off'"
isl_set string island-shape "'${SHAPE:-pill}'"
ev "$(< "$HERE/padding.js")" > /dev/null
# As a pill the island is drawn a little under the screen's edge: that is not room inside it.
BOX="(() => { const s = $C._island._stage, [x, y] = s.get_transformed_position(), [w, h] = s.get_transformed_size(); return [x, y + ($C._pillGapOn($C._onBar) ?? 0), x + w, y + h]; })()"
pad() { ev "__pad($2, {box: $BOX, all: ${ALL:-false}})" | tr -d '"' | sed 's/ ; /\n/g' | sed "s/^/$1: /" | grep -E "even|UNEVEN|rror" | tee -a "$OUT/padding.txt"; }
D() { gdbus call --session --dest org.niro.island.Daemon --object-path /org/niro/island/Daemon --method "org.niro.island.$@" > /dev/null 2>&1; }
: > "$OUT/padding.txt"
PART=${PART:-cards pages alerts}
case $PART in *cards*|*pages*)
    start_player; sleep 2; PLAY Play; sleep 1
    D Todo1.Add 'Send the invoice'; D Todo1.Add 'Water the plants'; D Pomodoro1.Start; sleep 1
    PAGES=$(ev "$C._expanded._pages.filter(p => !p.hidden).map(p => p.name).join(' ')" | tr -d '"');;
esac
case $PART in *cards*)
    for p in $PAGES; do ev "$C.expand('$p', {card: true}); 1" > /dev/null; sleep 0.9; pad "card $p" "$C._cards"; done
    ev "$C._showCard('all'); 1" > /dev/null; sleep 1.4; pad all "$C._cards"; ev "$C.collapse(); 1" > /dev/null; sleep 1;;
esac
case $PART in *pages*)
    for p in $PAGES; do ev "$C.expand('$p'); 1" > /dev/null; sleep 1.3; pad "page $p" "$C._expanded"; pad "page $p under its header" "$C._expanded.page"; done; ev "$C.collapse(); 1" > /dev/null; sleep 1;;
esac
case $PART in *alerts*)
    ev "import(Main.extensionManager.lookup('island@niro.local').dir.get_child('src').get_child('alerts.js').get_uri()).then(m => (globalThis.__alerts = m)); 1" > /dev/null; sleep 1
    clear_() { ev "$C._dismissAlert(false); $C._render(); 1" > /dev/null; sleep 0.6; }
    note() { gdbus call --session --dest org.freedesktop.Notifications --object-path /org/freedesktop/Notifications --method org.freedesktop.Notifications.Notify -- "$1" 0 "$2" "$3" "$4" "$5" '{}' 9000 > /dev/null; sleep 1.1; }
    note Messages mail-unread-symbolic 'Rani' 'Are we still on for lunch at noon? I can book the usual table.' '[]'; pad note "$C._island._view"; clear_
    note Messages mail-unread-symbolic 'Rani' 'Are we still on for lunch?' "['a', 'Mark as read']"; pad note-one "$C._island._view"; clear_
    note Phone call-start-symbolic 'Incoming call' 'Rani, mobile' "['a', 'Decline', 'b', 'Accept']"; pad note-two "$C._island._view"; clear_
    note Files folder-symbolic 'Copied' '' '[]'; pad note-title "$C._island._view"; clear_
    ev "$C._post(__alerts.osd(imports.gi.Gio.Icon.new_for_string('audio-volume-medium-symbolic'), '', 0.6, 1)); 1" > /dev/null; sleep 1.1; pad volume "$C._island._view"; clear_
    ev "$C._post(__alerts.capsLock(true)); 1" > /dev/null; sleep 1.1; pad caps "$C._island._view"; clear_
    ev "$C._post(__alerts.agentAsks({id: '1', provider: 'claude', project: 'website', tool: 'Bash', input: {command: 'npm run build && npm test'}, always: true}, $C._botLook, () => {})); 1" > /dev/null; sleep 1.6; pad asks "$C._island._view"; clear_
    ev "$C._openVoice({typing: true}); 1" > /dev/null; sleep 1.6; pad assistant "$C._island._view"
    ev "$C._voice.setState({phase: 'reply', heard: 'What is on my calendar tomorrow?', reply: 'Two things: the design review at 10:00 and lunch at 12:30.'}); $C._render(); 1" > /dev/null; sleep 1.6; pad answer "$C._island._view";;
esac
echo "ISLAND_PADDING_UNEVEN $(grep -c UNEVEN "$OUT/padding.txt")"
