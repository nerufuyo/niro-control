// What Search's rows change, ask and open, evaluated inside a live (headless) GNOME Shell by `tests/shell/search-motion.sh search-rows`.
// Real keys and a real pointer. No backslashes in this file: gdbus parses the Eval argument as GVariant text. The result is JSON: [{name, ok, detail}].
(function () {
const GLib = imports.gi.GLib, C = imports.gi.Clutter, Gio = imports.gi.Gio, St = imports.gi.St, EM = Main.extensionManager;
const sleep = ms => new Promise(r => GLib.timeout_add(GLib.PRIORITY_DEFAULT, ms, () => { r(); return GLib.SOURCE_REMOVE; }));
const out = [];
const check = (name, ok, detail) => out.push({name, ok: Boolean(ok), detail: String(detail ?? '')});
global.__searchMotion = 'running';
const ext = n => EM.lookup(n + '@niro.local')?.stateObj;
const seat = (C.get_default_backend ? C.get_default_backend() : global.stage.context.get_backend()).get_default_seat();
const kbd = seat.create_virtual_device(C.InputDeviceType.KEYBOARD_DEVICE), ptr = seat.create_virtual_device(C.InputDeviceType.POINTER_DEVICE);
const key = async (k, ctrl = false) => {
    if (ctrl) kbd.notify_keyval(GLib.get_monotonic_time(), 0xffe3, C.KeyState.PRESSED);
    for (const st of [C.KeyState.PRESSED, C.KeyState.RELEASED]) { kbd.notify_keyval(GLib.get_monotonic_time(), k, st); await sleep(20); }
    if (ctrl) kbd.notify_keyval(GLib.get_monotonic_time(), 0xffe3, C.KeyState.RELEASED);
    await sleep(150);
};
const click = async a => {
    const e = a.get_transformed_extents();
    ptr.notify_absolute_motion(GLib.get_monotonic_time(), e.get_x() + e.get_width() / 2, e.get_y() + e.get_height() / 2); await sleep(60);
    for (const st of [C.ButtonState.PRESSED, C.ButtonState.RELEASED]) { ptr.notify_button(GLib.get_monotonic_time(), C.BUTTON_PRIMARY, st); await sleep(40); }
    await sleep(200);
};
const all = (a, cls, found = []) => { if (a.style_class?.split(' ').includes(cls)) found.push(a); for (const k of a.get_children()) all(k, cls, found); return found; };
const LEFT = 0xff51, UP = 0xff52, RIGHT = 0xff53, DOWN = 0xff54, ESC = 0xff1b, Z = 0x7a;

(async () => {
    for (const e of ['island', 'dock', 'emoji']) EM.enableExtension(e + '@niro.local');
    await sleep(6000);
    for (const x of [500, 520]) { ptr.notify_absolute_motion(GLib.get_monotonic_time(), x, 600); await sleep(80); }   // (a new virtual pointer drops its first motion)
    Main.overview.hide(); await sleep(800);
    const s = ext('search');
    const enter = async () => { s._onKey({get_key_symbol: () => 0xff0d, get_state: () => 0}); await sleep(250); };   // (a headless session's input method swallows the virtual Return)
    const type = async (q, ms = 900) => { if (!s._live()) { s._open(); await sleep(400); } s._entry.set_text(q); await sleep(ms); };
    const shut = async () => { s._close(); await sleep(700); };
    const at = title => s._results.findIndex(r => r.title === title);

    // ---- a setting changed in its row
    const dock = ext('dock').getSettings('org.gnome.shell.extensions.dock');
    await type('dock padding');
    let i = s._results.findIndex(r => r.setting?.source === 'dock' && r.setting.max !== undefined);
    const item = s._results[i]?.setting, read = () => dock.get_value(item.key).deepUnpack(), first = read();
    const steps = all(s._rows[i], 'niro-search-step');
    await click(steps[1]);
    const more = read();
    check('a press on + moves the setting one step, and the palette stays open', more > first && s._live(), first + ' to ' + more);
    await click(all(s._rows[i], 'niro-search-step')[1]); await click(all(s._rows[i], 'niro-search-step')[1]);
    check('quick presses all count', read() === more + 2 * (more - first), read());
    await key(Z, true); await key(Z, true);
    await key(Z, true);
    check('Ctrl+Z takes it back', read() === first, read());
    const row = all(s._list, 'niro-search-row')[0], width = row.width;
    await type('dock padding'); await key(LEFT);
    check('Left is for the text while the arrows have not entered the list', read() === first, read());
    await type(''); await type('dock padding'); s._select(i); await key(RIGHT); await key(RIGHT); await key(LEFT);
    check('Right and Left change the chosen setting', read() === more, read());
    dock.set_value(item.key, new GLib.Variant('i', item.max)); s._refresh(); await key(RIGHT);
    check('a setting never leaves its range', read() === item.max, read());
    dock.reset(item.key);
    check('the row keeps its width', all(s._list, 'niro-search-row')[0].width === width, all(s._list, 'niro-search-row')[0].width + ' of ' + width);
    await type('dock position');
    i = s._results.findIndex(r => r.setting?.options);
    const place = s._results[i].setting, parts = all(s._rows[i], 'niro-search-segment'), was = dock.get_value(place.key).deepUnpack(), other = place.options.findIndex(o => o.value !== was);
    if (parts.length) await click(parts[other]);
    check('a press on a choice picks it', parts.length === place.options.length && dock.get_value(place.key).deepUnpack() === place.options[other].value && all(s._rows[i], 'niro-search-segment')[other].checked, parts.length + ' choices');
    await key(Z, true);
    check('Ctrl+Z puts the choice back', dock.get_value(place.key).deepUnpack() === was);

    // ---- what waits for a switch that is off: Enter turns it on in place, and what waited stands there
    const niro = new Gio.Settings({schema_id: 'org.niro.control'}), magnify = 'magnification-enabled';
    dock.set_boolean(magnify, false);
    await type('magnification');
    i = s._results.findIndex(r => r.setting?.depends?.id === 'dock.' + magnify);
    const waits = s._results[i]?.setting.title;
    check('and the row says so', all(s._rows[i], 'niro-search-description')[0]?.text.endsWith('Enter turns it on'), all(s._rows[i], 'niro-search-description')[0]?.text);
    s._select(i); await enter(); await sleep(400);
    check('Enter turns on what a setting needs, and the palette stays open', i >= 0 && dock.get_boolean(magnify) && s._live() && s._rows[at(waits)]._step, waits);
    await key(Z, true);
    check('and Ctrl+Z turns it off again', !dock.get_boolean(magnify));
    dock.reset(magnify);
    const isl = ext('island').getSettings('org.gnome.shell.extensions.island');
    isl.set_boolean('hide-top-bar', true);
    await type('top bar');
    i = s._results.findIndex(r => r.setting?.depends?.id === 'island.hide-top-bar' && r.setting.depends.op === 'off' && !r.setting.depends.unverified);
    if (i >= 0) { s._select(i); await enter(); }
    check('and off what has to be off', i >= 0 && !isl.get_boolean('hide-top-bar'), s._results.map(r => r.title).join(', '));
    isl.reset('hide-top-bar');
    niro.set_boolean('smart-clipboard', false);
    const off = s._registry.list().find(a => /Keep secrets/.test(a.available?.({}) ?? '') && !(a.params ?? []).some(p => p.required));
    await type(off.title);
    i = at(off.title); s._select(i); await enter(); await sleep(400);
    check('Enter turns on what an action needs, and the action is there to run', niro.get_boolean('smart-clipboard') && s._live() && s._results[at(off.title)]?.action === off.id, off.title + ': ' + s._results[at(off.title)]?.subtitle);
    niro.reset('smart-clipboard');

    // ---- the same room on both sides: 6 px at the panel's four edges and between its parts, 8 px at both ends of a row and of the field
    const edges = a => { const e = a.get_transformed_extents(); return [e.get_x(), e.get_y(), e.get_x() + e.get_width(), e.get_y() + e.get_height()]; };
    const room = (outer, first, last) => { const o = edges(outer), f = edges(first), l = edges(last); return [f[0] - o[0], f[1] - o[1], o[2] - l[2], o[3] - l[3]].map(Math.round); };
    const parts6 = s._box.get_children().filter(a => a.visible), field = parts6[0], line = all(s._list, 'niro-search-line')[0];
    const around = room(s._box, field, parts6.at(-1)), between = parts6.slice(1).map((a, n) => Math.round(edges(a)[1] - edges(parts6[n])[3]));
    check('6 px at the four edges and between the parts', around.every(v => v === 6) && between.every(v => v === 6), around + ' ; ' + between);
    const ends = [room(field, field.get_first_child(), field.get_last_child()), room(s._rows[0], line.get_first_child(), line.get_last_child())].map(r => [r[0], r[2]]);
    check('8 px at both ends of the field and of a row', ends.flat().every(v => v === 8), JSON.stringify(ends));

    // ---- a system switch
    const banners = new Gio.Settings({schema_id: 'org.gnome.desktop.notifications'}), shown = banners.get_boolean('show-banners');
    await type('do not disturb');
    i = at('Do Not Disturb');
    await click(all(s._rows[i], 'niro-search-switch')[0]);
    check('the switch of Do Not Disturb works in its row', banners.get_boolean('show-banners') !== shown && s._live());
    await key(Z, true); await sleep(300);
    check('and Ctrl+Z switches it back', banners.get_boolean('show-banners') === shown);

    // ---- a question in the palette
    let ran = 0;
    const act = s._registry.get('system.logout'), real = act.run;
    act.run = async () => { ran++; return 'done'; };
    await type('log out');
    s._select(s._results.findIndex(r => r.action === 'system.logout')); await enter();
    check('a protected action asks in the palette, with Cancel chosen', s._results.length === 2 && s._results[s._selected].cancel && ran === 0 && s._live(), s._results.map(r => r.title).join(', '));
    await enter();
    check('Enter twice does nothing: back to the results', ran === 0 && s._live() && !s._question && s._results.some(r => r.action === 'system.logout'));
    s._select(s._results.findIndex(r => r.action === 'system.logout')); await enter(); await key(ESC);
    check('Esc leaves the question, not the palette', ran === 0 && s._live() && !s._question);
    s._select(s._results.findIndex(r => r.action === 'system.logout')); await enter(); await key(RIGHT); await enter(); await sleep(600);
    check('a yes runs it once, with no second dialog', ran === 1 && Main.modalCount === 0, 'ran ' + ran + ', modal ' + Main.modalCount);
    const outside = s._run('system.logout', {}, 'external', 'test'); await sleep(700);
    const asked = Main.modalCount; await key(ESC); const answer = await outside;
    check('another program is still asked about in a dialog', asked === 1 && answer.code === 'declined' && ran === 1, 'modal ' + asked + ', ' + answer.code);
    act.run = real; await sleep(500);

    // ---- before anything is typed
    await type('');
    const tiles = s._results.filter(r => r.per === 6).map(r => r.title);
    check('the tiles offer only what works here', tiles.length >= 3 && tiles.includes('Quiet') && tiles.includes('Lock'), tiles.join(', '));
    check('Enter is on the first row under the tiles, or on a tile when there is none', !s._results[s._selected].per || s._results.every(r => r.per), s._selected);
    if (s._results[s._selected].per) s._select(0); else await key(UP);
    const t0 = s._selected; await key(RIGHT);
    check('the arrows walk the tiles', s._results[t0].per === 6 && s._selected === (t0 + 1) % s._results.length && s._entry.get_text() === '', t0 + ' to ' + s._selected);
    if (s._daemonHere) {
        const press = async () => { await type('', 700); s._activate(s._results[at('Timer')]); await sleep(1200); };
        await press(); await type('', 900);
        const on = s._results[at('Timer')].on; await shut(); await press(); await type('', 900);
        check('the timer starts, shows that it runs, and is paused again', on === true && s._results[at('Timer')].on === false, 'on ' + on);
    }
    await shut();

    // ---- the next meeting
    const source = Main.panel.statusArea.dateMenu._eventSource, events = source.getEvents, launch = Gio.AppInfo.launch_default_for_uri, ask = s._daemon;
    let went = '';
    source.getEvents = () => [{id: 'cal' + String.fromCharCode(10) + 'ev' + String.fromCharCode(10), date: new Date(Date.now() + 240000), end: new Date(Date.now() + 1800000), summary: 'Design review'}];
    s._daemon = (iface, method, args) => method === 'MeetingLink' ? Promise.resolve('https://meet.example/' + args.deepUnpack().join('-')) : ask.call(s, iface, method, args);
    Gio.AppInfo.launch_default_for_uri = uri => { went = uri; return true; };
    await type('', 700);
    i = at('Design review');
    const join = all(s._rows[i] ?? s._list, 'niro-search-button')[0];
    check('the next meeting is there with Join', i >= 0 && join && s._results[i].subtitle === 'Starts in 4 minutes', s._results[i]?.subtitle);
    if (join) await click(join);
    await sleep(600);
    check('Join opens its link', went === 'https://meet.example/cal-ev', went);
    source.getEvents = events; s._daemon = ask;

    // ---- a word written wrong, nothing at all, files, emoji, the island's assistant
    await type('blutut', 1200);
    check('blutut is taken for Bluetooth', s._results[0].action === 'system.bluetooth.toggle' && s._results[0].subtitle === 'Did you mean this?', s._results.map(r => r.title).join(', '));
    const bt = Main.panel.statusArea.quickSettings._bluetooth?.quickSettingsItems[0];
    if (bt) {
        const was = [bt.visible, bt.checked];
        bt.visible = bt.checked = true; await type(''); await type('blutut', 1200);
        const sw = all(s._rows[0], 'niro-search-switch').length;
        check('with an adapter it is Bluetooth with its switch, on', s._results[0].title === 'Bluetooth' && s._results[0].on === true && sw === 1, s._results[0].title + ' ' + s._results[0].on);
        [bt.visible, bt.checked] = was;
    }
    await type('qwxz', 1500);
    check('nothing found is said, and the web is offered', s._status.visible && s._results[0].section === 'Web', s._status.text);
    await enter(); await sleep(500);
    check('the web opens with the words', went.endsWith('?q=qwxz') || went.includes('q=qwxz'), went);
    Gio.AppInfo.launch_default_for_uri = launch;
    const docs = GLib.get_home_dir() + '/Documents';
    GLib.mkdir_with_parents(docs, 0o755); GLib.file_set_contents(docs + '/zebra-plan.md', 'x');
    GLib.file_set_contents(GLib.get_user_config_dir() + '/user-dirs.dirs', 'XDG_DOCUMENTS_DIR=' + JSON.stringify(docs)); GLib.reload_user_special_dirs_cache();
    await type('zebra', 1500);
    check('an ordinary query finds a file by name', s._results[0]?.title === 'zebra-plan.md' && s._results[0].subtitle === 'File in Documents', s._results.map(r => r.title).join(', '));
    await type(':smil', 700);
    const n = s._results.length, picked = s._results[1]?.emoji;
    await key(RIGHT);
    check('emoji by name, and the arrows walk them', n > 9 && s._selected === 1, n + ' found');
    await enter(); await sleep(700);
    const copied = await new Promise(r => St.Clipboard.get_default().get_text(St.ClipboardType.CLIPBOARD, (_c, t) => r(t)));
    await type(':', 500);
    check('the chosen emoji is copied and is the first of those used lately', copied === picked && s._results[0].emoji === picked && s._results[0].section === 'Used lately', copied);
    await shut();
    if (ext('island').canAsk) {
        await type('hello niro', 1200);
        i = s._results.findIndex(r => r.section === 'Niro');
        s._activate(s._results[i]); await sleep(900);
        const c = ext('island')._controller;
        check('Ask Niro opens the island with the question', !s._live() && c._voiceOpen, 'open ' + c._voiceOpen);
        c.collapse(); await sleep(600);
    }
    check('nothing is left behind', !s._live() && !s._frames && !s._undo.length, s._sm.state);
    global.__searchMotion = JSON.stringify(out);
})().catch(e => { check('script ran to the end', false, String(e) + ' ' + (e.stack ?? '')); global.__searchMotion = JSON.stringify(out); });
return 'started';
})()
