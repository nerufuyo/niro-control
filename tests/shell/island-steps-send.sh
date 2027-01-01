# Right click on a file in the Shelf: a button for each of your phones that is here, in place of the hint, all of it in view; what it says with
# none; what is sent where; and how far a file is. Against phones made up here, no daemon needed.
#   MONITOR=1366x768 tests/shell/island-session.sh tests/shell/island-steps-send.sh <outdir>   (pictures send-hint, send-two, send-long-file, send-long, send-progress, send-alert)
source "$HERE/island-steps-lib.sh"
isl_set string auto-hide "'off'"
ev "(function(){ const d = $C._daemon, page = globalThis.__page = $C._shelf; globalThis.__sent = []; globalThis.__no = null;
  d.attempt = (_service, ...args) => { __sent.push(args.join(' ')); return Promise.resolve({result: __no ? null : [], error: __no}); };
  globalThis.__tell = (key, value) => { d.state[key] = value; d.emit('changed', key); };
  globalThis.__phone = more => ({id: 'p1', name: 'POCO X8 Pro', owner: true, connected: true, files: true, sending: null, status: {battery: 80}, ...more});
  globalThis.__tell2 = (...phones) => __tell('phones', {phones, pairing: false, servers: []});
  __tell('shelf', ['Liburan Bali 2026-12-28 matahari terbenam.jpg', 'Laporan.pdf'].map((name, i) => ({uri: 'file:///nowhere/' + i, name, added_at_ms: i})));
  globalThis.__all = (a, test) => [...(test(a) ? [a] : []), ...a.get_children().flatMap(c => __all(c, test))];
  globalThis.__right = i => { const tile = [...__page._files._tileFor.values()][i]; tile.emit('popup-menu'); };
  globalThis.__bar = () => __page._sendBar.visible ? __page._sendBar.get_children().map(a => a.label ?? a.text ?? 'x').join('|') : 'none';
  globalThis.__out = () => { const [x] = __page.get_transformed_position(); return __all(__page._sendBar.get_parent(), a => { if (!a.mapped) return false; const [ax] = a.get_transformed_position(); return ax < x - 1 || ax + a.width > x + __page.width + 1; }).length; };
  __tell2(__phone({}), __phone({id: 'p2', name: 'Redmi 12'})); return 1; })()" > /dev/null
check() { [ "$2" = "$3" ] && echo "ok   $1" || echo "FAIL $1: $2, not $3"; }
ev "$C.expand('shelf'); __page.showTab('files'); 1" > /dev/null; sleep 1.5; shot send-hint
height=$(ev "__page._sendBar.get_parent().height")
check "the hint tells of it" "$(ev "__page._filesHint.text")" '"2 of 6 · click to copy, right-click to send to your phone"'
ev "__right(1); 1" > /dev/null; sleep 0.3; shot send-two
check "each phone has its button" "$(ev "__bar()")" '"Send Laporan.pdf to|POCO X8 Pro|Redmi 12|x"'
check "in place of the hint" "$(ev "__page._filesHint.visible || __page._phoneStart.visible")" false
check "the bar keeps its height" "$(ev "__page._sendBar.get_parent().height")" "$height"
ev "__page._sendBar.get_children()[2].emit('clicked', 1); 1" > /dev/null; sleep 0.2
check "it goes to the phone pressed" "$(ev "__sent.pop() + ' ' + __bar()")" '"SendFile p2 file:///nowhere/1 none"'
ev "__right(0); globalThis.__whole = () => __page._sendBar.get_children().slice(1, -1).every(b => !b.get_child().get_layout().is_ellipsized()); 1" > /dev/null; sleep 0.3; shot send-long-file
check "a long file name leaves the phones' names whole" "$(ev "__whole()")" true
ev "__tell2(__phone({}), __phone({id: 'p2', status: {battery: 41}}), __phone({id: 'p3', name: 'Samsung Galaxy Tab S10 Ultra 5G punya kantor'}), __phone({id: 'g', name: 'Guest', owner: false})); __right(0); 1" > /dev/null; sleep 0.3; shot send-long
check "two named alike are told apart, guests are left out" "$(ev "__bar().split('|').slice(1, -1).join()")" '"POCO X8 Pro · 80%,POCO X8 Pro · 41%,Samsung Galaxy Tab S10 Ultra 5G punya kantor"'
check "long names stay inside the page" "$(ev "__out()")" 0
ev "__tell2(__phone({id: 'p3'})); 1" > /dev/null; sleep 0.2
check "a phone that left loses its button" "$(ev "__page._sendBar.get_children()[1].label + __page._sendBar.get_n_children()")" '"POCO X8 Pro3"'
ev "globalThis.__was = __page._sendBar.get_children()[1]; __tell2(__phone({id: 'p3', status: {battery: 12}})); 1" > /dev/null
check "a phone that says something leaves the buttons" "$(ev "__page._sendBar.get_children()[1] === __was")" true
ev "__page._sendBar.get_last_child().emit('clicked', 1); 1" > /dev/null
check "× puts the buttons away" "$(ev "__bar() + __page._filesHint.visible")" '"nonetrue"'
say() { ev "__tell2($1); __right(1); 1" > /dev/null; sleep 0.1; ev "__bar() + ': ' + __page._filesHint.text"; }
check "no phone of yours" "$(say "__phone({owner: false})")" '"none: Add your phone on the Niro Devices page to send it files"'
check "yours is away" "$(say "__phone({connected: false})")" '"none: POCO X8 Pro isn’t connected"'
check "an older phone app" "$(say "__phone({files: false})")" '"none: Update Niro Control on POCO X8 Pro to send it files"'
ev "__no = 'Files over 4 GB can’t be sent'; __tell2(__phone({})); __right(1); __page._sendBar.get_children()[1].emit('clicked', 1); 1" > /dev/null; sleep 0.2
check "why it can’t be sent" "$(ev "__page._filesHint.text")" '"Files over 4 GB can’t be sent"'
sleep 5.2
ev "__tell2(__phone({sending: {name: 'Laporan.pdf', percent: 45}})); 1" > /dev/null; sleep 0.2; shot send-progress
check "how far it is" "$(ev "__page._filesHint.text")" '"Sending Laporan.pdf to POCO X8 Pro · 45%"'
ev "__right(0); __page.showTab('clipboard'); 1" > /dev/null
check "another tab puts the buttons away" "$(ev "__bar()")" '"none"'
ev "__tell2(__phone({})); $C.collapse(); 1" > /dev/null; sleep 1
ev "$C._daemon.emit('phone-sent', 'POCO X8 Pro', 'Laporan.pdf', ''); 1" > /dev/null; sleep 1; shot send-alert
ev "$C._daemon.emit('phone-sent', 'POCO X8 Pro', 'Laporan.pdf', 'The phone went out of reach'); 1" > /dev/null; sleep 1; shot send-alert-failed
