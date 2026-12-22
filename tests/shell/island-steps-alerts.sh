# What the island says by itself and the assistant, one picture each, and the texts that do not fit: to look at after a change of style.
#   MONITOR=1366x768 [THEME=black] tests/shell/island-session.sh tests/shell/island-steps-alerts.sh <outdir>      (pictures alert-<name>.png)
source "$HERE/island-steps-lib.sh"
isl_set string auto-hide "'off'"
[ -n "${THEME:-}" ] && isl_set string island-theme "'$THEME'"
[ -n "${TINT:-}" ] && isl_set int glass-tint "$TINT"
[ -n "${SHAPE:-}" ] && isl_set string island-shape "'$SHAPE'"
ev "globalThis.__cut = a => { const o = []; const go = c => { if (!c.mapped || c.get_paint_opacity() < 20) return; if (c.clutter_text?.get_layout?.().is_ellipsized()) o.push(c.text); c.get_children().forEach(go); }; go(a); return o.join(' | '); }; import(Main.extensionManager.lookup('island@niro.local').dir.get_child('src').get_child('alerts.js').get_uri()).then(m => (globalThis.__alerts = m), e => (globalThis.__alerts = String(e))); 1" > /dev/null
sleep 1
look() {
    sleep "${2:-1.1}"; shot "alert-$1"
    echo "alert $1: $(ev "$C._island.width + 'x' + $C._island.height + ' at ' + $C._presentation + ' cut: ' + __cut($C._island._view)" | tr -d '"')"
}
clear_() { ev "$C._dismissAlert(false); $C._render(); 1" > /dev/null; sleep 0.6; }
note() { gdbus call --session --dest org.freedesktop.Notifications --object-path /org/freedesktop/Notifications --method org.freedesktop.Notifications.Notify -- "$1" 0 "$2" "$3" "$4" "$5" '{}' 9000 > /dev/null; }
note Messages mail-unread-symbolic 'Rani' 'Are we still on for lunch at noon? I can book the usual table.' '[]'; look note; clear_
note Messages mail-unread-symbolic 'Rani' 'Are we still on for lunch?' "['a', 'Mark as read']"; look note-one; clear_
note Phone call-start-symbolic 'Incoming call' 'Rani, mobile' "['a', 'Decline', 'b', 'Accept']"; look note-two; clear_
note Files folder-symbolic 'Copied' '' '[]'; look note-title; clear_
ev "$C._post(__alerts.osd(imports.gi.Gio.Icon.new_for_string('audio-volume-medium-symbolic'), '', 0.6, 1)); 1" > /dev/null; look volume; clear_
ev "$C._post(__alerts.capsLock(true)); 1" > /dev/null; look caps; clear_
ev "$C._post(__alerts.agentAsks({id: '1', provider: 'claude', project: 'website', tool: 'Bash', input: {command: 'npm run build && npm test'}, always: true}, $C._botLook, () => {})); 1" > /dev/null; look asks 1.6; clear_
ev "$C._openVoice({typing: true}); 1" > /dev/null; look assistant 1.6
ev "$C._voice.setState({phase: 'reply', heard: 'What is on my calendar tomorrow?', reply: 'Two things: the design review at 10:00 and lunch with Rani at 12:30.'}); $C._render(); 1" > /dev/null; look answer 1.6
