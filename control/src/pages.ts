// @ts-nocheck: GTK / libadwaita are untyped here
// The model behind the pages: bindings, undo, dependencies, shortcut conflicts, and the row of each setting.
import Adw from 'gi://Adw?version=1';
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import Gtk from 'gi://Gtk?version=4.0';

import {CATALOG} from './catalog.js';
import {
    askFirst, colorPicker, managedRow, settingsRow, settingsSection, settingsSelect, settingsSlider, settingsStepper, settingsSwitch, settingsText, shortcutRecorder,
    resetControl, titleOf, tonePicker,
} from './components.js';
import type {Context} from './components.js';
import {colorAdvice} from './appearanceLogic.js';
import {brief, dependencyBlocks, dependencyMet, History, valueText} from './logic.js';
import {ProfileEngine} from './profiles.js';
import {bindingFor, Stores} from './store.js';
import type {Item} from './types.js';

export const TONES = [['Ember', '#E8472B', '#1C1C1E'], ['Ocean', '#0A84FF', '#10161F'], ['Mint', '#30D158', '#101A14'],
    ['Violet', '#5E5CE6', '#171527'], ['Amber', '#FF9F0A', '#1C1810'], ['Mono', '#8E8E93', '#1C1C1E']];
export const lookPickers: Record<string, any> = {};   // the accent's picker in the list (a test drives it)
const SYSTEM_SHORTCUT_SCHEMAS = ['org.gnome.desktop.wm.keybindings', 'org.gnome.shell.keybindings', 'org.gnome.mutter.keybindings',
    'org.gnome.settings-daemon.plugins.media-keys'];

export class Model {
    constructor(ctx: Context) {
        this.ctx = ctx;
        this.stores = new Stores();
        this.engine = new ProfileEngine(this.stores);
        this.cache = new Map();
        this.rows = new Map();     // item id -> the rows showing it (to grey them out when a dependency is off)
        this.byId = new Map(CATALOG.map(i => [i.id, i]));
        this.advancedWidgets = []; // what only Advanced shows: hex fields, whole-window fade, raw data. Never a setting
        this.history = new History();
        this.mode = this.readMode();
        this.system = this.readSystemShortcuts();
    }

    // ---- Simple / Advanced: how much of the workings is shown. Every setting is there in both, and no value moves.
    get modePath() { return `${this.engine.root}/ui.json`; }

    readMode(): 'simple' | 'advanced' {
        try { return JSON.parse(new TextDecoder().decode(GLib.file_get_contents(this.modePath)[1])).mode === 'advanced' ? 'advanced' : 'simple'; } catch (_e) { return 'simple'; }
    }

    setMode(mode: 'simple' | 'advanced', save = true) {
        this.mode = mode;
        const advanced = mode === 'advanced';
        this.advancedWidgets.forEach(w => w.set_visible(advanced));
        for (const [id, rows] of this.rows) rows.forEach(row => this.applyDependency(this.item(id), row));
        if (save) {
            try {
                GLib.mkdir_with_parents(this.engine.root, 0o755);
                GLib.file_set_contents(this.modePath, JSON.stringify({mode}));
            } catch (_e) { /* the choice is not kept */ }
        }
        this.onMode?.(mode);
    }

    item(id: string): Item {
        return this.byId.get(id);
    }

    /** The contrast gate of the accent and the tint (an accent that cannot be seen on the tint is warned about, never changed). */
    colorGate(item: Item) {
        if (item.id === 'niro.accent') return {own: true, advise: (v: string) => colorAdvice(v, String(this.read('niro.tint') ?? ''))};
        if (item.id === 'niro.tint') return {own: false, advise: (v: string) => colorAdvice(String(this.read('niro.accent') ?? ''), v)};
        return {};
    }

    /** Where an item's value lives: a managed one reads the Look item that owns it. What is written through it can be undone. */
    binding(item: Item) {
        const owner = item.managed ? this.item(item.managed) : item;
        if (!this.cache.has(owner.id)) {
            const b = bindingFor(owner, this.stores);
            this.cache.set(owner.id, Array.isArray(b) ? b.map(x => this.undoable(x, titleOf(owner))) : b && this.undoable(b, titleOf(owner)));
        }
        return this.cache.get(owner.id);
    }

    undoable(b, title: string) {
        return Object.assign(Object.create(b), {write: v => this.history.record(b, title, () => b.write(v)), reset: () => this.history.record(b, title, () => b.reset())});
    }

    /** Whether a setting is not as it comes. */
    changed(item: Item) {
        const b = this.binding(item);
        return !item.managed && Boolean(b) && !(Array.isArray(b) ? b.every(x => x.isDefault()) : b.isDefault());
    }

    /** The live value of a setting by id: what the previews and the dependency checks use. */
    read = (id: string) => {
        const item = this.item(id);
        const b = item && this.binding(item);
        if (!b) return undefined;
        try {
            return Array.isArray(b) ? b.map(x => x.read()) : b.read();
        } catch (_e) {
            return undefined;
        }
    };

    available(item: Item) {
        return Boolean(this.binding(item));
    }

    // ---- Shortcut conflicts
    readSystemShortcuts() {
        const out = [];
        const source = Gio.SettingsSchemaSource.get_default();
        for (const id of SYSTEM_SHORTCUT_SCHEMAS) {
            const schema = source?.lookup(id, true);
            if (!schema) continue;
            const settings = new Gio.Settings({settings_schema: schema});
            for (const key of schema.list_keys()) {
                if (schema.get_key(key).get_value_type().dup_string() !== 'as') continue;
                for (const accel of settings.get_strv(key))
                    if (/[<]|^F\d|^XF86/.test(accel)) out.push({owner: `GNOME › ${key}`, accel});
            }
        }
        return out;
    }

    takenShortcuts(except: any[]) {
        const taken = [...this.system];
        for (const item of CATALOG.filter(i => i.kind === 'shortcut' || i.kind === 'shortcuts')) {
            const b = this.binding(item);
            if (!b) continue;
            (Array.isArray(b) ? b : [b]).forEach((one, n) => {
                if (except.includes(one)) return;
                const owner = `${item.menu} › ${item.title}${Array.isArray(b) ? ` ${n + 1}` : ''}`;
                for (const accel of one.read()) taken.push({owner, accel, binding: one});
            });
        }
        return taken;
    }

    // ---- Dependencies
    track(item: Item, row) {
        row._sub = row.get_subtitle();
        row._tip = row.get_tooltip_text();
        if (!this.rows.has(item.id)) this.rows.set(item.id, []);
        this.rows.get(item.id).push(row);
        const dep = item.depends && this.item(item.depends.id), b = dep && this.binding(dep);
        if (b && !Array.isArray(b)) {
            const {op, value} = item.depends, choice = dep.options?.find(o => String(o.value) === value);
            const to = {on: true, off: false, eq: choice?.value ?? value}[op];
            if (to !== undefined) {   // the way out stands in the row itself
                row._fix = new Gtk.Button({label: {on: 'Turn on', off: 'Turn off'}[op] ?? `Use ${choice?.label ?? value}`, valign: Gtk.Align.CENTER});
                row._fix.update_property([Gtk.AccessibleProperty.LABEL], [`${row._fix.get_label()}: ${titleOf(dep)}`]);
                row._dep = dep.id;
                row._fix.connect('clicked', () => b.write(to));
                row.add_suffix(row._fix);
                if (row._control) { row.remove(row._control); row.add_suffix(row._control); }   // (the control keeps the last place)
            }
            b.subscribe(() => this.applyDependency(item, row));
        }
        this.applyDependency(item, row);
    }

    /** What a row says and allows right now: its explanation, or what it waits for; and its key in Advanced. */
    applyDependency(item: Item, row) {
        const met = dependencyMet(item, this.read), blocked = dependencyBlocks(item, this.read);
        const dep = item.depends && this.item(item.depends.id);
        const why = dep && !met ? `${item.depends.unverified ? 'Probably needs' : 'Needs'} “${titleOf(dep)}”${{on: '', off: ' off', eq: ` on ${dep.options?.find(o => String(o.value) === item.depends.value)?.label ?? item.depends.value}`, ne: ` not on ${item.depends.value}`}[item.depends.op]}` : '';
        if (row._control) row._control.set_sensitive(!blocked);
        else row.set_enable_expansion?.(!blocked);
        // of the rows in a card that wait for the same switch, the first one carries the button
        let first = blocked;
        for (let r = row.get_prev_sibling(); first && r; r = r.get_prev_sibling()) if (r._dep === item.depends.id && r.get_visible()) first = false;
        row._fix?.set_visible(first);
        if (!row._short) row.set_subtitle((why && blocked ? why : row._sub) + (this.mode === 'advanced' ? `\n<span font_family="monospace" size="small">${item.id}</span>` : ''));
        row.set_tooltip_text(why || row._tip);
    }

    // ---- Rows
    /** `short`: the first page's row, one line and no reset. */
    row(item: Item, short = false) {
        const ctx = this.ctx, b = this.binding(item);
        if (!b) {
            const gone = new Adw.ActionRow({name: item.id, title: GLib.markup_escape_text(titleOf(item), -1), subtitle: 'Not available: its extension is not installed'});
            gone.set_sensitive(false);
            return gone;
        }
        let row;
        if (item.managed) {
            row = managedRow(item, this.managedText(item), ctx);
            b.subscribe(() => this.refreshManaged(row, item));
        } else if (item.kind === 'shortcuts') {
            row = new Adw.ExpanderRow({title: GLib.markup_escape_text(item.title, -1), subtitle: GLib.markup_escape_text(brief(item.help), -1)});
            row.set_name(item.id);
            b.forEach((one, i) => {
                const sub = new Adw.ActionRow({title: `${item.title.replace(/ \d+ to \d+/, '')} ${i + 1}`});
                sub.add_suffix(resetControl(one, ctx, `Focus app ${i + 1}`));
                sub.add_suffix(shortcutRecorder(`Focus app ${i + 1}`, one, ctx, [one]).widget);
                row.add_row(sub);
            });
        } else if (item.kind === 'dict') {
            row = new Adw.ExpanderRow({title: GLib.markup_escape_text(item.title, -1), subtitle: GLib.markup_escape_text(brief(item.help), -1)});
            row.set_name(item.id);
            const names = {horizontalOffset: 'Horizontal offset', verticalOffset: 'Vertical offset', blurOffset: 'Blur', spreadRadius: 'Spread', opacity: 'Opacity'};
            ['Focused', 'Unfocused'].forEach((which, n) => {
                item.fields.forEach(f => {
                    const field = {id: `${item.id}.${which}.${f}`, title: `${which} window: ${names[f].toLowerCase()}`, kind: 'stepper', min: f === 'opacity' ? 0 : -200,
                        max: f === 'opacity' ? 100 : 200, step: 1, digits: 0, unit: f === 'opacity' ? '%' : 'px', help: '', detail: ''};
                    const sub = {read: () => b[n].read()[f], write: v => b[n].write({...b[n].read(), [f]: v}), reset: () => b[n].reset(),
                        isDefault: () => b[n].isDefault(), subscribe: cb => b[n].subscribe(cb)};
                    const control = settingsStepper(field, sub, ctx);
                    const r = settingsRow(field, control, null, ctx);
                    row.add_row(r);
                });
            });
            const reset = new Gtk.Button({label: 'Reset', valign: Gtk.Align.CENTER});
            reset.connect('clicked', () => this.history.together(titleOf(item), () => b.forEach(x => x.reset())));
            row.add_suffix(reset);
        } else {
            let control;
            if (item.id === 'niro.theme-schedule') control = this.lightOrDark(item, b);
            else if (item.id === 'niro.accent') control = this.tones(item, b, short);
            else switch (item.kind) {
            case 'switch': control = settingsSwitch(item, b, ctx); break;
            case 'slider': control = settingsSlider(item, b, ctx); break;
            case 'stepper': control = settingsStepper(item, b, ctx); break;
            case 'select': control = settingsSelect(item, b, ctx); break;
            case 'color': control = this.color(item, b); break;
            case 'shortcut': control = shortcutRecorder(item.title, b, ctx); control.type.set_visible(!short); break;
            case 'list': control = settingsText(item, b, ctx, true); break;
            default: control = settingsText(item, b, ctx); break;
            }
            row = settingsRow(item, control, b, ctx, short);
            row._short = short;
        }
        this.track(item, row);
        return row;
    }

    /** A colour with its field for the hex value (Advanced only). */
    color(item: Item, b) {
        const picker = colorPicker(item, b, this.ctx, true, this.colorGate(item));
        this.advancedWidgets.push(picker.entry); picker.entry.set_visible(this.mode === 'advanced');
        return picker;
    }

    tones(item: Item, b, short: boolean) {
        const tint = this.binding(this.item('niro.tint')), own = short ? colorPicker(item, b, this.ctx, false, this.colorGate(item)) : this.color(item, b);
        if (!short) lookPickers[item.id] = own;
        return tonePicker(item, TONES, () => b.read(), (accent, t) => this.history.together(titleOf(item), () => { b.write(accent); tint.write(t); }), own.widget, b);
    }

    /** GNOME's own light or dark, or the two times of the schedule: three answers to one question, kept in two settings. */
    lightOrDark(item: Item, schedule) {
        const source = Gio.SettingsSchemaSource.get_default();
        if (!source?.lookup('org.gnome.desktop.interface', true)) return settingsSwitch(item, schedule, this.ctx);
        const gnome = this.interface ??= new Gio.Settings({schema_id: 'org.gnome.desktop.interface'});
        const scheme = this.undoable({read: () => gnome.get_string('color-scheme'), write: v => gnome.set_string('color-scheme', v), reset: () => gnome.reset('color-scheme'),
            isDefault: () => gnome.get_user_value('color-scheme') === null}, titleOf(item));
        const both = {read: () => schedule.read() ? 'clock' : scheme.read() === 'prefer-dark' ? 'dark' : 'light',
            write: v => this.history.together(titleOf(item), () => { schedule.write(v === 'clock'); if (v !== 'clock') scheme.write(v === 'dark' ? 'prefer-dark' : 'default'); }),
            subscribe: cb => { schedule.subscribe(cb); gnome.connect('changed::color-scheme', cb); }};
        return settingsSelect({...item, title: titleOf(item), options: [{value: 'light', label: 'Light'}, {value: 'dark', label: 'Dark'}, {value: 'clock', label: 'By the clock'}]}, both, this.ctx);
    }

    valueText(item: Item) {
        const v = this.read(item.id);
        if (v === undefined) return '';
        return valueText(item, v);
    }

    /** What a managed setting shows in place of a control. */
    managedText(item: Item) {
        return item.id === 'dock.custom-css' ? 'Follows the accent' : this.valueText(this.item(item.managed));
    }

    refreshManaged(row, item: Item) {
        row._value.set_label(this.managedText(item));
    }

    /** Some settings as a group on a tool's page (Tiling has its own). */
    section(title: string, items: Item[], description = '') {
        const group = settingsSection(title, description, () => this.confirmReset(title, items));
        const rows = items.map(i => this.row(i));
        rows.forEach(r => group.add(r));
        rows.forEach((r, n) => this.applyDependency(items[n], r));
        return group;
    }

    confirmReset(title: string, items: Item[]) {
        askFirst(this.ctx, `Reset "${title}"?`, 'Every setting in this group goes back to its default. Settings that Look controls are left alone.', 'Reset', () => {
            this.history.together(title, () => {
                for (const item of items.filter(i => !i.managed)) {
                    const b = this.binding(item);
                    try {
                        (Array.isArray(b) ? b : [b]).forEach(x => x?.reset());
                    } catch (e) {
                        this.ctx.toast(`Couldn't reset "${item.title}": ${e.message}`);
                    }
                }
            });
        });
    }
}

export const scrolled = child => new Gtk.ScrolledWindow({child, hscrollbar_policy: Gtk.PolicyType.NEVER, vexpand: true});
export const page = (...children) => {
    const box = new Gtk.Box({orientation: Gtk.Orientation.VERTICAL, spacing: 18, margin_top: 4, margin_bottom: 16, margin_start: 16, margin_end: 16});
    children.forEach(c => box.append(c));
    return scrolled(new Adw.Clamp({child: box, maximum_size: 760, tightening_threshold: 760}));
};

/** Under the accent: that it cannot be read on the panel's surface, with the ratio and a colour that can. It only tells; nothing is changed for the person. */
export function contrastNote(model: Model) {
    const accent = model.binding(model.item('niro.accent')), tint = model.binding(model.item('niro.tint'));
    const adviceNow = () => colorAdvice(String(accent.read() ?? ''), String(tint.read() ?? ''));
    const row = new Adw.ActionRow({title_lines: 0, subtitle_lines: 0}); row.set_name('look-contrast-note');
    const use = new Gtk.Button({label: 'Use suggestion', valign: Gtk.Align.CENTER}); use.set_name('look-contrast-use');
    use.connect('clicked', () => { const a = adviceNow(); if (a) accent.write(a.suggestion); });
    row.add_suffix(use);
    const show = () => {
        const a = adviceNow();
        row.set_visible(a !== null);
        if (!a) return;
        row.set_title(a.level === 'unreadable' ? 'The accent is hard to see on this surface' : 'The accent is a little weak for text on this surface');
        row.set_subtitle(GLib.markup_escape_text(a.text, -1));
        // under 3:1 it is an error colour; 3 to 4.5 is a calm note (fine for shapes, which is how the accent is mostly used; two shipped tones sit there)
        a.level === 'unreadable' ? row.add_css_class('error') : row.remove_css_class('error');
    };
    show(); accent.subscribe(show); tint.subscribe(show);
    return row;
}
