# Commands run through niro-run, in the island: the circle that fills, the page, and the alert as one ends, with a real niro-run and island-daemon.
#   DAEMON=target/debug/island-daemon tests/shell/island-session.sh tests/shell/island-steps-commands.sh <outdir>      (pictures commands-*.png)
# niro-run is taken from beside DAEMON (cargo build -p island-daemon -p niro-run).
source "$HERE/island-steps-lib.sh"
isl_set string auto-hide "'off'"
gsettings set org.gnome.desktop.interface enable-hot-corners false   # the pointer starts in one
ok() { [ "$2" = "$3" ] && echo "PASS $1" || echo "FAIL $1: $2, not $3"; }
RUN="$(dirname "$(readlink -f "$DAEMON")")/niro-run"; P="$C._expanded.pageNamed('commands')"
# go <go file> <name> <script>: runs until the go file is there, then ends as the script does.
go() { "$RUN" --name "$2" bash -c "$3; while [ ! -e '$WORK/$1' ]; do sleep 0.1; done; ${4:-exit 0}" & echo $! >> "$WORK/pids"; }
circle() { ev "(Object.values($C._circles._slots).filter(s => s.shown && s.name === 'commands').map(s => s.ring.progress.toFixed(2))[0] ?? 'none')" | tr -d '"'; }
texts() { ev "$P._grid.get_children().map(c => [c._name.text, c._status.text, c._when.text.split(' ')[0]].join(', ')).join(' | ')" | tr -d '"'; }
alert() { ev "($C._presentation === 'peek' ? $C._alert.title + ' / ' + $C._alert.subtitle.replace(/[0-9]+:[0-9]+/, 'N') + ' / ' + $C._alert.tone : 'none')" | tr -d '"'; }
ok "no tab with no command" "$(ev "$P.available")" false
"$RUN" true; sleep 2.5; ok "one that ends at once is never shown" "$(ev "$P.available") $(alert)" "false none"
go one 'make test' "'$RUN' --percent 40"; sleep 2.8
ok "the circle fills as the command says" "$(circle)" 0.40; shot commands-closed
ok "while it is the only one" "$(texts)" "make test, 40%, Started"
touch "$WORK/one"; sleep 1.2
ok "as it ends, the island says so" "$(alert)" "make test finished / After N / good"; shot commands-finished
ok "and the circle goes" "$(circle)" none
ok "said once: island-daemon knows" "$(ev "$C._daemon.state.commands[0].seen")" true
ev "$C._dismissAlert(true); 1" > /dev/null; sleep 0.8
go two 'Backup' true 'exit 3'; go three 'cargo build --with a name far too long for the card it is shown on' "'$RUN' --percent 71.6"; go stop 'npm run dev' true 'exit 130'; sleep 2.8
touch "$WORK/two"; sleep 1.2
ok "a failure says its code" "$(alert)" "Backup failed / After N · exit code 3 / bad"; shot commands-failed
ev "$C._dismissAlert(true); 1" > /dev/null; sleep 0.8; touch "$WORK/stop"; sleep 1.2
ok "one stopped by hand says nothing" "$(alert)" none
ev "$C.expand('commands'); 1" > /dev/null; sleep 1.5
ok "its page has them all, running ones first" "$(texts)" "cargo build --with a name far too long for the card it is shown on, 71%, Started | npm run dev, Stopped, Ended | Backup, Failed, Ended | make test, Finished, Ended"
ok "within the page" "$(ev "(function(){ const [x, y] = $P.get_transformed_position(), [w, h] = $P.get_transformed_size(); return [...$P._cards.values()].every(c => { const go = a => { const [ax, ay] = a.get_transformed_position(), [aw, ah] = a.get_transformed_size(); return ax >= x - 0.5 && ax + aw <= x + w + 0.5 && ay + ah <= y + h + 0.5 && a.get_children().every(go); }; return go(c); }); })()")" true
shot commands-page
touch "$WORK/three"; sleep 1.2; ok "one that ends in view is not said again" "$(ev "$C._presentation + ' ' + $C._daemon.state.commands.every(r => r.seen)" | tr -d '"')" "expanded true"
ev "$C.collapse(); 1" > /dev/null; sleep 0.8
OTHER=$(gdbus call --session --dest org.niro.island.Daemon --object-path /org/niro/island/Daemon --method org.freedesktop.DBus.Properties.Get org.niro.island.Commands1 Commands 2>&1)
ok "no other program may read them" "$(grep -c AccessDenied <<< "$OTHER") $(grep -c Backup <<< "$OTHER")" "1 0"
isl_set strv hidden-pages "['commands']"; go four 'Hidden' true 'exit 1'; sleep 2.5; touch "$WORK/four"; sleep 1
ok "left out in Settings: no tab, circle or alert" "$(ev "$P.available") $(circle) $(alert)" "false none none"
# Killed outright: known all the same.
isl_set strv hidden-pages "[]"; go never 'Killed' true; K=$!; sleep 2.5; kill -9 $K; sleep 1.2
ok "one killed outright is known to have ended" "$(alert)" "Killed failed / After N · exit code 137 / bad"
# island-daemon gone: the command runs and ends as ever.
kill "$DAEMON_PID"; "$RUN" bash -c 'exit 5'; ok "with island-daemon gone it runs all the same" $? 5
