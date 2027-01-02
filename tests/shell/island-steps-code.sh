# A one-time code in a phone's notification: its Copy button in the alert and on the Notifications page, what it puts on the clipboard, and
# where the code must not go (the history, and so the phones; the AI; a shared screen; another program's notification). Codes are made up.
#   MONITOR=1366x768 [DAEMON=target/release/island-daemon] tests/shell/island-session.sh tests/shell/island-steps-code.sh <outdir>   (pictures code-*)
source "$HERE/island-steps-lib.sh"
isl_set string auto-hide "'off'"
V="$C._island._view"; N="$C._expanded.pageNamed('notifications')"
check() { [ "$2" = "$3" ] && echo "ok   $1" || echo "FAIL $1: $2, not $3"; }
until_() { for _ in $(seq 1 60); do [ "$(ev "Boolean($1)")" = true ] && return; sleep 0.1; done; echo "FAIL never came: $1"; }   # 4K is drawn slowly here
note() { gdbus call --session --dest org.freedesktop.Notifications --object-path /org/freedesktop/Notifications --method org.freedesktop.Notifications.Notify -- "$1" 0 phone "$2" "$3" "$4" '{}' 9000 > /dev/null; }
# One that comes as an alert, with its buttons ready to press.
alert() { note "$@"; until_ "$C._alert?.kind === 'notification' && $V.mapped"; sleep 0.6; }
away() { ev "$C._queue = []; $C._dismissAlert(false); $C._render(); 1" > /dev/null; until_ "!$C._alert"; }
ev "(function(){ const St = imports.gi.St, d = $C._daemon; d.state.phones = {phones: [{id: 'p1', name: 'POCO X8 Pro', owner: true, connected: true}], pairing: false, servers: []};
  globalThis.__kept = []; const call = d.call.bind(d); d.call = (service, method, ...args) => { if (service === 'clipboard') __kept.push(method + ' ' + args[0]); return call(service, method, ...args); };
  globalThis.__all = (a, test) => [...(test(a) ? [a] : []), ...a.get_children().flatMap(c => __all(c, test))];
  globalThis.__buttons = a => __all(a, b => b.mapped && b instanceof St.Button && b.label).map(b => b.label).join('|');
  globalThis.__press = (a, label) => __all(a, b => b.mapped && b.label === label)[0].emit('clicked', 1);
  globalThis.__cut = a => __all(a, c => c.mapped && c.label && c.get_child()?.get_layout?.().is_ellipsized()).length;
  globalThis.__out = (a, box) => { const [x] = box.get_transformed_position(); return __all(a, b => { if (!b.mapped || !b.label) return false; const [bx] = b.get_transformed_position(); return bx < x - 1 || bx + b.width > x + box.width + 1; }).length; };
  globalThis.__says = (a, what) => __all(a, t => t.mapped && (t.text ?? t.label ?? '').includes(what)).length;
  globalThis.__set = text => St.Clipboard.get_default().set_text(St.ClipboardType.CLIPBOARD, text);
  globalThis.__read = () => { globalThis.__clip = '?'; St.Clipboard.get_default().get_text(St.ClipboardType.CLIPBOARD, (_c, text) => (globalThis.__clip = text)); };
  return 1; })()" > /dev/null
clip() { ev "__read(); 1" > /dev/null; sleep 0.3; ev "__clip"; }
away; ev "__set('before'); 1" > /dev/null; sleep 0.7   # the welcome goes first

alert 'Messages · POCO X8 Pro' 'TOKO' 'Kode OTP Anda adalah 482-913. Jangan berikan kode ini kepada siapa pun, termasuk pihak toko.' "['a', 'Mark as read', 'b', 'Copy \"482-913\"']"; shot code-alert
check "the alert's buttons, the phone's own copy replaced" "$(ev "__buttons($V)")" '"Mark as read|Copy 482913"'
check "whole, inside the alert" "$(ev "__cut($V) + ' ' + __out($V, $C._island)")" '"0 0"'
check "nothing is copied by itself" "$(clip)" '"before"'
ev "__kept.length = 0; __press($V, 'Copy 482913'); 1" > /dev/null; until_ "$C._alert?.key === 'code-copied'"
check "a press says it is copied, without the code" "$(ev "$C._alert?.title + ' ' + __says($V, '482')")" '"Code copied 0"'; sleep 0.5; shot code-copied
check "copied as it is typed" "$(clip)" '"482913"'
until_ "!$C._alert"; sleep 0.5
check "the alert does not come back" "$(ev "String($C._alert?.title)")" '"undefined"'
check "the AI reads it without the code" "$(ev "globalThis.__told = null; import(Main.extensionManager.lookup('island@niro.local').dir.get_child('src').get_child('voice.js').get_uri()).then(m => { $C._settings.set_boolean('voice-read-notifications', true); return m.voiceContext($C._settings, $C._notifications); }).then(t => (globalThis.__told = JSON.parse(t).notifications[0].body), e => (globalThis.__told = String(e))); 1" > /dev/null; until_ __told; ev "__told.slice(0, 27)")" '"Kode OTP Anda adalah ••••. "'
ev "__set('482913'); 1" > /dev/null; sleep 0.7
check "the history was told nothing, nor when a program puts it back" "$(ev "__kept.join()")" '""'
ev "__set('the next copy'); 1" > /dev/null; sleep 0.7
check "the next copy is kept as ever" "$(ev "__kept.join()")" '"AddText the next copy"'

alert 'WhatsApp · POCO X8 Pro' 'Google' 'G-736251 is your Google verification code.' '[]'; shot code-alert-one
check "a code alone: one button beside it" "$(ev "__buttons($V)")" '"Copy 736251"'
ev "__press($V, 'Copy 736251'); 1" > /dev/null; until_ "$C._alert?.key === 'code-copied'"; check "copied too" "$(clip)" '"736251"'; until_ "!$C._alert"; sleep 0.5
check "nor does this one come back" "$(ev "String($C._alert?.title)")" '"undefined"'
alert 'Messages' 'TOKO' 'Kode OTP Anda adalah 482913.' '[]'
check "another program's notification has no button" "$(ev "__buttons($V)")" '""'; away
alert 'Messages · POCO X8 Pro' 'BANK' 'Transfer Rp 482.913 ke rekening 48291377 berhasil.' '[]'
check "nor an amount" "$(ev "__buttons($V)")" '""'; away

ev "$C._notifications.dnd = true; 1" > /dev/null
note 'Messages · POCO X8 Pro' 'TOKO' 'Your login code is 5HK2P. It expires in 10 minutes.' "['a', 'Mark as read', 'b', 'Archive', 'c', 'Delete']"; sleep 1.5
check "Do Not Disturb: no alert" "$(ev "String($C._alert?.title)")" '"undefined"'
ev "$C._notifications.dnd = false; $C.expand('notifications'); 1" > /dev/null; until_ "$N.mapped && $N._list.get_first_child()?.mapped"; sleep 1.5; shot code-page
check "on the page, newest first" "$(ev "__buttons($N._list.get_first_child())")" '"Mark as read|Archive|Copy 5HK2P"'
check "only for the phone's codes" "$(ev "$N._list.get_children().map(row => __buttons(row).includes('Copy ') ? 1 : 0).join('')")" '"10011"'
check "whole, inside the page" "$(ev "__cut($N) + ' ' + __out($N, $N)")" '"0 0"'
ev "__kept.length = 0; __press($N, 'Copy 5HK2P'); 1" > /dev/null; until_ "$C._presentation === 'peek' && $C._alert?.key === 'code-copied'"; shot code-page-copied
check "the page copies it, and closes to paste" "$(clip | tr -d '"') $(ev "$C._presentation + ' ' + $C._alert?.title + __kept.join()" | tr -d '"')" '5HK2P peek Code copied'
until_ "!$C._alert"
ev "Object.defineProperty($C._privacy, 'screenShare', {configurable: true, get: () => true}); $C._syncSharing(); $C.expand('notifications'); 1" > /dev/null; sleep 1.5; shot code-shared
check "while the screen is shared: no code, no button" "$(ev "__says($N, '5HK2P') + __says($N, '482913') + __says($N, '736251') + __says($N, 'Copy')")" 0
ev "$C.collapse(); 1" > /dev/null; sleep 1
alert 'Messages · POCO X8 Pro' 'TOKO' 'Kode OTP Anda adalah 482913.' '[]'; shot code-alert-shared
check "nor in the alert" "$(ev "__buttons($V) + __says($V, '482913')")" '"0"'
sleep 1
check "the codes are in no file and no log of this session" "$(grep -rlE --exclude-dir=extensions '482-?913|736251|5HK2P' "$WORK"/{config,cache,home,data,state} "$OUT/shell.log" 2>/dev/null | sed "s|$WORK/||" | tr '\n' ' ')" ""
check "the history holds the ordinary copies alone" "$(ev "($C._daemon.state.clipboard ?? []).map(i => i.preview ?? i.text).join()")" '"the next copy,before"'
