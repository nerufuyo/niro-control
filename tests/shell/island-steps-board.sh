# A Niro board's settings on the Niro Devices page: each slider sends what it is let go at (the screen never under 5%) and keeps the
# rest, goes back when turned down, and stays the same one under the finger while the board tells its temperature; each tile sends its own.
#   MONITOR=1366x768 tests/shell/island-session.sh tests/shell/island-steps-board.sh <outdir>   (pictures board-list, board-screen, board-sound)
# A report line must not hold "fuse", as in "refused": island-session.sh leaves such lines out.
source "$HERE/island-steps-lib.sh"
isl_set string auto-hide "'off'"
ev "(function(){ const d = $C._daemon, page = globalThis.__page = $C._expanded.pageNamed('niro'); page.hidden = false; globalThis.__sent = []; globalThis.__no = false;
  d.attempt = (_service, ...args) => { __sent.push(args.join(' ')); return Promise.resolve({result: null, error: __no ? 'no' : null}); };
  globalThis.__board = more => { d.state.niroDevices = [{device_id: 'b1', name: 'Niro Device 9D34', online: true, volume: 70, brightness: 80, language: 'id', muted: ['battery'], wake: false, screen: {turn: 3, dim_after_s: 120, dim_to: 40, page_s: 30}, ...more}]; d.emit('changed', 'niroDevices'); };
  globalThis.__let = (part, value) => { const {slider} = __page._settings.levels[part]; slider._value = value; slider.emit('value-changed', value); slider.emit('released', value); return __sent.pop(); };
  globalThis.__press = i => { __page._settings.tiles[i].button.emit('clicked', 1); return __sent.pop(); };
  globalThis.__all = (a, test) => [...(test(a) ? [a] : []), ...a.get_children().flatMap(c => __all(c, test))];
  globalThis.__cut = () => __all(__page, a => a.mapped && a.clutter_text?.get_layout?.().is_ellipsized()).map(a => a.text).join();
  globalThis.__out = () => { const [x, y] = __page.get_transformed_position(); return __all(__page._settings.view, a => { if (!a.mapped) return false; const [ax, ay] = a.get_transformed_position(); return ax < x - 1 || ay < y - 1 || ax + a.width > x + __page.width + 1 || ay + a.height > y + __page.height + 1; }).length; };
  __board({}); return 1; })()" > /dev/null
check() { [ "$2" = "$3" ] && echo "ok   $1" || echo "FAIL $1: $2, not $3"; }
whole() { check "$1: no text cut, nothing outside" "$(ev "__cut() + __out()")" '"0"'; }
ev "$C.expand('niro'); 1" > /dev/null; sleep 1.2; shot board-list
ev "__all(__page, a => a.label === 'Settings')[0].emit('clicked', 1); 1" > /dev/null; sleep 0.4; shot board-screen; whole Screen
check "shows what is set" "$(ev "[...Object.values(__page._settings.levels).map(l => l.percent.text), ...__page._settings.tiles.map(t => t.detail.text)].join()")" \
    '"80%,40%,70%,270°,2 minutes,30 seconds,Shown,Shown,Shown,Off,Off,Indonesian"'
check "brightness, the rest kept" "$(ev "__let('brightness', 0.3)")" '"SetConfig b1 70 30 id"'
check "never dark" "$(ev "__let('brightness', 0)")" '"SetConfig b1 70 5 id"'
check "how far it dims" "$(ev "__let('dimTo', 0.2)")" '"SetScreen b1 3 120 20 30"'
check "a quarter on, back to the start" "$(ev "__press(0)")" '"SetScreen b1 0 120 40 30"'
check "dims later" "$(ev "__press(1)")" '"SetScreen b1 3 300 40 30"'
check "pages stay longer" "$(ev "__press(2)")" '"SetScreen b1 3 120 40 60"'
ev "__board({screen: {turn: 1, dim_after_s: 600, dim_to: 100, page_s: 300}}); 1" > /dev/null; sleep 0.3; whole "longest words"
ev "__board({online: false}); __page._settings.showView('Sound and alerts'); 1" > /dev/null; sleep 0.4; shot board-sound; whole "Sound and alerts, offline"
check "volume down to nothing" "$(ev "__let('volume', 0) + ' ' + __page._settings.levels.volume.percent.text")" '"SetConfig b1 0 80 id Muted"'
check "a kind shown is turned off" "$(ev "__press(3)")" '"SetKind b1 agent false"'
check "a kind off is turned on" "$(ev "__press(6)")" '"SetKind b1 battery true"'
check "Momo Niro" "$(ev "__press(7)")" '"SetWake b1 true"'
check "the next language" "$(ev "__press(8)")" '"SetConfig b1 70 80 en"'
check "after the last, the first" "$(ev "__board({language: 'id,en'}); __press(8)")" '"SetConfig b1 70 80 "'
ev "__no = true; __let('brightness', 0.5); 1" > /dev/null; sleep 0.2
check "turned down, it goes back" "$(ev "__page._settings.levels.brightness.percent.text")" '"80%"'
check "a drag outlives news from the board" "$(ev "(function(){ const {slider, percent} = __page._settings.levels.brightness; slider._grab = {dismiss() {}}; slider._value = 0.6; slider.emit('value-changed', 0.6); __board({status: {temp_c: 50}}); const same = __page._settings.levels.brightness.slider === slider && slider.value === 0.6 && percent.text === '60%'; slider._grab = null; return same; })()")" true
check "an older island-daemon: only what it knows" "$(ev "__board({screen: undefined}); __page._settings.tiles.filter(t => t.visible).length + ' ' + __page._settings.levels.dimTo.card.visible")" '"6 false"'
check "Done goes back to the list" "$(ev "__all(__page, a => a.label === 'Done')[0].emit('clicked', 1); __page._row.visible && !__page._settings")" true
check "forgotten meanwhile, its settings close" "$(ev "__page._openSettings('b1'); $C._daemon.state.niroDevices = []; $C._daemon.emit('changed', 'niroDevices'); __page._row.visible && !__page._settings && !__all(__page, a => a.label === 'Settings').length")" true
