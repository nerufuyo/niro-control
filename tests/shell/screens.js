// Run in the shell by screens.sh: opens every surface, measures it against the monitor and the dock, and leaves the report in `__screens.text`.
// What only a process outside can do (open windows, start the panel, take a picture) is asked for in `want`, which screens.sh answers with 0.
(function () {
    const GLib = imports.gi.GLib, NL = String.fromCharCode(10);   // (Main comes with Eval; gdbus eats backslashes, so there are none here)
    const T = globalThis.__screens = {done: false, text: '', want: null, name: '', at: 'start'};
    const m = Main.layoutManager.primaryMonitor, out = [];
    const sleep = ms => new Promise(r => GLib.timeout_add(GLib.PRIORITY_DEFAULT, ms, () => { r(); return GLib.SOURCE_REMOVE; }));
    const ask = async want => { T.want = want; for (let i = 0; i < 100 && T.want; i++) await sleep(100); };
    const ext = name => Main.extensionManager.lookup(`${name}@niro.local`).stateObj;
    const rect = a => { const e = a.get_transformed_extents(); return {x: Math.round(e.get_x()), y: Math.round(e.get_y()), w: Math.round(e.get_width()), h: Math.round(e.get_height())}; };
    const find = (a, cls) => a.has_style_class_name?.(cls) ? a : a.get_children().reduce((f, c) => f ?? find(c, cls), null);
    // (asked anew each time: an app that starts can make the icons, and so the dock, smaller)
    const dockTop = () => rect(ext('dock')._dockManager._container).y;
    // `bottom`: how far down the surface may reach
    const check = async (name, r, bottom = m.y + m.height) => {
        const over = [r.x < m.x && 'left', r.y < m.y && 'top', r.x + r.w > m.x + m.width && 'right', r.y + r.h > bottom && `bottom by ${r.y + r.h - bottom}`].filter(Boolean);
        out.push(`${over.length ? 'FAIL' : 'ok  '} ${m.width}x${m.height} ${name}: ${r.w}x${r.h} at ${r.x},${r.y}${over.length ? ` past the ${over.join(', ')}` : ''}`);
        T.name = name.replace(/[^a-z]/g, ''); await ask('shot');
    };
    // the room inside every box of the surface, left against right and top against bottom (padding.js)
    const even = (name, a) => __pad(a).split(' ; ').filter(Boolean).forEach(line => out.push(`FAIL ${m.width}x${m.height} ${name}: ${line}`));
    const step = async (name, fn) => { T.at = name; try { await fn(); } catch (e) { out.push(`FAIL ${m.width}x${m.height} ${name}: ${e.message} ${String(e.stack).split(NL)[0]}`); } };
    const run = async () => {
        for (const e of ['island', 'dock', 'search', 'tile', 'emoji']) Main.extensionManager.enableExtension(`${e}@niro.local`);
        await sleep(9000); Main.welcomeDialog?.close(); Main.overview.hide(); await sleep(1500);
        const dock = ext('dock')._dockManager;
        await step('dock', async () => {
            dock._settings.set_boolean('auto-hide', false); dock._settings.set_boolean('hide-when-maximized', false);
            const apps = imports.gi.Shell.AppSystem.get_default().get_installed().map(a => a.get_id()).slice(0, 24);
            global.settings.set_strv('favorite-apps', apps); await sleep(2500);
            const r = rect(dock._container); even('dock', dock._container);
            await check(`dock with ${dock._iconManager.getIconCount()} apps`, r);
            // under the pointer the row grows: in the middle, and as much at its end
            const wide = () => dock._container.get_children().map(rect).reduce((b, k) => ({x: Math.min(b.x, k.x), y: Math.min(b.y, k.y), w: Math.max(b.x + b.w, k.x + k.w) - Math.min(b.x, k.x), h: b.h}), r);
            const seat = imports.gi.Clutter.get_default_backend?.().get_default_seat() ?? global.stage.context.get_backend().get_default_seat();
            const pointer = seat.create_virtual_device(imports.gi.Clutter.InputDeviceType.POINTER_DEVICE);
            // (it starts at 0,0, the hot corner: its first motion opens the Overview)
            for (let i = 0; i < 2; i++) { pointer.notify_absolute_motion(GLib.get_monotonic_time(), m.x + m.width / 2 + i, m.y + m.height / 2); await sleep(400); }
            Main.overview.hide(); await sleep(1200);
            for (const [name, at] of [['middle', 0.5], ['end', 0.97]]) {
                for (let i = 0; i < 8; i++) { pointer.notify_absolute_motion(GLib.get_monotonic_time(), r.x + r.w * at - 8 + i, r.y + r.h / 2); await sleep(30); }
                await sleep(700); const grown = wide();
                if (grown.w <= r.w) out.push(`FAIL ${m.width}x${m.height} dock pointed at its ${name}: the pointer did not reach it`);
                await check(`dock pointed at its ${name}, icons ${dock._iconManager.iconSize}`, grown);
            }
            pointer.notify_absolute_motion(GLib.get_monotonic_time(), m.x + m.width / 2, m.y + m.height / 2); await sleep(500);
            // at a side there is room for fewer (see fittingIconSize)
            global.settings.set_strv('favorite-apps', apps.slice(0, 12)); dock._settings.set_int('dock-position', 1); await sleep(2500);
            await check(`dock on the left with ${dock._iconManager.getIconCount()} apps, icons ${dock._iconManager.iconSize}`, rect(dock._container));
            global.settings.set_strv('favorite-apps', apps); dock._settings.set_int('dock-position', 0); await sleep(2500);
            await check(`dock back at the bottom, icons ${dock._iconManager.iconSize}`, rect(dock._container));
        });
        await ask('windows'); await sleep(4000);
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
            if (s._index < last) out.push(`FAIL ${m.width}x${m.height} switcher: Down stopped at window ${s._index}, the last row starts at ${last}`);
            await check('switcher at its last row', rect(s._cards[s._index]));
            const c = rect(s._cards.at(-1));
            for (let i = 0; i < 3; i++) { pointer.notify_absolute_motion(GLib.get_monotonic_time(), c.x + c.w / 2 + i, c.y + c.h / 2); await sleep(60); }
            if (s._index !== s._cards.length - 1) out.push(`FAIL ${m.width}x${m.height} switcher: the pointer on the last card chose ${s._index}`);
            s.close();
        });
        await step('search', async () => {
            const s = ext('search'); s._open(); await sleep(500); await check('search opened', rect(s._box), dockTop());
            s._entry.set_text('s'); await sleep(1500); even('search', s._box); await check('search results', rect(s._box), dockTop()); s._close(); await sleep(400);
        });
        await step('layouts', async () => {
            ext('tile')._openSwitcher(); await sleep(600); even('layouts', ext('tile')._switcher._panel); await check('layouts', rect(ext('tile')._switcher._panel)); ext('tile')._closeSwitcher(); await sleep(200);
        });
        await step('emoji', async () => {
            const e = ext('emoji'); e.toggleMenu(); await sleep(900); even('emoji', e.super_btn?.menu.actor ?? e._indicator.super_btn.menu.actor); await check('emoji', rect(e.super_btn?.menu.actor ?? e._indicator.super_btn.menu.actor)); (e.super_btn ?? e._indicator.super_btn).menu.close(); await sleep(300);
        });
        await step('island', async () => {
            const c = ext('island')._controller;
            for (const size of ['standard', 'large']) {
                c._settings.set_string('open-size', size); c.expand(); await sleep(1500);
                await check(`island ${size}`, rect(c._island), dockTop()); c.collapse(); await sleep(900);
            }
        });
        await step('panel', async () => {
            await ask('panel');
            const own = () => global.get_window_actors().map(a => a.meta_window).find(w => /Niro Control/.test(w.get_title() ?? ''));
            for (let i = 0; i < 40 && !own(); i++) await sleep(250);
            await sleep(2500); const f = own().get_frame_rect(); await check('panel', {x: f.x, y: f.y, w: f.width, h: f.height}, dockTop());
        });
    };
    run().catch(e => out.push(`FAIL ${m.width}x${m.height}: ${e.message}`)).finally(() => { T.text = `SCREEN${NL}${out.join(NL)}`; T.done = true; });
})();
1
