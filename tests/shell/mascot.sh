#!/bin/bash
# Niro the slime in a real GNOME Shell (headless): that it costs nothing while it is off or out of sight, that the Niro Devices page shows the
# right mood for each case, and that a calm one on screen stays cheap. Run through tests/shell/run-staged.sh (`run-staged.sh mascot`).
# Needs a built daemon. With NIRO_SHOTS=<dir> it also saves a screenshot of each case.
set -u
export GSETTINGS_BACKEND=${GSETTINGS_BACKEND:-memory}   # never the real dconf: the settings the test needs it sets itself
cd "$(dirname "$0")/../.."
# The test must not write the real ~/.local/share (Search's audit log, snips): run-staged.sh already isolates it, a direct run does here.
[ -n "${NIRO_TEST_ISOLATED:-}" ] || { export XDG_DATA_HOME; XDG_DATA_HOME=$(mktemp -d); }
LOG=$(mktemp); RUNTIME=$(mktemp -d); chmod 700 "$RUNTIME"; trap 'rm -f "$LOG"; rm -rf "$RUNTIME"' EXIT
SHOTS="${NIRO_SHOTS:-}"
FAILS=0
check() { if [ "$2" = "$3" ]; then echo "ok   $1"; else echo "FAIL $1: expected [$3], got [$2]"; FAILS=$((FAILS+1)); fi; }
below() { if awk -v a="$2" -v b="$3" 'BEGIN{exit !(a<b)}'; then echo "ok   $1 ($2 < $3)"; else echo "FAIL $1: $2 is not below $3"; FAILS=$((FAILS+1)); fi; }

# The headless shell writes gnome-shell-disable-extensions into its runtime dir, and in the real one a later crash of the real shell would switch off every extension.
export XDG_RUNTIME_DIR="$RUNTIME"
timeout 200 dbus-run-session -- bash -c '
gnome-shell --headless --wayland --no-x11 --unsafe-mode --wayland-display=niro-mascot --virtual-monitor 1440x900 > '"$LOG"' 2>&1 & SP=$!
sleep 22
gdbus call --session --dest org.gnome.Shell --object-path /org/gnome/Shell --method org.gnome.Shell.Eval "Main.extensionManager.enableExtension(\"island@niro.local\")" >/dev/null 2>&1; sleep 12
ev() { gdbus call --session --dest org.gnome.Shell --object-path /org/gnome/Shell --method org.gnome.Shell.Eval "$1" 2>&1 | sed -e "s/^(true, .//" -e "s/.)$//" -e "s/\\\\\"/\"/g"; }
shot() { [ -n "'"$SHOTS"'" ] && gdbus call --session --dest org.gnome.Shell.Screenshot --object-path /org/gnome/Shell/Screenshot --method org.gnome.Shell.Screenshot.Screenshot false false "'"$SHOTS"'/$1.png" >/dev/null 2>&1; true; }
C="Main.extensionManager.lookup(\"island@niro.local\").stateObj._controller"
PAGE="$C._expanded.pageNamed(\"niro\")"
stat() { ev "JSON.stringify([$PAGE._slime.frames, $PAGE._slime.drives, $PAGE._slime.paintMs])" | tr -d "[]\""; }
inject() { ev "$C._daemon.state.phones={phones:$1,pairing:$2}; $C._daemon.emit(\"changed\",\"phones\"); 1" >/dev/null; }
mood() { ev "$PAGE._slime.mood" | tr -d "\""; }

# 1. Off by default: nothing is drawn and no timer runs.
echo "OFF_HIDDEN $(ev "$PAGE.hidden")"
echo "OFF_FIRST $(stat)"
sleep 10
echo "OFF_LATER $(stat)"

# 2. On: each case has its mood.
ev "$C._settings.set_boolean(\"niro-device-page\", true); $C.expand(\"niro\"); 1" >/dev/null; sleep 3
phone() { echo "{id:\"$1\",name:\"$2\",connected:$3,android:\"15\",status:$4,media:null,notifications:0,news:0,mirroring:false}"; }
WELL="{battery:80,charging:false,wifi:true,signal:3,temp:34,ram:[2100,7500],storage:[41200,128000]}"
ON="$(phone a "Redmi 12" true "$WELL")"; OFF="$(phone b "POCO X8 Pro" false null)"
inject "[]" false; sleep 2; echo "CASE_NONE $(mood)"; shot mascot-curious
ev "$PAGE._code={rows:Array(49).fill(\"10\".repeat(24)+\"1\"),code:\"123456\"}; 1" >/dev/null
inject "[]" true; sleep 2; echo "CASE_CODE $(mood)"; shot mascot-listening
# How far the code, or what to do with it, goes past what shows (px): half a code cannot be scanned.
echo "CODE_CUT $(ev "(() => { const p=$PAGE, end=a=>a.get_transformed_position()[1]+a.get_transformed_size()[1], list=p._list.get_parent(); return Math.max(0, Math.round(Math.max(end(p._codeView)-end(p), end(p._list.get_first_child())-end(list)))) + (p._codeView.mapped ? 0 : 999); })()")"
inject "[$ON]" false; sleep 1.2; echo "CASE_PAIRED $(mood)"; shot mascot-love
sleep 5; echo "CASE_CALM $(mood)"
inject "[$(phone a "Redmi 12" false null)]" false; sleep 2; echo "CASE_AWAY $(mood)"; shot mascot-sad
inject "[$ON]" false; sleep 1.2; echo "CASE_BACK $(mood)"; shot mascot-happy
sleep 5
inject "[$(phone a "Redmi 12" true "{battery:9,charging:false,wifi:true}")]" false; sleep 2; echo "CASE_LOW $(mood)"; shot mascot-sleepy
inject "[$ON,$OFF]" false; sleep 6; echo "CARDS $(ev "$PAGE._list.get_n_children()")"; shot mascot-two

# 3. Calm on screen for half a minute: cheap.
A=$(stat); sleep 30; B=$(stat)
echo "CALM $A $B"

# 4. The island closed: nothing is drawn and no timer runs.
ev "$C.collapse(); 1" >/dev/null; sleep 4
A=$(stat); sleep 12; B=$(stat)
echo "CLOSED $A $B"
echo "ERRORS $(grep -c -E "JS ERROR|Gjs-CRITICAL|TypeError|ReferenceError" '"$LOG"')"
kill $SP 2>/dev/null' 2>&1 | grep -E "^(OFF_|CASE_|CODE_CUT|CARDS|CALM|CLOSED|ERRORS)" > "$LOG.out"

get() { grep "^$1 " "$LOG.out" | head -1 | cut -d" " -f2-; }
check "off by default: the page is hidden" "$(get OFF_HIDDEN)" "true"
check "off by default: not one frame is drawn" "$(get OFF_LATER | cut -d, -f1)" "0"
check "off by default: no driver wake-up in 10 s" "$(get OFF_LATER | cut -d, -f2)" "$(get OFF_FIRST | cut -d, -f2)"
check "no phone: curious" "$(get CASE_NONE)" "curious"
check "a code is open: listening" "$(get CASE_CODE)" "listening"
check "a code is open: all of it shows, with what to do" "$(get CODE_CUT)" "0"
check "a phone was just paired: love" "$(get CASE_PAIRED)" "love"
check "then calm" "$(get CASE_CALM)" "idle"
check "every phone away: sad" "$(get CASE_AWAY)" "sad"
check "a phone comes back: happy" "$(get CASE_BACK)" "happy"
check "a low battery: sleepy" "$(get CASE_LOW)" "sleepy"
check "two phones: a card each" "$(get CARDS)" "2"
read -r f0 d0 m0 f1 d1 m1 <<< "$(get CALM | tr "," " ")"
below "a calm slime on screen: frames a second" "$(awk -v a="$f0" -v b="$f1" 'BEGIN{printf "%.1f", (b-a)/30}')" 20
below "a calm slime on screen: milliseconds of drawing a second (a thousandth of a core each)" "$(awk -v a="$m0" -v b="$m1" 'BEGIN{printf "%.1f", (b-a)/30}')" 30
read -r f0 d0 m0 f1 d1 m1 <<< "$(get CLOSED | tr "," " ")"
check "island closed: no frame in 12 s" "$(awk -v a="$f0" -v b="$f1" 'BEGIN{print b-a}')" "0"
check "island closed: no driver wake-up in 12 s" "$(awk -v a="$d0" -v b="$d1" 'BEGIN{print b-a}')" "0"
check "no JS errors in the shell" "$(get ERRORS)" "0"
rm -f "$LOG.out"
echo
[ "$FAILS" = 0 ] && echo "mascot checks: all passed" || { echo "mascot checks: $FAILS failed"; exit 1; }
