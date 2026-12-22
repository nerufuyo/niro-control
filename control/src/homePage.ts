// @ts-nocheck: GTK / libadwaita are untyped here
// Home, the first page (the desktop in small and the settings used most), About (health, parts, detail), and what both know of the desktop
// right now: the active profile, how far the settings are from their defaults, and anything that needs attention.
import Adw from 'gi://Adw?version=1';
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import Gtk from 'gi://Gtk?version=4.0';

import {CATALOG} from './catalog.js';
import {settingsSelect} from './components.js';
import {Desk} from './desk.js';
import {assess, summary} from './health.js';
import {MOST_USED, PARTS as DESKTOP, TOOLS} from './pageMap.js';
import {page} from './pages.js';
import {validateDependencies} from './profileLogic.js';
import {EXTENSION_DIRS} from './store.js';

const POSITIONS = ['Bottom', 'Left', 'Right', 'Top'];
const plural = (n: number, word: string) => `${n} ${word}${n === 1 ? '' : 's'}`;
const PARTS = [['Island', 'island@niro.local'], ['Dock', 'dock@niro.local'], ['Search', 'search@niro.local'], ['Window blur', 'blur@niro.local'],
    ['Rounded corners', 'corners@niro.local'], ['Emoji', 'emoji@niro.local'], ['Emulator', 'emulator@niro.local'], ['Tile', 'tile@niro.local']];

/** Whether a name has an owner on the session bus (the island's programs are separate from its extension). */
export function busNameOwned(name: string): boolean {
    try {
        const reply = Gio.DBus.session.call_sync('org.freedesktop.DBus', '/org/freedesktop/DBus', 'org.freedesktop.DBus', 'NameHasOwner',
            new GLib.Variant('(s)', [name]), null, Gio.DBusCallFlags.NONE, 800, null);
        return reply.deepUnpack()[0];
    } catch (_e) {
        return false;
    }
}

/** GNOME Shell's state of each extension (ExtensionState), or null when it could not be asked. */
export function extensionStates(): Map<string, number> | null {
    try {
        const reply = Gio.DBus.session.call_sync('org.gnome.Shell.Extensions', '/org/gnome/Shell/Extensions', 'org.gnome.Shell.Extensions', 'ListExtensions',
            null, null, Gio.DBusCallFlags.NONE, 800, null);
        const all = reply.recursiveUnpack()[0];
        return new Map(Object.entries(all).map(([uuid, info]) => [uuid, Number(info.state)]));
    } catch (_e) {
        return null;
    }
}

const installed = (uuid: string) => EXTENSION_DIRS.some(dir => GLib.file_test(`${dir}/${uuid}`, GLib.FileTest.IS_DIR));

/** A program on PATH, or the Flatpak of the same app. */
function hasProgram(name: string, flatpak?: string): boolean {
    if (GLib.find_program_in_path(name)) return true;
    return Boolean(flatpak) && [`/var/lib/flatpak/app/${flatpak}`, `${GLib.get_home_dir()}/.local/share/flatpak/app/${flatpak}`].some(p => GLib.file_test(p, GLib.FileTest.EXISTS));
}

/** Looks at the first GPU's driver, the Vulkan ICDs and the gaming tools; nothing is run. */
function gamingFact() {
    let driver: string | null = null;
    for (let i = 0; i < 4 && !driver; i++) {
        try { driver = GLib.path_get_basename(GLib.file_read_link(`/sys/class/drm/card${i}/device/driver`)); } catch (_e) { /* no such card */ }
    }
    let vulkan = false;
    for (const dir of ['/usr/share/vulkan/icd.d', '/etc/vulkan/icd.d']) {
        try {
            const d = Gio.File.new_for_path(dir).enumerate_children('standard::name', Gio.FileQueryInfoFlags.NONE, null);
            vulkan = vulkan || d.next_file(null) !== null;
        } catch (_e) { /* no such directory */ }
    }
    return {driver, vulkan, steam: hasProgram('steam', 'com.valvesoftware.Steam'), gamemode: hasProgram('gamemoded'), mangohud: hasProgram('mangohud', 'org.freedesktop.Platform.VulkanLayer.MangoHud')};
}

/** The kernel in use, the kernels installed and the free space at home; nothing is run. */
function stabilityFact() {
    let running: string | null = null, installed: string[] | null = null, homeFree: number | null = null;
    try { running = new TextDecoder().decode(GLib.file_get_contents('/proc/sys/kernel/osrelease')[1]).trim() || null; } catch (_e) { /* unreadable */ }
    try {
        const names: string[] = [];
        const dir = Gio.File.new_for_path('/usr/lib/modules').enumerate_children('standard::name', Gio.FileQueryInfoFlags.NONE, null);
        for (let i = dir.next_file(null); i; i = dir.next_file(null)) names.push(i.get_name());
        installed = names;
    } catch (_e) { /* no such directory */ }
    try { homeFree = Gio.File.new_for_path(GLib.get_home_dir()).query_filesystem_info('filesystem::free', null).get_attribute_uint64('filesystem::free'); } catch (_e) { /* unreadable */ }
    return {running, installed, homeFree};
}

export function homeData(model, staleParts: string[]) {
    const read = model.read;
    const engine = model.engine;
    const profiles = engine.list();
    const activeId = engine.active();
    const active = profiles.find(p => p.id === activeId) ?? null;
    const changes = active ? engine.modifications() : [];
    let differing = 0, total = 0;
    for (const item of engine.items) {
        const b = model.binding(item);
        if (!b) continue;
        total++;
        try { if (!(Array.isArray(b) ? b.every(x => x.isDefault()) : b.isDefault())) differing++; } catch (_e) { /* not counted */ }
    }
    const notices = [];
    if (staleParts.length) notices.push({kind: 'logout', text: `A newer ${staleParts.join(', ')} is installed. Log out and in to load it.`});
    for (const [name, uuid] of PARTS) if (!installed(uuid)) notices.push({kind: 'missing', text: `${name} is not installed.`});
    const daemon = busNameOwned('org.niro.island.Daemon');
    if (installed('island@niro.local') && !daemon) notices.push({kind: 'daemon', text: "The island's background service is not running: music, calls and the assistant need it."});
    const broken = engine.interrupted();
    if (broken) notices.push({kind: 'interrupted', text: `"${broken.label}" did not finish. Restore the backup made before it.`});
    if (!engine.backups().length) notices.push({kind: 'info', text: 'No backup yet. One is made before every profile is applied.'});
    const states = extensionStates();
    const health = assess({
        extensions: PARTS.map(([name, uuid]) => ({name, uuid, installed: installed(uuid), state: states ? (states.get(uuid) ?? null) : null})),
        daemon: installed('island@niro.local') ? daemon : null, islandInstalled: installed('island@niro.local'),
        profile: {id: activeId, name: active?.name ?? null, missing: Boolean(activeId && !active), modified: changes.length},
        interrupted: broken ? {label: broken.label} : null, stale: staleParts,
        unreachableSettings: engine.items.filter(i => !model.binding(i)).length, configProblems: validateDependencies(CATALOG),
        gaming: gamingFact(),
        stability: stabilityFact(),
    });
    return {
        health,
        profile: {name: active?.name ?? null, modified: changes.length, id: activeId, missing: Boolean(activeId && !active)},
        look: {accent: read('niro.accent'), tint: read('niro.tint'), opacity: read('niro.opacity'), blur: read('niro.blur'), strength: read('niro.blur-strength')},
        island: {shape: read('island.island-shape'), opens: read('island.open-on'), autoHide: read('island.auto-hide'), daemon, installed: installed('island@niro.local')},
        dock: {position: POSITIONS[read('dock.dock-position')] ?? '?', size: read('dock.icon-size'), magnification: read('dock.magnification-enabled'),
            autoHide: read('dock.auto-hide'), installed: installed('dock@niro.local')},
        config: {differing, total},
        notices,
        advanced: {
            parts: PARTS.map(([name, uuid]) => ({name, uuid, installed: installed(uuid)})),
            paths: {config: engine.root, builtin: engine.builtinDir},
            backups: engine.backups().length, profiles: profiles.length,
        },
    };
}

/** The one thing worth a banner over the page: a change that did not finish, a log out that is due, a part that does not run. */
export function worst(health) {
    const row = ['recovery', 'restart', 'extensions', 'service'].map(id => health.find(h => h.id === id)).find(h => h && (h.state === 'attention' || h.state === 'recovery'));
    return row ? {text: row.id === 'recovery' || row.id === 'restart' ? `${row.detail}.`.replace(/\.\.$/, '.') : `${row.title}: ${row.detail}`, action: row.action ?? {kind: 'go', page: 'about', label: 'Details'}} : null;
}

/** The first page: the desktop in small, and the four settings used most of the part that is chosen in it. */
export function homePage(model, ctx) {
    const root = new Gtk.Box({orientation: Gtk.Orientation.VERTICAL, spacing: 12, margin_top: 12, margin_bottom: 16, margin_start: 16, margin_end: 16, valign: Gtk.Align.START});
    const name = new Gtk.Label({xalign: 0, hexpand: true, css_classes: ['niro-title'], accessible_role: Gtk.AccessibleRole.HEADING});
    const all = new Gtk.Button();
    all.set_name('all-settings');
    const rows = new Gtk.Stack({transition_type: Gtk.StackTransitionType.CROSSFADE, transition_duration: ctx.motion?.() === false ? 0 : 160});
    for (const {menu} of DESKTOP) {
        const list = new Gtk.ListBox({selection_mode: Gtk.SelectionMode.NONE, css_classes: ['boxed-list', 'niro-short']});
        list.update_property([Gtk.AccessibleProperty.LABEL], [`${menu}: the settings used most`]);
        CATALOG.filter(i => i.menu === menu && i.group === MOST_USED).forEach(i => list.append(model.row(i, true)));
        rows.add_named(list, menu);
    }
    let part = null;
    const chosen = menu => {
        part = menu;
        name.set_label(menu);
        all.set_label(`All ${CATALOG.filter(i => i.menu === menu).length} settings`);
        all.update_property([Gtk.AccessibleProperty.LABEL], [`All ${CATALOG.filter(i => i.menu === menu).length} settings of ${menu}`]);
        rows.set_visible_child_name(menu);
    };
    const desk = new Desk(model, chosen);
    all.connect('clicked', () => ctx.list(part));
    const head = new Gtk.Box({spacing: 8}); head.append(name); head.append(all);
    // the pages that belong to no part, one button each and all of the same width
    const foot = new Gtk.Box({spacing: 6, homogeneous: true, css_classes: ['niro-foot']});
    for (const t of TOOLS.filter(x => !x.menu)) {
        const b = new Gtk.Button({label: t.label, tooltip_text: t.sub});
        b.set_name(`open-${t.id}`);
        b.connect('clicked', () => ctx.go(t.id));
        foot.append(b);
    }
    [desk, head, rows, foot].forEach(w => root.append(w));
    desk.choose('Dock');
    return {widget: new Adw.Clamp({child: root, maximum_size: 760, tightening_threshold: 760}), desk, choose: menu => desk.choose(menu), part: () => part, focus: () => desk.buttons.get(part).grab_focus()};
}

/** About: the version, how much detail the panel shows, what needs attention and the parts that are installed. Built when it is first opened. */
export function aboutPage(model, ctx, profilesApi) {
    const body = new Gtk.Box({orientation: Gtk.Orientation.VERTICAL, spacing: 18});
    const widget = page(body);
    let version = 'development build';
    try { version = new TextDecoder().decode(GLib.file_get_contents('/usr/share/niro-control/VERSION')[1]).trim(); } catch (_e) { /* not installed */ }
    const add = (g, title, subtitle, suffix) => { const r = new Adw.ActionRow({title, subtitle: GLib.markup_escape_text(subtitle, -1), subtitle_lines: 2}); if (suffix) r.add_suffix(suffix); g.add(r); return r; };
    const button = (label, act, css = []) => { const b = new Gtk.Button({label, valign: Gtk.Align.CENTER, css_classes: css}); b.connect('clicked', act); return b; };
    let modeShown = () => {};
    const mode = settingsSelect({title: 'Detail', options: [{value: 'simple', label: 'Simple'}, {value: 'advanced', label: 'Advanced'}]},
        {read: () => model.mode, write: v => model.setMode(v), subscribe: fn => (modeShown = fn)}, ctx).widget;

    function render() {
        for (let c = body.get_first_child(); c; c = body.get_first_child()) body.remove(c);
        const d = homeData(model, ctx.stale ?? []);
        const top = new Adw.PreferencesGroup();
        const about = add(top, 'Niro Control', `Version ${version}`, button('Log out', () => ctx.logout()));
        const logo = new Gtk.Image({icon_name: 'org.niro.Control', pixel_size: 40});
        logo.update_property([Gtk.AccessibleProperty.LABEL], ['Niro Control']);
        about.add_prefix(logo);
        about.set_tooltip_text('The shell loads new versions of Island, Dock and Search when you log in again');
        mode.get_parent()?.remove(mode);
        add(top, 'Detail', 'Advanced adds keys, exact values and diagnostics. Every setting is there in both', mode);
        add(top, d.config.differing ? `${plural(d.config.differing, 'setting')} changed` : 'Nothing is changed', d.config.differing ? 'Not as they came' : 'Every setting is as it came',
            d.config.differing ? button('Show them', () => ctx.list(null, '', true)) : null);
        body.append(top);

        // one row per thing that can go wrong, with the way to fix it
        const hg = new Adw.PreferencesGroup({title: 'Health', description: summary(d.health)});
        const ICON = {healthy: 'object-select-symbolic', attention: 'dialog-warning-symbolic', recovery: 'dialog-error-symbolic', unavailable: 'dialog-question-symbolic'};
        const CLASS = {healthy: 'success', attention: 'warning', recovery: 'error', unavailable: 'dim-label'};
        for (const h of d.health) {
            const a = h.action, r = add(hg, h.title, h.detail, a && button(a.label, () => a.kind === 'recover' ? profilesApi.recover() : a.kind === 'logout' ? ctx.logout() : ctx.go(a.page)));
            r.set_name(`health-${h.id}`);
            const icon = new Gtk.Image({icon_name: ICON[h.state], css_classes: [CLASS[h.state]]});
            icon.update_property([Gtk.AccessibleProperty.LABEL], [h.state === 'healthy' ? 'Healthy' : h.state === 'unavailable' ? 'Unknown' : h.state === 'recovery' ? 'Recovery available' : 'Needs attention']);
            r.add_prefix(icon);
        }
        const info = d.notices.find(x => x.kind === 'info');
        if (info) add(hg, 'Backup', info.text, button('Back up now', () => { try { model.engine.backup('Manual backup'); render(); ctx.toast('Backed up the settings'); } catch (e) { ctx.toast(e.message); } }))
            .add_prefix(new Gtk.Image({icon_name: 'dialog-information-symbolic', css_classes: ['dim-label']}));
        body.append(hg);

        const parts = new Adw.PreferencesGroup({title: 'Parts'});
        for (const p of d.advanced.parts) add(parts, p.name, model.mode === 'advanced' ? p.uuid : '', new Gtk.Label({label: p.installed ? 'Installed' : 'Missing', css_classes: [p.installed ? 'dim-label' : 'error']}));
        body.append(parts);
        if (model.mode !== 'advanced') return;
        const g = new Adw.PreferencesGroup({title: 'Diagnostics'});
        for (const [k, v] of [['Profiles and backups', d.advanced.paths.config], ['Built-in profiles', d.advanced.paths.builtin], ['Backups kept', String(d.advanced.backups)], ['Profiles', String(d.advanced.profiles)]])
            add(g, k, v).set_subtitle_selectable(true);
        body.append(g);
    }

    let dirty = true, timer = 0;
    const later = () => { dirty = true; if (!widget.get_mapped() || timer) return; timer = GLib.timeout_add(GLib.PRIORITY_DEFAULT, 500, () => { timer = 0; dirty = false; render(); return GLib.SOURCE_REMOVE; }); };
    widget.connect('map', () => { if (dirty) { dirty = false; render(); } });
    model.onMode = () => { modeShown(); later(); };
    for (const s of Object.values(model.stores.by)) s?.connect('changed', later);
    return {widget, render};
}
