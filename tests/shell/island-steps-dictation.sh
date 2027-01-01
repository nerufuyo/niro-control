# Dictation with its real shortcut: into an app, into a terminal, and everything that can go wrong, with a stand-in microphone and
# speech recogniser and a real island-daemon.
#   DAEMON=target/debug/island-daemon tests/shell/island-session.sh tests/shell/island-steps-dictation.sh <outdir>      (pictures dictation-*.png)
source "$HERE/island-steps-lib.sh"
isl_set string auto-hide "'off'"
gsettings set org.gnome.desktop.interface enable-hot-corners false   # the pointer starts in one
ok() { [ "$2" = "$3" ] && echo "PASS $1" || echo "FAIL $1: $2, not $3"; }
# keys <1 down, 0 up> <input code>…: Super 125, Shift 42, I 23.
keys() { local way=$1; shift; ev "(function(){ for (const code of [$(IFS=,; echo "$*")]) $C._clipboard.keyboard.notify_key(imports.gi.GLib.get_monotonic_time(), code, $way); return 1; })()" > /dev/null; }
press() { keys 1 125 42 23; keys 0 23 42 125; }
alert() { ev "($C._presentation === 'peek' ? $C._alert.title + ' / ' + $C._alert.subtitle : 'none')" | tr -d '"'; }
phase() { ev "$C._daemon.state.dictation?.phase" | tr -d '"'; }
copied() { ev "(function(){ const {St} = imports.gi; globalThis.__clip = ''; St.Clipboard.get_default().get_text(St.ClipboardType.CLIPBOARD, (_, text) => (globalThis.__clip = text)); return 1; })()" > /dev/null; sleep 0.3; ev "__clip" | tr -d '"'; }
say() { printf '%s' "$1" > "$WORK/say"; }
window() { WAYLAND_DISPLAY="niro-isl-$PPID" GDK_BACKEND=wayland gjs "$HERE/dictation-app.js" "$1" "$2" > /dev/null 2>&1 & echo $! >> "$WORK/pids"; front "$1"; }
front() { for _ in $(seq 20); do ev "(function(){ const w = global.get_window_actors().map(a => a.meta_window).find(w => w.title === '$1'); w?.activate(global.get_current_time()); return 1; })()" > /dev/null; [ "$(ev "global.display.focus_window?.title" | tr -d '"')" = "$1" ] && break; sleep 0.3; done; sleep 0.3; }
recording() { pgrep -cf "$WORK/bin/pw-record"; }
daemon_up() {
    ev "$C._daemon.start(); 1" > /dev/null; sleep 1.5
    DAEMON_PID=$(gdbus call --session --dest org.freedesktop.DBus --object-path /org/freedesktop/DBus --method org.freedesktop.DBus.GetConnectionUnixProcessID org.niro.island.Daemon | grep -oE '[0-9]+' | tail -1); echo "$DAEMON_PID" >> "$WORK/pids"
}
dictate() { say "$1"; press; sleep 0.8; press; sleep 1.6; }

window org.niro.TestNotes "$WORK/notes"
press; sleep 0.8; ok "not set up, it says so" "$(alert)" "Voice isn’t set up / Set up downloads speech recognition, once."; shot dictation-set-up
ev "$C._dismissAlert(true); 1" > /dev/null; sleep 0.5; press; sleep 0.8; ok "and says so again" "$(alert)" "Voice isn’t set up / Set up downloads speech recognition, once."
ev "$C._dismissAlert(true); 1" > /dev/null

# A microphone that hisses (silent with the file `muted` there), and a recogniser that hears what `say` holds.
mkdir -p "$WORK/bin" "$WORK/data/island/models"; : > "$WORK/data/island/models/ggml-small-q8_0.bin"
cat > "$WORK/bin/pw-record" <<END
#!/bin/bash
while :; do if [ -e "$WORK/muted" ]; then head -c 1600 /dev/zero; else head -c 1600 /dev/urandom; fi || exit; sleep 0.045; done
END
cat > "$WORK/bin/island-whisper" <<END
#!/bin/bash
echo '{"ready":true,"device":"cpu"}'
while read -r line; do ls -l "$WORK/run" | grep island-voice >> "$WORK/recordings"; sleep 0.7; printf '{"text":"%s"}\n' "\$(cat "$WORK/say")"; done
END
chmod +x "$WORK"/bin/*
gdbus call --session --dest org.freedesktop.DBus --object-path /org/freedesktop/DBus --method org.freedesktop.DBus.UpdateActivationEnvironment "{'PATH': '$WORK/bin:$PATH'}" > /dev/null
kill "$DAEMON_PID"; sleep 1; daemon_up

say 'Halo dunia.'; press; sleep 1
ok "one press listens" "$(alert)" "Dictating / Super+Shift+I writes it in the app in front"; shot dictation-listening
press; sleep 0.4; ok "the next makes out what was said" "$(alert)" "Writing / In the app in front, in a moment"; shot dictation-writing
sleep 1.3; ok "and writes it in the app in front" "$(cat "$WORK/notes" 2>/dev/null)|" "Halo dunia. |"; shot dictation-written
ok "the alert is gone, the microphone off" "$(alert) $(phase) $(recording)" "none idle 0"
ok "the recording was the user's alone, and is gone" "$(grep -c -- '^-rw-------' "$WORK/recordings") $(ls "$WORK/run" | grep -c island-voice)" "1 0"
ev "(function(){ const {St} = imports.gi; St.Clipboard.get_default().set_text(St.ClipboardType.CLIPBOARD, 'mine'); return 1; })()" > /dev/null
dictate 'Baris satu,\nbaris dua — “selesai”.'; ok "pasted where it can not be typed, as one line" "$(cat "$WORK/notes")|" "Halo dunia. Baris satu, baris dua — “selesai”. |"
sleep 1; ok "the clipboard is as it was" "$(copied)" mine

say 'Masih ditekan.'; press; sleep 0.8; keys 1 125 42 23; sleep 1.3
ok "nothing is typed while the shortcut is held" "$(grep -c ditekan "$WORK/notes")" 0
keys 0 23 42 125; sleep 0.5; ok "and is once it is let go" "$(grep -c 'Masih ditekan. $' "$WORK/notes")" 1

window org.niro.TestTerminal "$WORK/terminal"
dictate 'rm -rf build\n'; ok "a terminal gets it on its line" "$(cat "$WORK/terminal")|" "rm -rf build |"
dictate 'echo satu\r\necho “dua”\ttiga'; ok "pasted there too" "$(cat "$WORK/terminal")|" "rm -rf build echo satu echo “dua” tiga |"; shot dictation-terminal
ok "and Enter is never pressed, there or in the app" "$(cat "$WORK"/*.enter 2>/dev/null | wc -l)" 0
keys 1 28; keys 0 28; sleep 0.3; ok "(one that is pressed would show)" "$(cat "$WORK/terminal.enter" | wc -l)" 1

say 'Ke mana ini?'; press; sleep 0.8; press; sleep 0.1; front org.niro.TestNotes; sleep 1.2
ok "another window came in front: copied instead" "$(alert)" "What you said is copied / Paste it where you want it"; shot dictation-copied
ok "the words are on the clipboard, in neither window" "$(copied) $(cat "$WORK/notes" "$WORK/terminal" | grep -c mana)" "Ke mana ini? 0"
ev "$C._dismissAlert(true); 1" > /dev/null; sleep 0.5

say 'Batal.'; press; sleep 0.8; ok "listening" "$(phase) $(recording)" "listening 1"
ev "$C._alert.action.callback(); 1" > /dev/null; sleep 1.2; ok "Cancel forgets it" "$(alert) $(phase) $(recording) $(grep -c Batal "$WORK/notes")" "none idle 0 0"
press; sleep 0.8; ev "$C._dismissAlert(true); 1" > /dev/null; sleep 0.5; ok "putting the alert away does too" "$(phase) $(recording)" "idle 0"
press; sleep 0.8; ev "$C._onVoiceKey(); 1" > /dev/null; sleep 0.5; ok "and so does talking to the assistant" "$(phase)" idle
press; sleep 0.8; ok "which closes for dictation" "$(ev "$C._voiceOpen") $(phase)" "false listening"; press; sleep 1.6
say ''; press; sleep 0.8; press; sleep 1.4; ok "nothing said" "$(alert)" "Didn’t catch that / Check the microphone and dictate again."
ev "$C._dismissAlert(true); 1" > /dev/null; touch "$WORK/muted"; press; sleep 9; ok "a muted microphone" "$(alert)" "The microphone is muted / Unmute it and dictate again."; rm "$WORK/muted"
ev "$C._dismissAlert(true); 1" > /dev/null

OTHER=$(for call in "Start {}" Stop Cancel; do gdbus call --session --dest org.niro.island.Daemon --object-path /org/niro/island/Daemon --method org.niro.island.Dictation1.$call 2>&1; done)
ok "no other program may dictate" "$(grep -c AccessDenied <<< "$OTHER")" 3
isl_set strv dictation-shortcut "[]"; press; sleep 0.8; ok "with no shortcut it is off" "$(phase)" idle
isl_set strv dictation-shortcut "['<Super><Shift>i']"; sleep 0.3; press; sleep 0.8; ok "back on" "$(phase) $(recording)" "listening 1"
kill "$DAEMON_PID"; sleep 0.8; ok "island-daemon gone half-way: it says so, and nothing listens" "$(alert) $(recording)" "Dictation stopped / Niro’s background service restarted. Dictate again. 0"
daemon_up
press; sleep 0.8; ok "the next works again" "$(phase) $(recording)" "listening 1"
gnome-extensions disable island@niro.local; sleep 1; ok "turned off (the screen locks), nothing listens" "$(recording)" 0
