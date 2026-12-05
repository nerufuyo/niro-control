# The bar under the Downloads stack while a file grows: its pulse keeps going. The folder is scanned about once a second as the file changes,
# and each scan used to set the bar back to full (cutting a fade half-way), so it never got below 255 for long. Sourced by dock-session.sh:
#   tests/shell/dock-session.sh shell/dock tests/shell/dock-download-steps.sh <outdir>      (prints ok/FAIL lines and DOCK_DOWNLOAD_FAILS n)
sleep 4
FAILS=0
ok() { if [ "$2" = 1 ]; then echo "ok   $1"; else echo "FAIL $1 ($3)"; FAILS=$((FAILS + 1)); fi; }
DS="Main.extensionManager.lookup('dock@niro.local').stateObj.getSettings()"
mkdir -p "$HOME/Downloads"
printf 'XDG_DOWNLOAD_DIR="$HOME/Downloads"\n' > "$XDG_CONFIG_HOME/user-dirs.dirs"
ev "imports.gi.GLib.reload_user_special_dirs_cache(); $DS.set_boolean('stack-downloads', true); 1" > /dev/null
sleep 3
( for i in $(seq 1 90); do echo "chunk $i" >> "$HOME/Downloads/big.iso.crdownload"; sleep 0.2; done ) &
WRITER=$!
BAR="(function(){ const find = a => { if (a.style_class && a.style_class.indexOf('dock-download-bar') >= 0) return a; for (const c of a.get_children()) { const r = find(c); if (r) return r; } return null; }; const b = find(global.stage); return b ? (b.visible ? b.opacity : -1) : -2; })()"
sleep 2
SAMPLES=""
for i in $(seq 1 100); do SAMPLES="$SAMPLES $(ev "$BAR")"; sleep 0.1; done
kill $WRITER 2>/dev/null; wait $WRITER 2>/dev/null
# the target opacity read every 0.1 s: it alternates 255 / 90 every 0.8 s; a scan cutting the fade made the 90 stretches one or two samples long
LONGEST=$(echo "$SAMPLES" | tr ' ' '\n' | awk '$1 == 90 { run++; if (run > m) m = run; next } { run = 0 } END { print m + 0 }')
FLIPS=$(echo "$SAMPLES" | tr ' ' '\n' | awk '$1 == 255 && p == 90 { n++ } NF { p = $1 } END { print n + 0 }')
ok "a download shows its bar" "$([ "$(echo "$SAMPLES" | tr ' ' '\n' | grep -c '^255$')" -gt 0 ] && echo 1 || echo 0)" "never full: $SAMPLES"
ok "the bar pulses on (it fades down for about 0.8 s at a time)" "$([ "$LONGEST" -ge 5 ] && echo 1 || echo 0)" "longest fade-down $LONGEST samples"
ok "and keeps pulsing" "$([ "$FLIPS" -ge 3 ] && echo 1 || echo 0)" "$FLIPS pulses in 10 s"
N=$(grep -ciE 'already disposed|JS ERROR|Exception|TypeError|CRITICAL' "$WORK/shell.log"); ok "shell log clean" "$([ "$N" = 0 ] && echo 1 || echo 0)" "$N error lines"
echo "DOCK_DOWNLOAD_FAILS $FAILS"
