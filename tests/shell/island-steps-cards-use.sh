# What the cards and circles do when used: each line is a check, "ok" or "FAIL".
#   tests/shell/island-session.sh tests/shell/island-steps-cards-use.sh <outdir>
source "$HERE/island-steps-lib.sh"
isl_set string auto-hide "'off'"
D() { gdbus call --session --dest org.niro.island.Daemon --object-path /org/niro/island/Daemon --method "org.niro.island.$@" > /dev/null 2>&1; }
check() { local got; got=$(ev "String($2)" | tr -d '"'); [ "$got" = "$3" ] && echo "ok   $1" || echo "FAIL $1: $got, not $3"; }
do_() { ev "$1; 1" > /dev/null; sleep "${2:-0.7}"; }
S="$C._circles._slots"; P="$C._cards._parts"
start_player; sleep 1; PLAY Play; D Todo1.Add 'First'; D Todo1.Add 'Second'; D Pomodoro1.Start; sleep 1.5
check 'closed, the timer has a circle beside the song' "$S.right.name + ' ' + $S.right.shown + ' ' + $S.left.shown" 'focus true false'
check 'the second is not in the island too' "$C._compact._right.child === $C._compact._bars" true
do_ "$C.expand()"
check 'it opens as a card' "$C._island._view === $C._cards" true
check 'on the song' "$P.title.text" 'Glass Hours'
check 'open, a circle on each side' "$S.left.name + ' ' + $S.right.name" 'focus all'
do_ "$S.left.button.emit('clicked', 1)"
check 'its circle opens the timer' "$C._expanded.page.name + ' ' + ($C._island._view === $C._cards)" 'focus true'
before=$(ev "$C._daemon.state.pomodoro.duration_ms")
do_ "$P.buttons[1].emit('clicked', 1)" 1
check '+5 min makes it longer' "$C._daemon.state.pomodoro.duration_ms - $before" 300000
do_ "$P.buttons[2].emit('clicked', 1)" 1
check 'Pause pauses it' "$C._daemon.state.pomodoro.running + ' ' + $P.buttons[2].label" 'false Resume'
do_ "$S.right.button.emit('clicked', 1)"
check 'All shows every page' "$C._cards.all + ' ' + $S.right.button.checked" 'true true'
do_ "$S.right.button.emit('clicked', 1)"
check 'and again goes back to the card' "$C._cards.all + ' ' + $C._expanded.page.name" 'false focus'
do_ "$C._cards.emit('show-card', 'reminders')"
check 'a tile opens its card' "$P.title.text + ' ' + $P.value.text" 'First 0/2'
do_ "$P.buttons[1].emit('clicked', 1)" 1
check 'Done ticks the task off' "$P.title.text + ' ' + $P.value.text" 'Second 1/2'
do_ "$C._expanded.stepPage(1)"
check 'the keyboard turns to the next card' "$C._island._view === $C._cards && $C._expanded.page.name !== 'reminders'" true
do_ "$P.rows[0].emit('clicked', 1)" 1
check 'a heading opens the page in full' "$C._island._view === $C._expanded" true
do_ "$S.right.button.emit('clicked', 1)" 1
check 'and All leads back from it' "$C._island._view === $C._cards && $C._cards.all" true
do_ "$C.collapse()" 1
check 'closed, nothing ticks' "$C._cards._tick" 0
isl_set string beside-clock "'none'"; sleep 1
check 'none asked for, none shown' "$S.left.shown || $S.right.shown" false
check 'the second is back in the island' "$C._compact._right.child !== $C._compact._bars" true
isl_set string beside-clock "'two'"; isl_set string auto-hide "'always'"; sleep 2.5
check 'auto-hidden, the circles go up with it' "$S.right.button.translation_y === $C._island._lift" true
