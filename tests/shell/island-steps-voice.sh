# The assistant's view in a live shell: its face keeps the form it was opened with, its frames stop while the island is hidden, answers
# from island-daemon (a list parsed anew each time) rise into the open conversation, and with motion off the face is settled at once and
# "Still working" still shows. Sourced by island-session.sh:
#   tests/shell/island-session.sh tests/shell/island-steps-voice.sh <outdir>      (prints ok/FAIL lines and ISLAND_VOICE_FAILS n)
source "$HERE/island-steps-lib.sh"
FAILS=0
ok() { if [ "$2" = "$3" ]; then echo "ok   $1"; else echo "FAIL $1 (got $2, wanted $3)"; FAILS=$((FAILS + 1)); fi; }
sleep 3
V="$C._voice"
ev "$C._openVoice({typing: true}); 1" > /dev/null; sleep 1.5
ok "opened to type: the face is typing" "$(ev "$V._face.bot.form")" '"typing"'
ev "(function(){ globalThis.__n = 0; const o = $V._tick; $V._tick = function(){ __n++; return o.call(this); }; return 1; })()" > /dev/null
sleep 1; ok "shown: it animates" "$([ "$(ev "__n")" -gt 20 ] && echo yes)" yes
ev "$C._island.hide(); 1" > /dev/null; sleep 0.3; ev "__n = 0; 1" > /dev/null; sleep 1
ok "island hidden: no frames in 1 s" "$(ev "__n")" 0
ev "$C._island.show(); 1" > /dev/null; sleep 0.3; ev "__n = 0; 1" > /dev/null; sleep 1
ok "shown again: it animates" "$([ "$(ev "__n")" -gt 20 ] && echo yes)" yes
ok "  and the face is still typing" "$(ev "$V._face.bot.form")" '"typing"'
# a list parsed anew with two more items, as island-daemon sends it, with the conversation open
ev "(function(){ globalThis.__items = [{role: 'user', text: 'hello', at: 1000}, {role: 'assistant', text: 'hi there', at: 2000}]; $V.setHistory(JSON.parse(JSON.stringify(__items))); $V.openChat(); return 1; })()" > /dev/null
sleep 1.2
ev "(function(){ $V.setHistory(JSON.parse(JSON.stringify([...__items, {role: 'user', text: 'more', at: 3000}, {role: 'assistant', text: 'sure', at: 4000}]))); globalThis.__rows = $V._chat._list.get_children().map(r => r.opacity); return 1; })()" > /dev/null
ok "new answers start unseen, the old rows stay" "$(ev "JSON.stringify(__rows)")" '"[255,255,255,0,0]"'
sleep 0.8
ok "  and have risen into place" "$(ev "JSON.stringify($V._chat._list.get_children().map(r => r.opacity))")" '"[255,255,255,255,255]"'
ev "$C.collapse(); 1" > /dev/null; sleep 2
ok "closed: the frames stop" "$(ev "$V._timeline.is_playing()")" false
# motion off: no timeline, so the face is settled at once and the time at work is kept by a slow timer
isl_set string motion-preset "'off'"; sleep 0.5
ev "$C._openVoice({typing: true}); 1" > /dev/null; sleep 1.5
ok "motion off: no frames" "$(ev "$V._timeline.is_playing()")" false
ok "  the face is typing, at its full size" "$(ev "$V._face.bot.form + ' ' + ($V._face.bot.time - $V._face.bot._formAt >= 0.3)")" '"typing true"'
ev "$V.setState({phase: 'thinking'}); $V._stepAt = Date.now() / 1000 - 600; $V._workingAt = Date.now() / 1000 - 75; $C._render(); 1" > /dev/null; sleep 2.5
ok "  at work for a while: it says so" "$(ev "$V._still.visible + ' ' + $V._still.text.startsWith('Still working')")" '"true true"'
ok "  and the face thinks, at its full size" "$(ev "$V._face.bot.form + ' ' + ($V._face.bot.time - $V._face.bot._formAt >= 0.3)")" '"thinking true"'
ev "$C.collapse(); 1" > /dev/null; sleep 2
ok "  closed: its timer is gone" "$(ev "Boolean($V._stillTimer)")" false
isl_set string motion-preset "''"
echo "ISLAND_VOICE_FAILS $FAILS"
