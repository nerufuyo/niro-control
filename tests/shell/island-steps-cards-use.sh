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
check 'open, the timer keeps its circle' "$S.right.name + ' ' + $S.right.shown + ' ' + $S.left.shown" 'focus true false'
do_ "$S.right.button.emit('clicked', 1)"
check 'its circle opens the timer' "$C._expanded.page.name + ' ' + ($C._island._view === $C._cards)" 'focus true'
before=$(ev "$C._daemon.state.pomodoro.duration_ms")
do_ "$P.buttons[1].emit('clicked', 1)" 1
check '+5 min makes it longer' "$C._daemon.state.pomodoro.duration_ms - $before" 300000
do_ "$P.buttons[2].emit('clicked', 1)" 1
check 'Pause pauses it' "$C._daemon.state.pomodoro.running + ' ' + $P.buttons[2].label" 'false Resume'
STRIP="$C._cards.last_child"; pick() { do_ "$1._items.find(i => i.page.name === '$2').button.emit('clicked', 1)" "${3:-0.7}"; }
check 'the row below has every page, the open one lit' "$STRIP._items.every(i => i.button.visible === i.page.available) + ' ' + $STRIP._items.filter(i => i.button.checked).map(i => i.page.name)" 'true focus'
pick "$STRIP" reminders
check 'one press opens another card' "$P.title.text + ' ' + $P.value.text + ' ' + ($C._island._view === $C._cards)" 'First 0/2 true'
FIELD() { check "$1" "$C._island._view === $C._expanded && $C._expanded.page.name + ' ' + $C._expanded.page._entry.clutter_text.has_key_focus() + ' ' + Boolean($C._keyboardGrab)" "$2 true true"; do_ "$C.collapse()" 1; do_ "$C.expand('$3', {card: true})"; }
do_ "$P.buttons[0].emit('clicked', 1)" 1
FIELD 'Add opens the page with its field ready to type in' reminders calendar
do_ "$P.buttons[0].emit('clicked', 1)" 1
FIELD 'and so does the + of the calendar' calendar reminders
do_ "$P.buttons[1].emit('clicked', 1)" 1
check 'Done ticks the task off' "$P.title.text + ' ' + $P.value.text" 'Second 1/2'
do_ "$C._expanded.stepPage(1)"
check 'the keyboard turns to the next card' "$C._island._view === $C._cards && $C._expanded.page.name !== 'reminders'" true
do_ "$P.rows[0].emit('clicked', 1)" 1
check 'a heading opens the page in full' "$C._island._view === $C._expanded" true
pick "$C._expanded._strip" calendar 1
check 'one press opens another page in full' "$C._expanded.page.name + ' ' + ($C._island._view === $C._expanded)" 'calendar true'
pick "$C._expanded._strip" calendar 1
check 'its own icon goes back to the card' "$C._expanded.page.name + ' ' + ($C._island._view === $C._cards)" 'calendar true'
pick "$STRIP" calendar 1
check 'and again to the page' "$C._island._view === $C._expanded" true
do_ "$C.collapse()" 1
check 'closed, nothing ticks' "$C._cards._tick" 0
isl_set string beside-clock "'none'"; sleep 1
check 'none asked for, none shown' "$S.left.shown || $S.right.shown" false
check 'the second is back in the island' "$C._compact._right.child !== $C._compact._bars" true
isl_set string beside-clock "'two'"; isl_set string auto-hide "'always'"; sleep 2.5
check 'auto-hidden, the circles go up with it' "$S.right.button.translation_y === $C._island._lift" true
