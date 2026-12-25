// @ts-nocheck: GTK / libadwaita are untyped here
// The window of Niro Control: the one control panel for the look of the desktop. Runs under `gjs -m`.
// One list at the left stays on every page: Start here, the five parts of the desktop, then the pages that belong to no part. Each is one click
// away from anywhere. A narrow window (half of a laptop's screen) keeps the list behind a button. The header has the search and Undo in reach.
import Adw from 'gi://Adw?version=1';
import Gdk from 'gi://Gdk?version=4.0';
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import GObject from 'gi://GObject';
import Gtk from 'gi://Gtk?version=4.0';

import {CATALOG} from './catalog.js';
import {settingsSearch} from './components.js';
import {listPage} from './listPage.js';
import {searchItems} from './logic.js';
import {startPage} from './startPage.js';
import {updates} from './updates.js';
import {PAGE_IDS, PARTS, placeOf, TOOLS} from './pageMap.js';
import {Model, page} from './pages.js';
import {detectPreset, effective, PRESET_KEYS, PRESETS} from './appearance.js';
import {stylesheet} from './appearanceTokens.js';
import {aiConnectionsGroup} from './aiConnections.js';
import {appearanceStudioPage} from './appearanceStudio.js';
import {backupPage} from './backupPage.js';
import {compatPage} from './compatPage.js';
import {connectivityPage} from './connectivityPage.js';
import {permissionsPage} from './permissionsPage.js';
import {flowPage} from './flowPage.js';
import {aboutPage, homeData, worst} from './homePage.js';
import {hubPage} from './hubPage.js';
import {profilesPage} from './profilesPage.js';
import {tilingPage} from './tilingPage.js';
import {EXTENSION_DIRS} from './store.js';

export {PAGE_IDS};

/** The parts of the shell that were updated on disk after the shell started: they run their old code until the next login. */
export function staleParts(): string[] {
    try {
        const pid = new TextDecoder().decode(GLib.spawn_command_line_sync('pidof -s gnome-shell')[1]).trim();
        const started = Gio.File.new_for_path(`/proc/${pid}`).query_info('time::modified', 0, null).get_modification_date_time().to_unix();
        const parts = [['Island', 'island'], ['Dock', 'dock'], ['Search', 'search'], ['Blur', 'blur'], ['Corners', 'corners'], ['Tile', 'tile']];
        return parts.filter(([, id]) => {
            return EXTENSION_DIRS.some(dir => {
                const f = Gio.File.new_for_path(`${dir}/${id}@niro.local/extension.js`);
                return f.query_exists(null) && f.query_info('time::modified', 0, null).get_modification_date_time().to_unix() > started;
            });
        }).map(([name]) => name);
    } catch (_e) {
        return [];
    }
}

export function buildWindow(app) {
    const provider = new Gtk.CssProvider();
    const manager = Adw.StyleManager.get_default();
    let model;
    // the glass follows Look > Opacity and the dark/light scheme; nothing else in the panel does
    const a11y = new Gio.Settings({schema_id: 'org.gnome.desktop.a11y.interface'});
    const read = id => model?.read(`niro.${id}`);
    const values = () => Object.fromEntries(PRESET_KEYS.map(k => [k, read(k)]));
    // what the panel shows: the settings, made safer where readability needs it (high contrast, safe mode, floors)
    const restyle = () => {
        const e = effective(values(), {safeMode: read('safe-mode') === true, highContrast: manager.get_high_contrast() || a11y.get_boolean('high-contrast')});
        const scheme = read('color-scheme') === 'dark' ? 'dark' : read('color-scheme') === 'light' ? 'light' : (manager.get_dark() ? 'dark' : 'light');
        const on = read('universal-enabled') !== false && read('affect-gtk') !== false;
        // switched off, the panel keeps its own readable defaults instead of the shared glass
        provider.load_from_string(stylesheet(scheme, on ? e.glass : 100, read('tint'), on ? {sidebar: e.sidebar, content: e.content, elevated: e.elevated} : {sidebar: 100, content: 100, elevated: 100}, read('accent'), Gtk.check_version(4, 16, 0) === null));
    };
    restyle();
    // above USER (800): a user-wide ~/.config/gtk-4.0/gtk.css theme must not repaint the panel's layers (it set opaque backgrounds and a fixed text colour)
    Gtk.StyleContext.add_provider_for_display(Gdk.Display.get_default(), provider, Gtk.STYLE_PROVIDER_PRIORITY_USER + 50);

    const overlay = new Adw.ToastOverlay();
    const window = new Adw.ApplicationWindow({application: app, title: 'Niro Control', default_width: 860, default_height: 620, css_classes: ['niro-window']});
    window.set_size_request(620, 438);
    const size = (GLib.getenv('NIRO_SIZE') ?? '').match(/^(\d+)x(\d+)$/); // to look at the panel at another size
    if (size) window.set_default_size(Number(size[1]), Number(size[2]));

    const ctx = {
        window,
        toast: (message, retry, label = 'Retry') => {
            const t = Adw.Toast.new(GLib.markup_escape_text(message, -1));
            t.set_timeout(retry ? 8 : 4);
            if (retry) { t.set_button_label(label); t.connect('button-clicked', retry); }
            overlay.add_toast(t);
        },
        openLook: () => openList('Look'),
        go: id => select(id),
        list: (menu, query = '', changed = false) => openList(menu, query, changed),
        group: (menu, group) => { openList(menu); shared.list.reveal(menu, group); },
        together: (title, act) => model.history.together(title, act),
        /** A change made around the model (a profile, a backup), with the way to take it back. */
        undoable: (title, undo) => { const entry = model.history.add(title, undo); return () => takeBack(entry); },
        focusSearch: () => search.grab_focus(),
        logout: () => { try { Gio.Subprocess.new(['gnome-session-quit', '--logout'], Gio.SubprocessFlags.NONE); } catch (e) { ctx.toast(`Couldn't log out: ${e.message}`); } },
        takenShortcuts: except => model.takenShortcuts(except),
        inhibitShortcuts: on => {
            // Super+… would go to the shell instead of the recorder: ask it to leave the keys to this window
            const surface = window.get_surface();
            if (surface?.inhibit_system_shortcuts && on) surface.inhibit_system_shortcuts(null);
            else if (surface?.restore_system_shortcuts && !on) surface.restore_system_shortcuts();
        },
    };
    model = new Model(ctx);
    const watch = (id, fn) => { const b = model.binding(CATALOG.find(i => i.id === id)); if (b && !Array.isArray(b)) b.subscribe(fn); };
    for (const id of ['accent', 'tint', 'universal-enabled', 'affect-gtk', 'safe-mode', 'color-scheme', ...PRESET_KEYS]) watch(`niro.${id}`, restyle);
    // choosing a preset writes its values; changing a value by hand makes the preset "custom"
    let applying = false;
    watch('niro.preset', () => {
        const name = read('preset');
        if (applying || !PRESETS[name] || detectPreset(values()) === name) return;
        applying = true;
        try { model.history.quietly(() => { for (const k of PRESET_KEYS) model.binding(model.item(`niro.${k}`)).write(PRESETS[name][k]); }); } finally { applying = false; }
        restyle();
    });
    const syncPreset = () => {
        const name = detectPreset(values());
        if (applying || read('preset') === name) return;
        applying = true;
        try { model.history.quietly(() => model.binding(model.item('niro.preset')).write(name)); } finally { applying = false; }
    };
    for (const k of PRESET_KEYS) watch(`niro.${k}`, syncPreset);
    syncPreset();   // a profile put to use while the panel was closed (from Search, a game, the command line) changes the values alone
    a11y.connect('changed::high-contrast', restyle); manager.connect('notify::high-contrast', restyle);
    manager.connect('notify::dark', restyle);
    restyle();
    const stale = GLib.getenv('NIRO_NOBANNER') ? [] : staleParts();
    ctx.stale = stale;
    const motion = new Gio.Settings({schema_id: 'org.gnome.desktop.interface'});
    ctx.motion = () => motion.get_boolean('enable-animations');
    const shared = {};
    shared.profiles = profilesPage(model.engine, ctx);
    shared.list = listPage(model, ctx);
    shared.start = startPage(model, ctx);
    shared.updates = ctx.updates = updates(model, ctx, stale);
    shared.about = aboutPage(model, ctx, shared.profiles);
    shared.compat = compatPage(model, ctx);
    shared.studio = appearanceStudioPage(model, ctx);
    shared.flow = flowPage(model, ctx);
    shared.notifications = hubPage(model, ctx);
    shared.hub = shared.notifications;
    shared.backup = backupPage(model, ctx, undefined, undefined, undefined, shared.profiles.backups);
    shared.permissions = permissionsPage(model, ctx);
    shared.connectivity = connectivityPage(ctx);
    shared.ai = {widget: page(aiConnectionsGroup(model, ctx))};
    shared.tiling = {widget: tilingPage(model, ctx)};
    window.connect('close-request', () => { for (const k of ['studio', 'flow', 'hub', 'backup', 'permissions']) shared[k].dispose(); shared.updates.monitor.cancel(); return false; });

    const content = new Gtk.Stack({hexpand: true, vexpand: true, hhomogeneous: false, vhomogeneous: false, transition_type: Gtk.StackTransitionType.CROSSFADE});
    // reduced motion: GNOME's animations switch also stops the panel's crossfade
    const syncMotion = () => content.set_transition_duration(ctx.motion() ? 140 : 0);
    syncMotion(); motion.connect('changed::enable-animations', syncMotion);
    content.add_named(shared.list.widget, 'list');
    for (const t of TOOLS) content.add_named(shared[t.id].widget, t.id);

    // ---- the list that is always there
    const nav = new Gtk.Box({orientation: Gtk.Orientation.VERTICAL, spacing: 2, css_classes: ['niro-nav'], margin_start: 16, margin_end: 16, margin_top: 12, margin_bottom: 16, accessible_role: Gtk.AccessibleRole.NAVIGATION});
    nav.update_property([Gtk.AccessibleProperty.LABEL], ['Pages']);
    const [start, ...tools] = TOOLS.filter(t => !t.menu).map(t => [t.id, t.label, t.sub]), names = new Map();
    for (const entries of [[start], PARTS.map((p, i) => [p.id, p.menu, `${p.menu} (Ctrl+${i + 1})`]), tools]) {
        entries.forEach(([id, label, tooltip_text], i) => {
            const b = new Gtk.ToggleButton({child: new Gtk.Label({label, xalign: 0}), tooltip_text, name: `open-${id}`, margin_top: !i && id !== start[0] ? 14 : 0});
            b.connect('clicked', () => select(id));
            nav.append(b);
            names.set(id, b);
        });
    }
    const split = new Adw.OverlaySplitView({min_sidebar_width: 176, max_sidebar_width: 176});

    // ---- the line over a tool or a search: back, its name, and what it is or how many it found
    const back = new Gtk.Button({icon_name: 'go-previous-symbolic', css_classes: ['niro-round'], valign: Gtk.Align.CENTER, tooltip_text: 'Back (Esc)'});
    const title = new Gtk.Label({css_classes: ['niro-title'], accessible_role: Gtk.AccessibleRole.HEADING}), count = new Gtk.Label({css_classes: ['dim-label'], xalign: 0, hexpand: true, wrap: true, lines: 2, ellipsize: 3, valign: Gtk.Align.CENTER});
    const line = new Gtk.Box({spacing: 10, margin_start: 16, margin_end: 16, margin_top: 12, height_request: 28});
    [back, title, count].forEach(w => line.append(w));
    const lineClamp = new Adw.Clamp({child: line, maximum_size: 760, tightening_threshold: 760});

    // ---- where the panel is: {menu} a part with all of its settings (null: every part) | {tool}. A search and `changed` only narrow the list.
    let at = {menu: PARTS[0].menu}, part = at.menu, before = null, silent = false;
    const setQuery = text => { silent = true; search.set_text(text); silent = false; };
    const render = () => {
        const tool = TOOLS.find(t => t.id === at.tool), query = search.get_text();
        const said = tool ? tool.sub : shared.list.show({menu: at.menu, query, changed: at.changed});
        part = tool ? tool.menu ?? part : at.menu ?? part;
        content.set_visible_child_name(at.tool ?? 'list');
        line.set_margin_bottom(tool ? 8 : 0);   // (the list has its own room above)
        lineClamp.set_visible(Boolean(tool || query.trim() || at.changed || !at.menu));
        back.set_visible(!tool || Boolean(tool.menu));   // (a page with a name at the left needs no way back)
        changed.set_visible(!tool);
        title.set_label(tool?.title ?? at.menu ?? 'All settings');
        count.set_label(said);
        for (const [id, b] of names) b.set_active(id === at.tool || (tool ? Boolean(tool.menu) : true) && PARTS.some(p => p.id === id && p.menu === (tool ?? at).menu));
        if (split.get_collapsed()) split.set_show_sidebar(false);
    };
    const openList = (menu, query = '', changed = false) => {
        at = {menu: menu ?? null, changed}; before = null;
        setQuery(query);
        render();
        // (the button that was pressed may be gone with its page)
        (lineClamp.get_visible() ? back : names.get(PARTS.find(p => p.menu === menu).id)).grab_focus();
    };
    /** Opens a page by any name it ever had, with a search typed in: over that part when it has an answer, else over everything. */
    const select = (id, query = '') => {
        const place = placeOf(id) ?? {part};
        if (!place.tool) { openList(!query || searchItems(CATALOG, query).some(i => i.menu === place.part) ? place.part ?? null : null, query); return; }
        at = {tool: place.tool}; before = null;
        setQuery('');
        render();
        (names.get(place.tool) ?? back).grab_focus();
    };
    const goBack = () => { const to = before ?? {menu: part}; before = null; setQuery(''); at = to; render(); };
    back.connect('clicked', goBack);
    // what is typed is looked for in every part; emptied, the page of before is there again
    const find = query => {
        if (silent) return;
        if (query.trim() && !before) { before = at; at = {menu: null}; }
        else if (!query.trim() && before) { at = before; before = null; }
        render();
    };
    const search = settingsSearch(find, CATALOG.length);
    search.connect('stop-search', () => goBack());
    search.connect('activate', () => { if (!at.tool) shared.list.focusFirst(); });
    search.set_key_capture_widget(window);   // typing anywhere searches

    // ---- Undo: the last change made in this window
    const undo = new Gtk.Button({icon_name: 'edit-undo-symbolic', css_classes: ['niro-round'], valign: Gtk.Align.CENTER});
    const syncUndo = () => { const last = model.history.entries.at(-1); undo.set_sensitive(Boolean(last)); undo.set_tooltip_text(last ? `Undo: ${last.title} (Ctrl+Z)` : 'Nothing to undo'); shared.list.recount(); };
    const takeBack = entry => { try { const what = model.history.undo(entry); if (what) ctx.toast(`Put back: ${what}`); } catch (e) { ctx.toast(`Couldn't undo: ${e.message}`); } };
    undo.update_property([Gtk.AccessibleProperty.LABEL], ['Undo the last change']);
    undo.connect('clicked', () => takeBack());
    model.history.onChange = syncUndo; syncUndo();

    // the window buttons (close, minimise, maximise) sit at the left, whatever the system layout says
    const layout = {decoration_layout: 'close,minimize,maximize:', centering_policy: Adw.CenteringPolicy.STRICT};
    const header = new Adw.HeaderBar({title_widget: search, ...layout});
    const menu = new Gtk.Button({icon_name: 'open-menu-symbolic', css_classes: ['niro-round'], valign: Gtk.Align.CENTER, tooltip_text: 'All pages'});
    menu.connect('clicked', () => split.set_show_sidebar(true));
    split.bind_property('collapsed', menu, 'visible', GObject.BindingFlags.SYNC_CREATE);
    const changed = new Gtk.Box({valign: Gtk.Align.CENTER}); changed.append(shared.list.only);
    header.pack_start(menu); header.pack_end(undo); header.pack_end(changed);
    const box = new Gtk.Box({orientation: Gtk.Orientation.VERTICAL});
    const banner = new Adw.Banner({revealed: false, css_classes: ['niro-banner']});
    let onBanner = () => {};
    banner.connect('button-clicked', () => onBanner());
    [banner, lineClamp, content].forEach(w => box.append(w));   // in the page, not a top bar: a banner that wraps would cover the first rows
    const view = new Adw.ToolbarView({content: box, css_classes: ['niro-content']}); view.add_top_bar(header);
    const side = new Adw.ToolbarView({content: new Gtk.ScrolledWindow({child: nav, hscrollbar_policy: Gtk.PolicyType.NEVER}), css_classes: ['niro-sidebar']});
    side.add_top_bar(new Adw.HeaderBar({show_title: false, ...layout}));
    split.set_sidebar(side); split.set_content(view);
    overlay.set_child(split);
    window.set_content(overlay);
    const narrow = Adw.Breakpoint.new(Adw.BreakpointCondition.parse('max-width: 780px'));
    narrow.add_setter(split, 'collapsed', true);
    window.add_breakpoint(narrow);
    // a newer Niro Control: one press installs it. Only when nothing else needs the banner
    let offering = false;
    const offerUpdate = () => {
        const version = shared.updates.waiting();
        if (offering || !banner.get_revealed()) {
            offering = Boolean(version);
            if (version) { banner.set_title(GLib.markup_escape_text(`Niro Control ${version} is out`, -1)); banner.set_button_label('Update'); onBanner = () => { banner.set_revealed(false); shared.updates.install(); }; }
            banner.set_revealed(offering);
        }
    };
    if (!GLib.getenv('NIRO_NOBANNER')) shared.updates.subscribe(offerUpdate);
    // what needs attention is asked over D-Bus: after the window is there
    if (!GLib.getenv('NIRO_NOBANNER')) GLib.idle_add(GLib.PRIORITY_LOW, () => {
        const bad = worst(homeData(model, stale).health);
        if (!bad) { offerUpdate(); return GLib.SOURCE_REMOVE; }
        banner.set_title(GLib.markup_escape_text(bad.text, -1)); banner.set_button_label(bad.action.label);
        onBanner = () => { banner.set_revealed(false); if (bad.action.kind === 'recover') shared.profiles.recover(); else if (bad.action.kind === 'logout') ctx.logout(); else select(bad.action.page); };
        banner.set_revealed(true);
        return GLib.SOURCE_REMOVE;
    });

    // keyboard: Ctrl+F searches, Ctrl+1…5 open a part, Ctrl+Z takes the last change back, Esc goes back
    const keys = new Gtk.ShortcutController({scope: Gtk.ShortcutScope.GLOBAL});
    const key = (trigger, act) => keys.add_shortcut(new Gtk.Shortcut({trigger: Gtk.ShortcutTrigger.parse_string(trigger), action: Gtk.CallbackAction.new(act)}));
    key('<Control>f', () => { search.grab_focus(); return true; });
    PARTS.forEach((p, i) => key(`<Control>${i + 1}`, () => { select(p.id); return true; }));
    window.add_controller(keys);
    const quiet = new Gtk.ShortcutController();   // (not global: a text field keeps its own Ctrl+Z, and a dialog or a recorder its Esc)
    quiet.add_shortcut(new Gtk.Shortcut({trigger: Gtk.ShortcutTrigger.parse_string('<Control>z'), action: Gtk.CallbackAction.new(() => { takeBack(); return true; })}));
    quiet.add_shortcut(new Gtk.Shortcut({trigger: Gtk.ShortcutTrigger.parse_string('Escape'), action: Gtk.CallbackAction.new(() => { if (at.menu && !at.changed && !search.get_text()) return false; goBack(); return true; })}));
    window.add_controller(quiet);
    model.setMode(model.mode, false);
    render();

    const scheme = GLib.getenv('NIRO_SCHEME'); // light / dark: to look at the other appearance
    if (scheme) Adw.StyleManager.get_default().set_color_scheme(scheme === 'light' ? Adw.ColorScheme.FORCE_LIGHT : Adw.ColorScheme.FORCE_DARK);
    select(GLib.getenv('NIRO_PAGE') ?? 'home', GLib.getenv('NIRO_SEARCH') ?? '');
    return {window, model, search, select, shared, undo, split, where: () => at, ensureAll: () => { shared.list.ensureAll(); shared.compat.ensure(); }};
}
