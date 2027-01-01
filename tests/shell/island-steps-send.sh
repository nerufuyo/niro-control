# Right click on a file in the Shelf: a button for each thing that can be made of it and for each of your phones that is here, in place of the
# tabs and the hint, all of it in view; what it says with none; what is sent where; and how far a file is. Against phones made up here, no daemon needed.
#   MONITOR=1366x768 tests/shell/island-session.sh tests/shell/island-steps-send.sh <outdir>   (pictures send-hint, send-two, send-long-file, send-long, send-progress, send-alert, make-*)
source "$HERE/island-steps-lib.sh"
isl_set string auto-hide "'off'"
ev "(function(){ const d = $C._daemon, page = globalThis.__page = $C._shelf; globalThis.__sent = []; globalThis.__no = null;
  d.attempt = (_service, ...args) => { __sent.push(args.join(' ')); return Promise.resolve({result: __no ? null : ['baru.pdf'], error: __no}); };
  globalThis.__offers = []; d.attemptQuietly = () => Promise.resolve({result: [JSON.stringify(__offers)]});
  globalThis.__tell = (key, value) => { d.state[key] = value; d.emit('changed', key); };
  globalThis.__phone = more => ({id: 'p1', name: 'POCO X8 Pro', owner: true, connected: true, files: true, sending: null, status: {battery: 80}, ...more});
  globalThis.__tell2 = (...phones) => __tell('phones', {phones, pairing: false, servers: []});
  __tell('shelf', ['Liburan Bali 2026-12-28 matahari terbenam.jpg', 'Laporan.pdf'].map((name, i) => ({uri: 'file:///nowhere/' + i, name, added_at_ms: i})));
  globalThis.__all = (a, test) => [...(test(a) ? [a] : []), ...a.get_children().flatMap(c => __all(c, test))];
  globalThis.__right = i => { const tile = [...__page._files._tileFor.values()][i]; tile.emit('popup-menu'); };
  globalThis.__bar = () => __page._askBar.visible ? __page._askBar.get_children().map(a => a.label ?? a.text ?? 'x').join('|') : 'none';
  globalThis.__out = () => { const [x] = __page.get_transformed_position(); return __all(__page._askBar.get_parent(), a => { if (!a.mapped) return false; const [ax] = a.get_transformed_position(); return ax < x - 1 || ax + a.width > x + __page.width + 1; }).length; };
  __tell2(__phone({}), __phone({id: 'p2', name: 'Redmi 12'})); return 1; })()" > /dev/null
check() { [ "$2" = "$3" ] && echo "ok   $1" || echo "FAIL $1: $2, not $3"; }
ev "$C.expand('shelf'); __page.showTab('files'); 1" > /dev/null; sleep 1.5; shot send-hint
height=$(ev "__page._askBar.get_parent().height")
check "the hint tells of it" "$(ev "__page._filesHint.text")" '"2 of 6 · click to copy, right-click for more"'
ev "__right(1); 1" > /dev/null; sleep 0.3; shot send-two
check "each phone has its button" "$(ev "__bar()")" '"Laporan.pdf|Send to|POCO X8 Pro|Redmi 12|x"'
check "in place of the hint" "$(ev "__page._filesHint.visible || __page._phoneStart.visible")" false
check "the bar keeps its height" "$(ev "__page._askBar.get_parent().height")" "$height"
ev "__all(__page._askBar, a => a.label === 'Redmi 12')[0].emit('clicked', 1); 1" > /dev/null; sleep 0.2
check "it goes to the phone pressed" "$(ev "__sent.pop() + ' ' + __bar()")" '"SendFile p2 file:///nowhere/1 none"'
ev "__right(0); globalThis.__whole = () => __page._askBar.get_children().filter(b => b.label).every(b => !b.get_child().get_layout().is_ellipsized()); 1" > /dev/null; sleep 0.3; shot send-long-file
check "a long file name leaves the phones' names whole" "$(ev "__whole()")" true
ev "__tell2(__phone({}), __phone({id: 'p2', status: {battery: 41}}), __phone({id: 'p3', name: 'Samsung Galaxy Tab S10 Ultra 5G punya kantor'}), __phone({id: 'g', name: 'Guest', owner: false})); __right(0); 1" > /dev/null; sleep 0.3; shot send-long
check "two named alike are told apart, guests are left out" "$(ev "__bar().split('|').slice(2, -1).join()")" '"POCO X8 Pro · 80%,POCO X8 Pro · 41%,Samsung Galaxy Tab S10 Ultra 5G punya kantor"'
check "long names stay inside the page" "$(ev "__out()")" 0
ev "__tell2(__phone({id: 'p3'})); 1" > /dev/null; sleep 0.2
check "a phone that left loses its button" "$(ev "__bar()")" '"Liburan Bali 2026-12-28 matahari terbenam.jpg|Send to|POCO X8 Pro|x"'
ev "globalThis.__was = __page._askBar.get_children()[2]; __tell2(__phone({id: 'p3', status: {battery: 12}})); 1" > /dev/null
check "a phone that says something leaves the buttons" "$(ev "__page._askBar.get_children()[2] === __was")" true
ev "__page._askBar.get_last_child().emit('clicked', 1); 1" > /dev/null
check "× puts the buttons away" "$(ev "__bar() + __page._filesHint.visible")" '"nonetrue"'
say() { ev "__tell2($1); __right(1); 1" > /dev/null; sleep 0.1; ev "__bar() + ': ' + __page._filesHint.text"; }
check "no phone of yours" "$(say "__phone({owner: false})")" '"none: Add your phone on the Niro Devices page to send it files"'
check "yours is away" "$(say "__phone({connected: false})")" '"none: POCO X8 Pro isn’t connected"'
check "an older phone app" "$(say "__phone({files: false})")" '"none: Update Niro Control on POCO X8 Pro to send it files"'
ev "__no = 'Files over 4 GB can’t be sent'; __tell2(__phone({})); __right(1); 1" > /dev/null; sleep 0.1; ev "__all(__page._askBar, a => a.label === 'POCO X8 Pro')[0].emit('clicked', 1); 1" > /dev/null; sleep 0.2
check "why it can’t be sent" "$(ev "__page._filesHint.text")" '"Files over 4 GB can’t be sent"'
sleep 5.2
ev "__tell2(__phone({sending: {name: 'Laporan.pdf', percent: 45}})); 1" > /dev/null; sleep 0.2; shot send-progress
check "how far it is" "$(ev "__page._filesHint.text")" '"Sending Laporan.pdf to POCO X8 Pro · 45%"'
# What can be made of it, as island-daemon offers it.
ev "__no = null; __offers = ['pdf', 'jpg', '500000', '1000000', '2000000']; __tell2(__phone({}), __phone({id: 'p2', name: 'Redmi 12'})); __right(1); 1" > /dev/null; sleep 0.3; shot make-full
check "what can be made, then the phones" "$(ev "__bar()")" '"Laporan.pdf|To PDF|To JPG|Smaller|Send to|POCO X8 Pro|Redmi 12|x"'
check "all of it whole, in the page" "$(ev "__whole() + ' ' + __out()")" '"true 0"'
check "the bar keeps its height" "$(ev "__page._askBar.get_parent().height")" "$height"
ev "__all(__page._askBar, a => a.label === 'Smaller')[0].emit('clicked', 1); 1" > /dev/null; sleep 0.2; shot make-sizes
check "how small" "$(ev "__bar()")" '"Laporan.pdf under|500 KB|1 MB|2 MB|x"'
ev "__tell2(__phone({status: {battery: 79}}), __phone({id: 'p2', name: 'Redmi 12'})); 1" > /dev/null
check "a phone that says something leaves the sizes" "$(ev "__bar()")" '"Laporan.pdf under|500 KB|1 MB|2 MB|x"'
ev "globalThis.__attempt = $C._daemon.attempt; $C._daemon.attempt = (...a) => { __sent.push(a.slice(1).join(' ')); return new Promise(done => (globalThis.__done = done)); }; __all(__page._askBar, a => a.label === '1 MB')[0].emit('clicked', 1); 1" > /dev/null; sleep 0.2; shot make-making
check "it is made" "$(ev "__sent.pop() + ' ' + __bar()")" '"Make file:///nowhere/1 1000000 none"'
check "and says so meanwhile" "$(ev "__page._filesHint.text + __page._tabs.visible")" '"Making Laporan.pdf smaller…true"'
ev "__done({result: ['Laporan under 1 MB.pdf']}); 1" > /dev/null; sleep 0.2; shot make-made
check "then where it is" "$(ev "__page._filesHint.text")" '"Laporan under 1 MB.pdf is on the Shelf"'
ev "$C._daemon.attempt = __attempt; __no = 'It can’t be made that small'; __tell2(); __right(1); 1" > /dev/null; sleep 0.2
check "without a phone, what can be made" "$(ev "__bar()")" '"Laporan.pdf|To PDF|To JPG|Smaller|x"'
ev "__all(__page._askBar, a => a.label === 'To PDF')[0].emit('clicked', 1); 1" > /dev/null; sleep 0.2
check "why it couldn’t be made" "$(ev "__page._filesHint.text")" '"It can’t be made that small"'
ev "__no = null; __right(0); 1" > /dev/null; sleep 0.1; ev "__page.showTab('clipboard'); 1" > /dev/null
check "another tab puts the buttons away" "$(ev "__bar()")" '"none"'
ev "__tell2(__phone({})); $C.collapse(); 1" > /dev/null; sleep 1
ev "$C._daemon.emit('phone-sent', 'POCO X8 Pro', 'Laporan.pdf', ''); 1" > /dev/null; sleep 1; shot send-alert
ev "$C._daemon.emit('phone-sent', 'POCO X8 Pro', 'Laporan.pdf', 'The phone went out of reach'); 1" > /dev/null; sleep 1; shot send-alert-failed
