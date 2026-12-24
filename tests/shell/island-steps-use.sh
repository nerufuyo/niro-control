# What the open island and its circles do when used: each line is a check, "ok" or "FAIL".
#   tests/shell/island-session.sh tests/shell/island-steps-use.sh <outdir>
source "$HERE/island-steps-lib.sh"
isl_set string auto-hide "'off'"
D() { gdbus call --session --dest org.niro.island.Daemon --object-path /org/niro/island/Daemon --method "org.niro.island.$@" > /dev/null 2>&1; }
check() { local got; got=$(ev "String($2)" | tr -d '"'); [ "$got" = "$3" ] && echo "ok   $1" || echo "FAIL $1: $got, not $3"; }
do_() { ev "$1; 1" > /dev/null; sleep "${2:-0.7}"; }
S="$C._circles._slots"; X="$C._expanded"; NOW="$X.page.name + ' ' + ($C._island._view === $X)"
group() { do_ "$X._strip._items.find(i => i.label === '$1').button.emit('clicked', 1)"; }
name() { do_ "$X._names.find(n => n.page.name === '$1').button.emit('clicked', 1)"; }
LIT="$X._strip._items.filter(i => i.button.checked).map(i => i.label)"
# (before the timer: a focus session turns Do Not Disturb on, and this waits for it to end)
do_ "$C._settings.set_string('update-shown', ''); $C._daemon.state.updates = '99.0.0'; $C._onLatest()" 1.2
check 'a newer version is said, with its button' "$C._alert?.title + ' ' + $C._alert?.action?.label" 'Niro Control 99.0.0 is out Update'
do_ "$C._dismissAlert(false); $C._render()" 1
start_player; sleep 1; PLAY Play; D Todo1.Add 'First'; D Pomodoro1.Start; sleep 1.5
check 'closed, the timer has a circle beside the song' "$S.right.name + ' ' + $S.right.shown + ' ' + $S.left.shown" 'focus true false'
check 'the second is not in the island too' "$C._compact._right.child === $C._compact._bars" true
do_ "$C.expand()"
check 'one step: it opens in full, on the song' "$NOW" 'music true'
check 'six named groups at the most, one lit' "$X._strip._items.length + ' ' + $LIT" '6 Now'
check 'open, the timer keeps its circle' "$S.right.name + ' ' + $S.right.shown + ' ' + $S.left.shown" 'focus true false'
do_ "$S.right.button.emit('clicked', 1)"
check 'its circle opens the timer in full' "$NOW" 'focus true'
group Today
check 'a press on a group opens it' "$LIT + ' ' + ($C._island._view === $X)" 'Today true'
name reminders; check 'a name in the heading opens the page beside it' "$NOW" 'reminders true'
name calendar; check 'and back' "$NOW" 'calendar true'
group System; group Today
check 'a group opens on the page it was left on' "$X.page.name" calendar
check 'the heading names the pages of the group, the open one lit' "$X._names.filter(n => n.button.visible && n.button.checked).map(n => n.page.name)" calendar
before=$(ev "$X.page.name" | tr -d '"'); do_ "$X.stepPage(1)"
check 'the keyboard turns to another page' "$X.page.name !== '$before' && $C._island._view === $X" true
do_ "$X.showTab(1)"; check 'Ctrl+1 is the first group' "$LIT" Now
do_ "$C.collapse()" 1
isl_set string beside-clock "'none'"; sleep 1
check 'none asked for, none shown' "$S.left.shown || $S.right.shown" false
check 'the second is back in the island' "$C._compact._right.child !== $C._compact._bars" true
isl_set string beside-clock "'two'"; isl_set string auto-hide "'always'"; sleep 2.5
check 'auto-hidden, the circles go up with it' "$S.right.button.translation_y === $C._island._lift" true
