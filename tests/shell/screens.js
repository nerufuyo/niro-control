// Run in the shell by screens.sh: opens every surface, measures it against the monitor and the dock, and leaves the report in `__screens.text`.
// What only a process outside can do (open windows, start the panel, take a picture) is asked for in `want`, which screens.sh answers with 0. It sets
// `__screen` ({name, shots, and perhaps only: a RegExp of the steps to take}) first.
(function () {
    const GLib = imports.gi.GLib, NL = String.fromCharCode(10);   // (Main comes with Eval; gdbus eats backslashes, so there are none here)
    const T = globalThis.__screens = {done: false, text: '', want: null, name: '', at: 'start'};
    const m = Main.layoutManager.primaryMonitor, out = [];
    const sleep = ms => new Promise(r => GLib.timeout_add(GLib.PRIORITY_DEFAULT, ms, () => { r(); return GLib.SOURCE_REMOVE; }));
    const ask = async want => { T.want = want; for (let i = 0; i < 200 && T.want; i++) await sleep(50); };
    const ext = name => Main.extensionManager.lookup(`${name}@niro.local`).stateObj;
    const rect = a => { const e = a.get_transformed_extents(); return {x: Math.round(e.get_x()), y: Math.round(e.get_y()), w: Math.round(e.get_width()), h: Math.round(e.get_height())}; };
    const find = (a, cls) => a.has_style_class_name?.(cls) ? a : a.get_children().reduce((f, c) => f ?? find(c, cls), null);
    // (asked anew each time: an app that starts can make the icons, and so the dock, smaller)
    const dockTop = () => rect(ext('dock')._dockManager._container).y;
    const {name: NAME, shots, only} = globalThis.__screen, K = imports.gi.St.ThemeContext.get_for_stage(global.stage).scale_factor;
    const pointer = (imports.gi.Clutter.get_default_backend?.().get_default_seat() ?? global.stage.context.get_backend().get_default_seat()).create_virtual_device(imports.gi.Clutter.InputDeviceType.POINTER_DEVICE);
    const point = async (x, y) => { for (let i = 0; i < 6; i++) { pointer.notify_absolute_motion(GLib.get_monotonic_time(), x - 5 + i, y); await sleep(30); } };
    // things that stand on the screen together ({name: rect}) and may not touch: every two of them (`from`: only one of these against the rest)
    const apart = (name, things, from = Object.keys(things)) => {
        const all = Object.entries(things).filter(([, r]) => r && r.w > 0 && r.h > 0), said = [];
        all.forEach(([a, p], i) => all.slice(i + 1).forEach(([b, q]) => {
            const w = Math.min(p.x + p.w, q.x + q.w) - Math.max(p.x, q.x), h = Math.min(p.y + p.h, q.y + q.h) - Math.max(p.y, q.y);
            if (w > K && h > K && (from.includes(a) || from.includes(b))) said.push(`${a} lies over ${b} by ${w}x${h}`);
        }));
        out.push(said.length ? said.map(line => `FAIL ${NAME} ${name}: ${line}`).join(NL) : `ok   ${NAME} ${name}: ${all.length} things apart`);
    };
    // `bottom`: how far down the surface may reach. (Search opens where the pointer is and the layouts where the focus is: measured on that display)
    const check = async (name, r, bottom = Infinity) => {
        const x = r.x + r.w / 2, y = r.y + r.h / 2, m = Main.layoutManager.monitors.find(d => x >= d.x && x < d.x + d.width && y >= d.y && y < d.y + d.height) ?? Main.layoutManager.primaryMonitor;
        bottom = Math.min(m.y + m.height, m === Main.layoutManager.primaryMonitor ? bottom : Infinity);
        const over = [r.x < m.x && 'left', r.y < m.y && 'top', r.x + r.w > m.x + m.width && 'right', r.y + r.h > bottom && `bottom by ${r.y + r.h - bottom}`].filter(Boolean);
        out.push(`${over.length ? 'FAIL' : 'ok  '} ${NAME} ${name}: ${r.w}x${r.h} at ${r.x},${r.y}${over.length ? ` past the ${over.join(', ')}` : ''}`);
        T.name = name.replace(/[^a-z]/gi, '').toLowerCase(); if (shots) await ask('shot');
    };
    // the room inside every box of the surface, left against right and top against bottom, and nothing in it cut off or over something else (padding.js)
    const whole = (name, a, own) => __crowd(a, own).split(' ; ').filter(Boolean).forEach(line => out.push(`FAIL ${NAME} ${name}: ${line}`));
    const even = (name, a, own) => { __pad(a).split(' ; ').filter(Boolean).forEach(line => out.push(`FAIL ${NAME} ${name}: ${line}`)); whole(name, a, own); };
    const step = async (name, fn) => { if (only && !only.test(name)) return; T.at = name; try { await fn(); } catch (e) { out.push(`FAIL ${NAME} ${name}: ${e.message} ${String(e.stack).split(NL)[0]}`); } };
    const run = async () => {
        for (const e of ['island', 'dock', 'search', 'tile', 'emoji']) Main.extensionManager.enableExtension(`${e}@niro.local`);
        await sleep(7000); Main.welcomeDialog?.close(); Main.overview.hide(); await sleep(1500);
        const dock = ext('dock')._dockManager, island = ext('island')._controller;
        // what a session of its own has none of: music, two phones, AI plans, reminders, the weather
        const now = Date.now(), H = 3600000, put = (key, value) => { island._daemon.state[key] = value; island._daemon.emit('changed', key); };
        const give = () => {
            put('nowPlaying', {available: true, status: 'Playing', title: 'A quiet song', artist: 'Someone', identity: 'Player', can_go_previous: true, can_go_next: true, can_play_pause: true, length_us: 200e6, position_us: 30e6, sampled_at_ms: now, rate: 1});
            put('phones', {phones: [{id: 'a', name: 'Phone A', connected: true, owner: true, notifications: 3, status: {battery: 82, wifi: true}}, {id: 'b', name: 'Phone B', connected: true, status: {battery: 41, charging: true, wifi: true}}], servers: []});
            put('usage', {providers: [{id: 'claude', name: 'Claude', plan: 'Max', windows: [{label: 'Session', percent: 62, resets_at_ms: now + 1.3 * H}, {label: 'Week', percent: 31, resets_at_ms: now + 90 * H}], updated_ms: now}, {id: 'codex', name: 'ChatGPT', plan: 'Plus', windows: [{label: 'Week', percent: 88, resets_at_ms: now + 3.1 * H}], updated_ms: now}]});
            put('reminders', [{id: 1, text: 'Call the bank', due_ms: now + 2 * H}, {id: 2, text: 'Water the plants', due_ms: now + 26 * H}]);
            put('todos', [{id: 1, text: 'Send the invoice'}, {id: 2, text: 'Book the table'}]);
        };
        give(); island._desktopWidgets._get = url => Promise.resolve(url.includes('geocoding') ? {results: [{name: 'Bandung', latitude: -6.9, longitude: 107.6}]} : {current: {temperature_2m: 24.4, weather_code: 61, is_day: 1}});
        island._settings.set_string('weather-city', 'Bandung');
        const body = () => { const r = rect(island._island), {left, right} = island._island.bodyEdges; return {x: Math.round(r.x + left), y: r.y, w: Math.round(right - left), h: r.h}; };
        // what stands there all the time: the island and its circles, the corners, the bar's own things, the widgets, the dock (one that hides: where it comes back)
        const back = a => { const r = rect(a); return {...r, x: r.x - Math.round(a.translation_x), y: r.y - Math.round(a.translation_y)}; };
        const standing = () => {
            const shown = (name, a) => a?.mapped && a.get_paint_opacity() > 20 ? [[name, rect(a)]] : [];
            return Object.fromEntries([['island', body()], ...Object.values(island._circles._slots).flatMap(({name, button}) => shown(`circle ${name}`, button)),
                ...[...island._corners._items.values()].flatMap(({name, button}) => shown(`corner ${name}`, button)),
                ...(Main.layoutManager.panelBox.translation_y === 0 ? [Main.panel._leftBox, Main.panel._rightBox].flatMap((box, i) => shown(`bar ${i ? 'right' : 'left'}`, box)) : []),
                ...[...island._desktopWidgets._widgets].flatMap(([name, widget]) => shown(`widget ${name}`, widget)), ['dock', back(dock._container)]]);
        };
        // (a hiding dock has no place to measure until it has been shown once)
        dock._settings.set_boolean('auto-hide', false); dock._settings.set_boolean('hide-when-maximized', false); await sleep(2500);
        await step('at rest', async () => {
            for (const hides of [true, false]) {
                island._settings.set_boolean('hide-top-bar', hides); await sleep(900);
                apart(`at rest${hides ? '' : ' with the top bar'}`, standing());
                for (const [name, r] of Object.entries(standing())) if (name.startsWith('widget')) await check(name, r, dockTop());
            }
            island._settings.set_boolean('hide-top-bar', true); await sleep(1200);
            for (const [name, widget] of island._desktopWidgets._widgets) even(`widget ${name}`, widget);
            out.push(`${Main.layoutManager.panelBox.get_paint_opacity() ? 'FAIL' : 'ok  '} ${NAME} the bar that is away is not drawn on a display above`);
            for (const side of [island._corners._left, island._corners._right]) whole('corner', side);
            for (const hide of ['auto-hide', 'hide-when-maximized']) {   // a dock that keeps no room for itself still stands there
                dock._settings.set_boolean('auto-hide', hide === 'auto-hide'); dock._settings.set_boolean('hide-when-maximized', hide !== 'auto-hide'); await sleep(1500);
                apart(`at rest, dock with ${hide}`, standing());
            }
            dock._settings.set_boolean('auto-hide', false); dock._settings.set_boolean('hide-when-maximized', false); await sleep(1200);
        });
        await step('dock', async () => {
            dock._settings.set_boolean('auto-hide', false); dock._settings.set_boolean('hide-when-maximized', false); dock._settings.set_int('dock-style', 0);
            const apps = imports.gi.Shell.AppSystem.get_default().get_installed().map(a => a.get_id()).slice(0, 24);
            global.settings.set_strv('favorite-apps', apps); await sleep(2500);
            const r = rect(dock._container); even('dock', dock._container);
            await check(`dock with ${dock._iconManager.getIconCount()} apps`, r);
            // under the pointer the row grows: in the middle, and as much at its end
            const wide = () => dock._container.get_children().map(rect).reduce((b, k) => ({x: Math.min(b.x, k.x), y: Math.min(b.y, k.y), w: Math.max(b.x + b.w, k.x + k.w) - Math.min(b.x, k.x), h: b.h}), r);
            // (it starts at 0,0, the hot corner: its first motion opens the Overview)
            for (let i = 0; i < 2; i++) { pointer.notify_absolute_motion(GLib.get_monotonic_time(), m.x + m.width / 2 + i, m.y + m.height / 2); await sleep(400); }
            Main.overview.hide(); await sleep(1200);
            for (const [name, at] of [['middle', 0.5], ['end', 0.97]]) {
                for (let i = 0; i < 8; i++) { pointer.notify_absolute_motion(GLib.get_monotonic_time(), r.x + r.w * at - 8 + i, r.y + r.h / 2); await sleep(30); }
                await sleep(700); const grown = wide();
                if (grown.w <= r.w) out.push(`FAIL ${NAME} dock pointed at its ${name}: the pointer did not reach it`);
                await check(`dock pointed at its ${name}, icons ${dock._iconManager.iconSize}`, grown);
            }
            pointer.notify_absolute_motion(GLib.get_monotonic_time(), m.x + m.width / 2, m.y + m.height / 2); await sleep(500);
            // at a side there is room for fewer (see fittingIconSize)
            global.settings.set_strv('favorite-apps', apps.slice(0, 12)); await ask('windows');
            const icons = dock._iconManager, running = () => imports.gi.Shell.AppSystem.get_default().get_running().find(a => a.get_n_windows() > 0);
            for (let i = 0; i < 60 && !running(); i++) await sleep(250);
            await sleep(3000); const app = running();
            out.push(`${icons._getRunningApps().every(a => icons._icons.has(a.get_id())) ? 'ok  ' : 'FAIL'} ${NAME} dock, every running app has its icon`);
            for (const [at, side] of [[1, 'left'], [2, 'right'], [3, 'top'], [0, 'bottom'], [0, 'taskbar']]) {
                dock._settings.set_int('dock-style', side === 'taskbar' ? 1 : 0); dock._settings.set_int('dock-position', at); await sleep(1500);
                await check(`dock ${side} with ${icons.getIconCount()} apps, icons ${icons.iconSize}`, rect(dock._container));
                dock._settings.set_boolean('auto-hide', true); await sleep(1200); apart(`dock ${side}, hiding`, standing());
                const say = (ok, what) => out.push(`${ok ? 'ok  ' : 'FAIL'} ${NAME} dock ${side}, ${what}`);
                const under = global.stage.get_actor_at_pos(imports.gi.Clutter.PickMode.REACTIVE, m.x + m.width / 2, m.y);
                if (side === 'top') say(island._island.contains(under), `hiding: the edge over the island belongs to ${under?.name || under?.style_class}`);
                dock._settings.set_boolean('auto-hide', false); await sleep(900);
                apart(`dock ${side}`, standing());
                if (side === 'top') {   // the open island needs its place
                    island.expand(); await sleep(1500); say(!dock._container.visible, 'island open: the dock goes');
                    island.collapse(); await sleep(1500); say(dock._container.visible, 'island closed: the dock comes back');
                }
                // beside the first icon, one in the middle and the last: its name, its windows, its menu, all on the screen and clear of the dock
                const row = dock._container.get_children().filter(k => k.visible && k.reactive && k.width > 8 * K);
                for (const [where, icon] of [['first', row[0]], ['middle', row[Math.floor(row.length / 2)]], ['last', row.at(-1)]]) {
                    const what = `dock ${side}, ${where} icon`, i = rect(icon), bar = () => ({dock: rect(dock._container), icon: rect(icon)});
                    await point(i.x + i.w / 2, i.y + i.h / 2); await sleep(700);
                    const name = icons._tooltipText, menu = () => icons._contextMenu ?? icons._stackMenu;
                    // (at a side the windows of an app that runs take the place of its name)
                    if (name?.visible) { await check(`${what} name`, rect(name)); apart(`${what} name`, {name: rect(name), ...bar()}, ['name']); }
                    else if (!dock._previewPopup.isOpen()) { out.push(`FAIL ${NAME} ${what}: no name`); continue; }
                    if (where === 'middle') continue;
                    const preview = dock._previewPopup; preview._open(app, icon); await sleep(350);
                    await check(`${what} preview`, rect(preview._popup)); apart(`${what} preview`, {preview: rect(preview._popup), ...(name.visible ? {name: rect(name)} : {}), ...bar()}, ['preview']);
                    preview.dismiss(); icons._showContextMenu(icon, app); await sleep(450);
                    await check(`${what} menu`, rect(menu().box)); apart(`${what} menu`, {menu: rect(menu().box), ...(name.visible ? {name: rect(name)} : {}), dock: rect(dock._container)}, ['menu']);
                    menu().close(false); await sleep(150);
                }
                await point(m.x + m.width / 2, m.y + m.height / 2); await sleep(300);
            }
            global.settings.set_strv('favorite-apps', apps); await sleep(1500);
            await check(`taskbar with ${icons.getIconCount()} apps, icons ${icons.iconSize}`, rect(dock._container)); apart('taskbar', standing());
            dock._settings.set_int('dock-style', 0); await sleep(1200);
            await check(`dock back at the bottom, icons ${icons.iconSize}`, rect(dock._container));
            // (what follows is measured at rest: no need to wait for it to get there)
            new imports.gi.Gio.Settings({schema_id: 'org.gnome.desktop.interface'}).set_boolean('enable-animations', false);
        });
        await step('switcher', async () => {
            const s = ext('search')._switcher; s.open(); await sleep(600);
            await check(`switcher with ${s._windows.length} windows`, rect(find(s._shade, 'niro-switcher'))); even('switcher', s._shade);
            // real keys: down to the last row, which has to come into sight, and the pointer picks a card only once it moves
            const Clutter = imports.gi.Clutter, seat = Clutter.get_default_backend?.().get_default_seat() ?? global.stage.context.get_backend().get_default_seat();
            const keys = seat.create_virtual_device(Clutter.InputDeviceType.KEYBOARD_DEVICE), pointer = seat.create_virtual_device(Clutter.InputDeviceType.POINTER_DEVICE);
            for (let i = 1; i < s._rows.length; i++) {
                for (const state of [Clutter.KeyState.PRESSED, Clutter.KeyState.RELEASED]) { keys.notify_keyval(GLib.get_monotonic_time(), Clutter.KEY_Down, state); await sleep(40); }
            }
            await sleep(300); const last = s._rows.slice(0, -1).reduce((a, b) => a + b, 0);
            if (s._index < last) out.push(`FAIL ${NAME} switcher: Down stopped at window ${s._index}, the last row starts at ${last}`);
            await check('switcher at its last row', rect(s._cards[s._index]));
            const c = rect(s._cards.at(-1));
            for (let i = 0; i < 3; i++) { pointer.notify_absolute_motion(GLib.get_monotonic_time(), c.x + c.w / 2 + i, c.y + c.h / 2); await sleep(60); }
            if (s._index !== s._cards.length - 1) out.push(`FAIL ${NAME} switcher: the pointer on the last card chose ${s._index}`);
            s.close();
        });
        await step('search', async () => {
            const s = ext('search'); s._open(); await sleep(300); await check('search opened', rect(s._box), dockTop());
            s._entry.set_text('s'); await sleep(1500); even('search', s._box, text => text.length > 30);   // (what an app says about itself)
            await check('search results', rect(s._box), dockTop());
            for (const q of ['2*pi+17', '5 km to miles', 'time in tokyo', ':smile', 'zzqqx', 'todo buy milk', 'snip', 'blur']) {
                s._entry.set_text(q); await sleep(700); whole(`search "${q}"`, s._box, text => text.length > 30); await check(`search ${q}`, rect(s._box), dockTop());
            }
            // every setting and action it knows, each in a row as it would be found: not one word of them cut
            const {INDEX} = await import(ext('search').dir.get_child('settings-index.js').get_uri()), collect = s._collect;
            const all = [...INDEX.filter(i => !i.managed).map(i => ({section: 'Settings', ...s._setting(i)})), ...s._registry.list().filter(a => !a.id.startsWith('settings.')).map(a => ({section: 'Actions', ...s._act(a)}))];
            s._collect = () => all; s._entry.set_text('every row'); await sleep(2500);
            const cut = a => [...a.get_layout?.().is_ellipsized() ? [a.text] : [], ...a.get_children().flatMap(cut)], short = s._rows.flatMap(cut);
            out.push(`${short.length || s._rows.length < 250 ? 'FAIL' : 'ok  '} ${NAME} search: ${s._rows.length} settings and actions, cut short: ${[...new Set(short)].join(' | ') || 'none'}`);
            await check('search with every row', rect(s._box), dockTop());
            s._collect = collect; s._close(); await sleep(400);
        });
        await step('layouts', async () => {
            ext('tile')._openSwitcher(); await sleep(600); even('layouts', ext('tile')._switcher._panel); await check('layouts', rect(ext('tile')._switcher._panel)); ext('tile')._closeSwitcher(); await sleep(200);
        });
        await step('emoji', async () => {
            const e = ext('emoji'); e.toggleMenu(); await sleep(900); even('emoji', e.super_btn?.menu.actor ?? e._indicator.super_btn.menu.actor); await check('emoji', rect(e.super_btn?.menu.actor ?? e._indicator.super_btn.menu.actor)); (e.super_btn ?? e._indicator.super_btn).menu.close(); await sleep(300);
        });
        await step('island', async () => {
            give();
            for (const size of ['standard', 'large']) {
                island._settings.set_string('open-size', size); await sleep(300);
                for (const {name} of island._expanded._pages.filter(page => !page.hidden)) {
                    island.expand(name); await sleep(450);
                    await check(`island ${size} ${name}`, body(), dockTop()); whole(`island ${size} ${name}`, island._expanded); apart(`island ${size} ${name}`, standing(), ['island']);
                }
                island.collapse(); await sleep(400);
            }
            island._settings.set_string('open-size', 'standard');
            // and with nothing to tell: what stands there then is Niro's own words
            put('nowPlaying', {available: false}); put('phones', {phones: [], servers: []}); put('usage', {providers: []}); put('reminders', []); put('todos', []); await sleep(500);
            for (const {name} of island._expanded._pages.filter(page => !page.hidden)) {
                island.expand(name); await sleep(450); await check(`island empty ${name}`, body(), dockTop()); whole(`island empty ${name}`, island._expanded);
            }
            island.collapse(); await sleep(900);
            for (const [name, widget] of island._desktopWidgets._widgets) whole(`widget ${name}, empty`, widget);
            give(); await sleep(300);
            island._openVoice({typing: true}); await sleep(900);
            await check('assistant', body(), dockTop()); whole('assistant', island._voice); apart('assistant', standing(), ['island']); island.collapse(); await sleep(400);
            Main.notify('Rani', 'Are we still on for lunch at noon? I can book the usual table.'); await sleep(1600);
            await check('message', body(), dockTop()); whole('message', island._island._view); apart('message', standing(), ['island']); island._dismissAlert(false); island._render(); await sleep(700);
        });
        await step('menus', async () => {
            for (const hides of [true, false]) {
                island._settings.set_boolean('hide-top-bar', hides); await sleep(500);
                for (const name of ['quickSettings', 'dateMenu']) {
                    const menu = Main.panel.statusArea[name].menu; menu.open(false); await sleep(600);
                    const r = rect(menu.box), what = `${name}${hides ? '' : ' under the bar'}`;
                    // (a menu may stand over the desktop's widgets, as over windows)
                    const others = Object.fromEntries(Object.entries(standing()).filter(([key]) => !key.startsWith('widget')));
                    await check(what, r, dockTop()); whole(what, menu.box, text => text.length > 30); apart(what, {...others, [what]: r}, [what]); menu.close(false); await sleep(250);
                }
            }
            island._settings.set_boolean('hide-top-bar', true); await sleep(900);
        });
        await step('panel', async () => {
            await ask('panel');
            const own = () => global.get_window_actors().map(a => a.meta_window).find(w => /Niro Control/.test(w.get_title() ?? ''));
            for (let i = 0; i < 40 && !own(); i++) await sleep(250);
            await sleep(1500); const f = own().get_frame_rect(); await check('panel', {x: f.x, y: f.y, w: f.width, h: f.height}, dockTop());
        });
    };
    run().catch(e => out.push(`FAIL ${NAME}: ${e.message}`)).finally(() => { T.text = `SCREEN${NL}${out.join(NL)}`; T.done = true; });
})();
1
