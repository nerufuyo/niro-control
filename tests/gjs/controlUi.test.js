// The control panel against real schemas (a throw-away settings backend): every setting binds, writes, reads back and resets;
// and, with a display, the window builds a row for every setting, none of them with a raw HTML entity.
import Adw from 'gi://Adw?version=1';
import GLib from 'gi://GLib';
import Gtk from 'gi://Gtk?version=4.0';
import Pango from 'gi://Pango';

import {CATALOG} from '../../control/build/catalog.js';
import {searchItems} from '../../control/build/logic.js';
import {PARTS} from '../../control/build/pageMap.js';
import {bindingFor, Stores} from '../../control/build/store.js';

const fail = msg => { throw new Error(msg); };
const stores = new Stores();
for (const s of ['niro', 'island', 'dock', 'blur', 'corners'])
    if (!stores.has(s)) fail(`schema for ${s} not found (NIRO_SCHEMA_DIR)`);

const other = (item, v) => {
    switch (item.kind) {
    case 'switch': return !v;
    case 'slider': case 'stepper': return v === item.min ? item.min + (item.step || 1) : item.min;
    case 'select': return (item.options.find(o => String(o.value) !== String(v)) ?? {value: 'Adwaita'}).value;   // a dynamic select (icon themes) has its choices only on the computer
    case 'color': return v === '#112233' ? '#223344' : '#112233';
    case 'list': return ['a', 'b'];
    case 'shortcut': return ['<Super><Alt>z'];
    default: return v === 'x' ? 'y' : 'x';
    }
};

let bound = 0;
for (const item of CATALOG) {
    const b = bindingFor(item, stores);
    if (!b) fail(`${item.id}: no binding`);
    const many = Array.isArray(b) ? b : [b];
    many.forEach((one, n) => {
        const first = one.read();
        if (!one.isDefault()) fail(`${item.id}: a fresh backend should hold the default`);
        let value;
        if (item.kind === 'dict') value = {...first, blurOffset: (first.blurOffset ?? 0) + 5};
        else if (item.kind === 'shortcuts') value = ['<Super><Alt>q'];
        else value = other(item, first);
        one.write(value);
        const back = one.read();
        if (JSON.stringify(back) !== JSON.stringify(value)) fail(`${item.id}[${n}]: wrote ${JSON.stringify(value)}, read ${JSON.stringify(back)}`);
        if (one.isDefault()) fail(`${item.id}[${n}]: should differ from the default after a write`);
        one.reset();
        if (!one.isDefault()) fail(`${item.id}[${n}]: reset did not restore the default`);
    });
    bound++;
}
if (bound !== CATALOG.length) fail(`bound ${bound} items of ${CATALOG.length}`);

// dictionary fields keep their siblings: changing the radius leaves the rest of the setting as it was
const radius = bindingFor(CATALOG.find(i => i.id === 'corners.global-rounded-corner-settings.borderRadius'), stores);
const keep = bindingFor(CATALOG.find(i => i.id === 'corners.global-rounded-corner-settings.keepRoundedCorners.maximized'), stores);
radius.write(20); keep.write(true);
if (radius.read() !== 20 || keep.read() !== true) fail('nested corner fields did not stick');
const raw = stores.by.corners.get_value('global-rounded-corner-settings').deep_unpack();
for (const k of ['padding', 'smoothing', 'borderColor', 'enabled']) if (!(k in raw)) fail(`corner field ${k} was lost`);

// GTK 4.24 answers true to a second init_check after a first one failed: ask once
const display = Gtk.init_check();
if (!display) {
    print('controlUi: bindings ok; no display, window checks skipped');
} else {
    Adw.init();
    const {buildWindow} = await import('../../control/build/window.js');
    const {ProfileEngine} = await import('../../control/build/profiles.js');
    const {PRESET_KEYS, PRESETS} = await import('../../control/build/appearance.js');
    const app = new Adw.Application({application_id: 'org.niro.ControlTest'});
    app.register(null);
    // a look put to use while the panel is closed: the preset's name follows when it opens, and an Undo there gives that look back
    const engine = new ProfileEngine(stores), look = values => Object.fromEntries(PRESET_KEYS.map(k => [`niro.${k}`, values[k]]));
    engine.applySettings(look(PRESETS.solid));
    const {window, model, search, shared, select, where, ensureAll, undo} = buildWindow(app);
    const preset = want => { if (model.read('niro.preset') !== want) fail(`the look is ${want}, the panel says ${model.read('niro.preset')}`); };
    preset('solid');
    const {backup} = engine.applySettings(look(PRESETS.crystal), 'look');
    preset('crystal');
    engine.restore(backup, '');
    const other = PRESET_KEYS.filter(k => model.read(`niro.${k}`) !== PRESETS.solid[k]);
    if (other.length) fail(`Undo of a look gave another one back (${other})`);
    for (const k of [...PRESET_KEYS, 'preset']) stores.by.niro.reset(k);
    // a message is text, not markup: with & in it, it was blank
    model.history.add('Work & Play', () => {}); undo.emit('clicked');
    const says = (w, text) => { for (let c = w.get_first_child(); c; c = c.get_next_sibling()) if ((c instanceof Gtk.Label && c.get_text() === text) || says(c, text)) return true; return false; };
    if (!says(window, 'Put back: Work & Play')) fail('a message with & in it is not shown');
    ensureAll();
    const names = new Set(); let labels = 0;
    const walk = w => {
        if (w.get_name && CATALOG.some(i => i.id === w.get_name())) names.add(w.get_name());
        if (w instanceof Gtk.Label) {
            labels++;
            let shown = w.get_label() ?? '';
            if (w.get_use_markup()) { try { shown = Pango.parse_markup(shown, -1, '\0')[2]; } catch (_e) { /* not markup */ } }
            if (/&(apos|quot|amp|lt|gt|#\d+);/.test(shown)) fail(`raw entity shown: ${shown}`);
        }
        for (let c = w.get_first_child(); c; c = c.get_next_sibling()) walk(c);
    };
    walk(window);
    const missing = CATALOG.filter(i => !names.has(i.id)).map(i => i.id);
    if (missing.length) fail(`no row for: ${missing.join(', ')}`);
    // every search hit builds, and a search for an item's own title finds that item
    for (const item of CATALOG) {
        const found = searchItems(CATALOG, item.title);
        if (!found.some(f => f.id === item.id)) fail(`searching "${item.title}" does not find ${item.id}`);
    }
    // a search shows every hit and nothing else, and builds no row again (one per query stayed alive for good: its settings signals hold it)
    const list = shared.list.widget, rowsNow = () => [...model.rows.values()].reduce((n, r) => n + r.length, 0), rowsBefore = rowsNow();
    const rowsShown = () => {
        const out = [], seen = w => { if (!w.get_visible()) return; if (CATALOG.some(i => i.id === w.get_name())) out.push(w.get_name()); for (let c = w.get_first_child(); c; c = c.get_next_sibling()) seen(c); };
        seen(list);
        return out.sort();
    };
    const same = (got, want, what) => { if (JSON.stringify(got) !== JSON.stringify(want.map(i => i.id).sort())) fail(`${what}: ${got}`); };
    for (const q of ['blur', 'blu', 'blur']) {
        search.set_text(q); search.emit('search-changed');   // (GTK waits a moment for the next letter)
        if (where().menu !== null) fail('typing does not look in every part');
        same(rowsShown(), searchItems(CATALOG, q), `searching ${q}`);
    }
    if (rowsNow() !== rowsBefore) fail(`searching built the rows again (${rowsBefore} -> ${rowsNow()})`);
    search.set_text(''); search.emit('search-changed');
    if (where().menu !== 'Dock') fail(`an emptied search did not go back to the part of before: ${JSON.stringify(where())}`);
    // every page of before opens, and a part's list holds all of its settings
    for (const [id, page] of [['tiling', 'tiling'], ['about', 'about'], ['notifications', 'notifications'], ['compat', 'compat'], ['studio', 'studio']]) { select(id); if (where().tool !== page) fail(`${id} opened ${JSON.stringify(where())}`); }
    for (const {id, menu} of PARTS) {
        select(id); if (where().menu !== menu || shared.list.desk.part !== menu) fail(`${id} did not choose its part`);
        same(rowsShown(), CATALOG.filter(i => i.menu === menu), `all of ${menu}`);
    }
    // a link from Search: the page and the title of a setting. Another part's setting is found all the same
    select('dock', 'Icon size'); if (where().menu !== 'Dock' || !rowsShown().includes('dock.icon-size')) fail(`the link to Icon size shows ${rowsShown()}`);
    select('dock', 'Emoji per row'); if (where().menu || !rowsShown().includes('emoji.nbcols')) fail(`the link to an emoji setting shows ${rowsShown()}`);
    // a setting two parts share has its control in both, and they move together
    const [glass, shown] = ['windows.opacity', 'niro.opacity'].map(id => model.binding(model.item(id)));
    const rowOf = id => model.rows.get(id)[0]._control;
    if (!rowOf('windows.opacity') || rowOf('windows.opacity').constructor !== rowOf('niro.opacity').constructor) fail('a shared setting has no control of its own');
    glass.write(61); if (shown.read() !== 61) fail('the two places of the glass opacity hold two values');
    model.history.undo();
    // Undo: a change in the window is taken back
    const size = model.binding(model.item('dock.icon-size')); size.write(64);
    // one press away from anywhere: the list at the left, one of its names lit
    const button = test => { const find = w => { if (w instanceof Gtk.ToggleButton && test(w)) return w; for (let c = w.get_first_child(); c; c = c.get_next_sibling()) { const got = find(c); if (got) return got; } return null; }; return find(window); };
    const press = name => button(w => w.name === name).emit('clicked');
    const lit = () => ['start', 'dock', 'island', 'look', 'windows', 'search', 'profiles', 'flow', 'connectivity', 'backup', 'permissions', 'about'].filter(id => button(w => w.name === `open-${id}`).active);
    press('open-backup'); if (where().tool !== 'backup' || String(lit()) !== 'backup') fail(`Backup is not one press away: ${lit()}`);
    press('open-look'); if (where().menu !== 'Look' || String(lit()) !== 'look') fail(`Look is not one press away: ${lit()}`);
    press('open-start'); if (where().tool !== 'start' || String(lit()) !== 'start') fail(`Start here is not one press away: ${lit()}`);
    press('open-look'); press('open-look'); if (String(lit()) !== 'look') fail('pressing the page that is open puts its light out');
    select('tiling'); if (String(lit()) !== 'windows') fail(`Tiling stands in Windows, lit is ${lit()}`);
    // a group further down is a card that opens in place; under a search every group with an answer stands open
    const find = (w, test) => { if (test(w)) return w; for (let c = w.get_first_child(); c; c = c.get_next_sibling()) { const got = find(c, test); if (got) return got; } return null; };
    const fold = name => find(window, w => w.name === `fold:${name}`), stands = name => find(fold(name).get_parent().get_parent(), w => w instanceof Gtk.Revealer).get_reveal_child();
    select('dock');
    if (!stands('Dock/Most used') || fold('Dock/Most used').get_parent().get_visible()) fail('the most used settings are not simply there');
    if (stands('Dock/Icons')) fail('a group further down is open before it is asked for');
    fold('Dock/Icons').emit('clicked'); if (!stands('Dock/Icons')) fail('a press did not open the group');
    fold('Dock/Icons').emit('clicked'); if (stands('Dock/Icons')) fail('a second press did not close the group');
    select('dock', 'Icon theme'); if (!stands('Dock/Icons')) fail('the group a search finds is closed');
    select('dock'); if (stands('Dock/Icons')) fail('a search left its group open');
    shared.list.reveal('Dock', 'Shortcuts'); if (!stands('Dock/Shortcuts')) fail('a link to a group did not open it');
    // "Changed" leaves only that one, and pressed again it brings the rest back
    select('dock'); if (button(w => w.name === 'only-changed').label !== 'Changed  1') fail('the changed one is not counted');
    press('only-changed'); same(rowsShown(), [{id: 'dock.icon-size'}], 'only the changed ones');
    press('only-changed'); same(rowsShown(), CATALOG.filter(i => i.menu === 'Dock'), 'all of them again');
    model.history.undo();
    if (!size.isDefault()) fail('Undo did not put the icon size back');
    // a shortcut another setting uses is refused, and a setting's own shortcut is not a conflict with itself
    const {findConflict} = await import('../../control/build/logic.js');
    const music = model.binding(CATALOG.find(i => i.id === 'island.shortcut-music'));
    const clash = findConflict('<Super><Alt>n', model.takenShortcuts([music]));
    if (clash?.owner !== 'Island › Shortcut to the Notifications page') fail(`expected a conflict with the notifications shortcut, got ${JSON.stringify(clash)}`);
    if (findConflict('<Super><Alt>m', model.takenShortcuts([music]))) fail('a setting conflicted with its own shortcut');
    if (!findConflict('<Alt><Super>M', model.takenShortcuts([]))) fail('the same keys in another order were not seen as a conflict');
    print(`controlUi: ok (${bound} bindings, ${names.size} rows, ${labels} labels)`);
}

// The shortcut recorder, driven with key events: records, refuses a clash or a bare key, clears, cancels
if (display) {
    const {settingsText, shortcutRecorder} = await import('../../control/build/components.js');
    const {Model} = await import('../../control/build/pages.js');
    const Gdk = (await import('gi://Gdk?version=4.0')).default;
    const toasts = [];
    const ctx = {toast: m => toasts.push(m), openLook: () => {}, inhibitShortcuts: () => {}, takenShortcuts: e => model2.takenShortcuts(e), window: null};
    const model2 = new Model(ctx);
    const music = model2.binding(CATALOG.find(i => i.id === 'island.shortcut-music'));
    const rec = shortcutRecorder('Music', music, ctx);
    const SUPER_ALT = Gdk.ModifierType.SUPER_MASK | Gdk.ModifierType.ALT_MASK;
    rec.click();
    if (!rec.press(Gdk.KEY_z, SUPER_ALT)) fail('recorder ignored a key while recording');
    if (music.read()[0] !== '<Super><Alt>z') fail(`recorded ${music.read()}`);
    rec.click(); rec.press(Gdk.KEY_n, SUPER_ALT);                       // Notifications already has Super+Alt+N
    if (music.read()[0] !== '<Super><Alt>z' || !toasts.some(t => /Already used by Island › Shortcut to the Notifications page/.test(t))) fail(`a clash was not refused (${toasts})`);
    rec.press(Gdk.KEY_m, 0);                                            // a bare letter
    if (!toasts.some(t => /at least one modifier/.test(t))) fail('a bare key was not refused');
    rec.press(Gdk.KEY_BackSpace, 0);
    if (music.read().length !== 0) fail('Backspace did not clear the shortcut');
    rec.click(); rec.press(Gdk.KEY_Escape, 0);
    rec.click(); rec.press(Gdk.KEY_q, SUPER_ALT); rec.click(); rec.press(Gdk.KEY_Escape, 0);
    if (music.read()[0] !== '<Super><Alt>q') fail('Escape should leave the shortcut as it was');
    music.reset();
    // rules typed with a mistake are not saved (none would apply any more): the reason is said, and the text stays to be put right
    for (const id of ['tile.advanced-rules', 'niro.app-rules']) {
        const item = CATALOG.find(i => i.id === id), rules = model2.binding(item), was = rules.read(), {widget} = settingsText(item, rules, ctx);
        widget.set_text('[{'); widget.emit('activate');
        if (rules.read() !== was || widget.get_text() !== '[{' || !/^Couldn't save .*JSON/.test(toasts.at(-1))) fail(`${id}: a typo was saved (${toasts.at(-1)})`);
    }
    print('controlUi: shortcut recorder ok');
}

// Simple and Advanced: only what is shown changes. Every setting keeps a row in both modes, and no value moves.
if (display) {
    const {buildWindow} = await import('../../control/build/window.js');
    const {ProfileEngine} = await import('../../control/build/profiles.js');
    const {homeData} = await import('../../control/build/homePage.js');
    const app = new Adw.Application({application_id: 'org.niro.ControlModeTest'});
    app.register(null);
    const {window, model, ensureAll} = buildWindow(app);
    ensureAll();
    const engine = new ProfileEngine(model.stores);
    const rowsNow = () => {
        const names = new Set(); const hidden = [];
        const walk = w => {
            if (w.get_name && CATALOG.some(i => i.id === w.get_name())) { names.add(w.get_name()); if (!w.get_mapped?.() && w.get_visible?.() === false) hidden.push(w.get_name()); }
            for (let c = w.get_first_child(); c; c = c.get_next_sibling()) walk(c);
        };
        walk(window);
        return {names, hidden};
    };
    const values = JSON.stringify(engine.capture());
    model.setMode('simple', false);
    const simple = rowsNow();
    model.setMode('advanced', false);
    const advanced = rowsNow();
    model.setMode('simple', false);
    if (simple.names.size !== CATALOG.length || advanced.names.size !== CATALOG.length) fail(`rows: simple ${simple.names.size}, advanced ${advanced.names.size}`);
    if (JSON.stringify(engine.capture()) !== values) fail('switching mode changed a value');
    if (model.advancedWidgets.length < 3) fail('what only Advanced shows was not found');
    // what only Advanced shows (hex fields, raw data) is hidden in Simple; a setting never is
    model.setMode('simple', false);
    if (model.advancedWidgets.some(w => w.get_visible())) fail('an Advanced group is shown in Simple mode');
    model.setMode('advanced', false);
    if (model.advancedWidgets.some(w => !w.get_visible())) fail('an Advanced group is hidden in Advanced mode');
    model.setMode('simple', false);
    const d = homeData(model, []);
    if (d.config.total !== CATALOG.filter(i => !i.managed).length) fail(`home counts ${d.config.total} settings`);
    if (!d.look.accent || !d.dock.position) fail('home is missing the look or the dock');
    // accessibility audit: a button with an icon and no text must say what it does (a tooltip, which screen readers also use),
    // every entry and switch must be reachable by keyboard
    const unlabeled = [], unfocusable = [];
    const audit = w => {
        const name = w.constructor.name;
        // only the buttons this project makes: GTK's own parts (spin arrows, back button, window controls) label themselves
        const ours = !(w.get_parent() instanceof Gtk.SpinButton) && w.get_parent()?.constructor.name !== 'unknown_AdwBackButton' && !(w.get_parent() instanceof Gtk.WindowControls);
        if ((w instanceof Gtk.Button || w instanceof Gtk.MenuButton) && w.get_icon_name?.() && ours && !w.get_tooltip_text()) unlabeled.push(`${name}:${w.get_icon_name()}`);
        if ((w instanceof Gtk.Switch || w instanceof Gtk.Entry || w instanceof Gtk.SearchEntry || w instanceof Gtk.Scale) && !w.get_focusable() && !w.get_can_focus()) unfocusable.push(name);
        for (let c = w.get_first_child(); c; c = c.get_next_sibling()) audit(c);
    };
    audit(window);
    if (unlabeled.length) fail(`icon-only buttons without a tooltip: ${[...new Set(unlabeled)].join(', ')}`);
    if (unfocusable.length) fail(`controls the keyboard cannot reach: ${unfocusable.join(', ')}`);
    // Compatibility: Window fade (with its warning) exists per application, but only in Advanced mode
    const fadeBoxes = model.advancedWidgets.filter(w => { let found = false; const walk = x => { if (x instanceof Gtk.Switch && /Window fade lowers the opacity/.test(x.get_tooltip_text() ?? '')) found = true; for (let c = x.get_first_child?.(); c; c = c.get_next_sibling()) walk(c); }; walk(w); return found; });
    if (!fadeBoxes.length) fail('no Window fade control with its warning was found in Compatibility');
    model.setMode('simple', false);
    if (fadeBoxes.some(w => w.get_visible())) fail('Window fade is shown in Simple mode');
    model.setMode('advanced', false);
    if (fadeBoxes.some(w => !w.get_visible())) fail('Window fade is missing in Advanced mode');
    model.setMode('simple', false);
    const ids = d.health.map(h => h.id);
    if (JSON.stringify(ids) !== JSON.stringify(['configuration', 'extensions', 'service', 'profile', 'recovery', 'restart', 'gaming', 'stability'])) fail(`health rows: ${ids}`);
    if (d.health.some(h => !['healthy', 'attention', 'recovery', 'unavailable'].includes(h.state))) fail('a health row has no valid state');
    print('controlUi: modes and home ok');
}

// The narrowest window holds every page, so nothing is cut off at the side
if (display) {
    const {buildWindow} = await import('../../control/build/window.js');
    const {PAGE_IDS, placeOf} = await import('../../control/build/pageMap.js');
    const PAGES = [...new Map(PAGE_IDS.map(id => [JSON.stringify(placeOf(id)), id])).values()];   // (several names open the same page: each page once)
    const app = new Adw.Application({application_id: 'org.niro.ControlWidthTest'});
    app.register(null);
    const {window, select, split} = buildWindow(app);
    // the list at the left goes behind a button at 780 px: from there on the page has the window for itself, just above it 176 less
    const least = Math.min(window.get_size_request()[0], 781 - split.get_max_sidebar_width());
    for (const id of PAGES) {
        select(id);
        const need = split.get_content().measure(Gtk.Orientation.HORIZONTAL, -1)[0];
        if (need > least) fail(`"${id}" needs ${need} px, the page can be ${least} px narrow`);
    }
    print('controlUi: narrow widths ok');

    // As much room at the left as at the right, and above as below: measured where the widgets stand, on every page, with GNOME's "Large Text" on
    Gtk.Settings.get_default().gtk_xft_dpi = 1.25 * 96 * 1024;
    window.present();
    const content = split.get_content();
    const settle = (ms = 150) => { const loop = new GLib.MainLoop(null, false); GLib.timeout_add(GLib.PRIORITY_DEFAULT, ms, () => { loop.quit(); return false; }); loop.run(); };
    for (let i = 0; i < 40 && !content.get_width(); i++) settle();
    settle(1000);   // (Niro Tile moves a new window to its place)
    const all = (w, test, out = []) => { if (!w.get_mapped() || !w.get_width()) return out; if (test(w)) out.push(w); for (let c = w.get_first_child(); c; c = c.get_next_sibling()) all(c, test, out); return out; };
    const box = w => { const [, r] = w.compute_bounds(content); return {l: r.get_x(), r: content.get_width() - r.get_x() - r.get_width(), t: r.get_y(), b: r.get_y() + r.get_height()}; };
    const card = w => !w.get_ancestor(Gtk.ListBoxRow) && (w.has_css_class('boxed-list') || w.has_css_class('niro-fold') || w.has_css_class('niro-card') || (w instanceof Gtk.ListBox && w.get_ancestor(Adw.PreferencesGroup)));
    const whole = id => all(content, w => w instanceof Gtk.Label && w.get_layout().is_ellipsized()).forEach(l => fail(`"${id}" at ${content.get_width()} px: "${l.get_text()}" is cut short`));
    let lines = 0, texts = 0;
    for (const id of PAGES) {
        select(id);
        // (every group open: what is folded has no place to measure)
        const folds = []; const heads = w => { if (w.name?.startsWith('fold:')) folds.push(w); for (let c = w.get_first_child(); c; c = c.get_next_sibling()) heads(c); }; heads(content);
        folds.filter(f => f.get_mapped()).forEach(f => f.emit('clicked'));
        settle(folds.length ? 350 : 150);
        for (let i = 0; i < 20 && !content.get_mapped(); i++) settle();   // (out of sight for a moment when a tiling window manager makes the window narrow)
        const ends = (w, side) => Math.min(...all(all(w, c => c instanceof Adw.HeaderBar)[0], c => c instanceof Gtk.Button).map(b => box(b)[side]));
        const left = split.get_collapsed() ? content : split.get_sidebar(), [, pane] = left.compute_bounds(content);   // (a tiled window may be too narrow for the list)
        if (ends(left, 'l') - pane.get_x() !== 16 || ends(content, 'r') !== 16) fail(`the header of "${id}" is not 16 px from both sides`);
        whole(id);
        const at = new Map();   // the cards that stand beside each other count as one line
        for (const b of all(content, w => card(w) && !card(w.get_parent())).map(box)) at.set(Math.round(b.t), [...(at.get(Math.round(b.t)) ?? []), b]);
        for (const [y, bs] of at) {
            const l = Math.min(...bs.map(b => b.l)), r = Math.min(...bs.map(b => b.r));
            if (Math.abs(l - r) > ((l + r) % 2 ? 1 : 0.5)) fail(   // (an odd rest cannot be halved in whole pixels)
                `"${id}": the cards at ${y} have ${l} px at the left and ${r} at the right`);
            lines++;
        }
        for (const row of all(content, w => w instanceof Adw.ActionRow && !(w instanceof Adw.ExpanderRow))) {
            const title = all(row, w => w instanceof Gtk.Box && w.has_css_class('title'))[0], o = box(row), i = title && box(title);
            if (i && Math.abs(i.t - o.t - (o.b - i.b)) > 1) fail(`"${id}": ${row.title} has ${i.t - o.t} px above its text and ${o.b - i.b} below`);
            texts++;
        }
    }
    if (lines < 60 || texts < 200) fail(`only ${lines} lines of cards and ${texts} rows were measured`);
    // and no word is cut in the narrowest window either (the groups are still open)
    window.set_default_size(...window.get_size_request()); settle(600);
    for (const id of PAGES) { select(id); settle(150); whole(id); }
    print(`controlUi: even margins ok (${lines} lines of cards, ${texts} rows)`);
}
