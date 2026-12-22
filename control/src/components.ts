// @ts-nocheck: GTK / libadwaita are untyped here
// The panel's reusable pieces: SettingsRow, SettingsSection, SettingsSwitch, SettingsSlider, SettingsStepper,
// SettingsSelect, TonePicker, ShortcutRecorder, ColorPicker, SettingsSearch, PreviewPanel, ResetControl.
import Adw from 'gi://Adw?version=1';
import Gdk from 'gi://Gdk?version=4.0';
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import Gtk from 'gi://Gtk?version=4.0';

import type {ColorAdvice} from './appearanceLogic.js';
import {brief, canonicalAccel, defaultText, findConflict, hasModifier} from './logic.js';
import type {Binding} from './store.js';
import type {Item} from './types.js';

/** What the rows need from the window around them. */
export interface Context {
    toast(message: string, retry?: () => void, label?: string): void;
    openLook(): void;
    /** The shortcuts already taken, other than `except`'s own. */
    takenShortcuts(except: Binding[]): {owner: string; accel: string; binding?: Binding}[];
    inhibitShortcuts(on: boolean): void;
    /** Several writes as one step for Undo. */
    together(title: string, act: () => void): void;
}

const guard = (ctx: Context, what: string, action: () => void) => {
    try {
        action();
    } catch (e) {
        ctx.toast(`Couldn't save "${what}": ${e.message}`, () => guard(ctx, what, action));
    }
};

// ---- What takes something away asks first
/** `go` runs once the person agrees. (`ctx.confirm(title, body, verb, go)` answers in place of the dialog: the tests do.) */
export function askFirst(ctx: any, title: string, body: string, verb: string, go: () => void) {
    if (ctx.confirm) return ctx.confirm(title, body, verb, go);
    const d = Adw.AlertDialog.new(title, body);
    d.add_response('cancel', 'Cancel'); d.add_response('go', verb); d.set_response_appearance('go', Adw.ResponseAppearance.DESTRUCTIVE);
    d.choose(ctx.window, null, (_d, r) => { if (d.choose_finish(r) === 'go') go(); });
}

// ---- ResetControl
export function resetControl(binding: Binding, ctx: Context, title: string, to = '') {
    const button = new Gtk.Button({icon_name: 'edit-undo-symbolic', valign: Gtk.Align.CENTER, css_classes: ['niro-round', 'niro-quiet'],
        tooltip_text: `Reset to ${to || 'its default'}`, visible: false});
    button.update_property([Gtk.AccessibleProperty.LABEL], [`Reset ${title} to ${to || 'its default'}`]);
    button.connect('clicked', () => guard(ctx, title, () => binding.reset()));
    const sync = () => (button.visible = !binding.isDefault());
    sync();
    binding.subscribe(sync);
    return button;
}

// ---- Controls: each takes a binding and keeps itself in step with it
function bound(binding: Binding, widgetSet: (v: any) => void) {
    const sync = () => widgetSet(binding.read());
    sync();
    binding.subscribe(sync);
}

export function settingsSwitch(item: Item, binding: Binding, ctx: Context) {
    const sw = new Gtk.Switch({valign: Gtk.Align.CENTER});
    let busy = false;
    bound(binding, v => { busy = true; sw.set_active(Boolean(v)); busy = false; });
    sw.connect('notify::active', () => !busy && guard(ctx, item.title, () => binding.write(sw.get_active())));
    return {widget: sw, activatable: sw};
}

export function settingsSlider(item: Item, binding: Binding, ctx: Context) {
    const box = new Gtk.Box({spacing: 8, valign: Gtk.Align.CENTER});
    const scale = Gtk.Scale.new_with_range(Gtk.Orientation.HORIZONTAL, item.min, item.max, item.step || 1);
    scale.set_size_request(150, -1);
    scale.set_draw_value(false);
    const text = new Gtk.Label({css_classes: ['dim-label', 'numeric'], width_chars: 5, xalign: 1});
    const show = v => text.set_label(`${Number(v).toFixed(item.digits ?? 0)}${item.unit ? ' ' + item.unit : ''}`);
    let busy = false;
    bound(binding, v => { busy = true; scale.set_value(v); show(v); busy = false; });
    scale.connect('value-changed', () => {
        if (busy) return;
        const v = item.digits ? scale.get_value() : Math.round(scale.get_value());
        show(v);
        guard(ctx, item.title, () => binding.write(v));
    });
    scale.update_property([Gtk.AccessibleProperty.LABEL], [item.title]);
    box.append(scale); box.append(text);
    return {widget: box, focus: scale};
}

/** GTK puts both buttons after the number; the minus goes before it, so that it reads  - 34 + */
function minusFirst(spin: any) {
    const text = spin.get_first_child(), minus = text.get_next_sibling();
    if (minus instanceof Gtk.Button) minus.insert_before(spin, text);
}

/** An Adw.SpinRow with the stepper of every other row. */
export function spinRow(params: any) {
    const row = new Adw.SpinRow(params);
    const find = (w: any): any => w instanceof Gtk.SpinButton ? w : [...(function* () { for (let c = w.get_first_child(); c; c = c.get_next_sibling()) yield c; })()].reduce((got, c) => got ?? find(c), null);
    const spin = find(row);
    if (spin) { minusFirst(spin); spin.set_halign(Gtk.Align.END); spin.set_valign(Gtk.Align.CENTER); }
    return row;
}

export function settingsStepper(item: Item, binding: Binding, ctx: Context) {
    const spin = new Gtk.SpinButton({adjustment: new Gtk.Adjustment({lower: item.min, upper: item.max, step_increment: item.step || 1,
        page_increment: (item.step || 1) * 10}), digits: item.digits ?? 0, width_chars: Math.min(6, String(Math.round(item.max)).length + (item.digits ? item.digits + 1 : 0)), numeric: true,
        valign: Gtk.Align.CENTER, xalign: 0.5});
    minusFirst(spin);
    let busy = false;
    bound(binding, v => { busy = true; spin.set_value(Number(v)); busy = false; });
    spin.connect('value-changed', () => !busy && guard(ctx, item.title, () => binding.write(item.digits ? spin.get_value() : Math.round(spin.get_value()))));
    spin.update_property([Gtk.AccessibleProperty.LABEL], [item.unit ? `${item.title}, in ${item.unit}` : item.title]);
    if (!item.unit || item.unit === 'px') return {widget: spin, focus: spin};
    const box = new Gtk.Box({spacing: 6, valign: Gtk.Align.CENTER});
    box.append(new Gtk.Label({label: item.unit, css_classes: ['dim-label']})); box.append(spin);
    return {widget: box, focus: spin};
}

/** The icon themes installed on this computer: the folders under the icon directories that hold an index.theme with icons in it. */
export function installedIconThemes(): {value: string; label: string}[] {
    const roots = [GLib.build_filenamev([GLib.get_home_dir(), '.icons']), GLib.build_filenamev([GLib.get_user_data_dir(), 'icons']),
        ...GLib.get_system_data_dirs().map(d => GLib.build_filenamev([d, 'icons']))];
    const found = new Map<string, string>();
    for (const root of roots) {
        let dir;
        try { dir = Gio.File.new_for_path(root).enumerate_children('standard::name', Gio.FileQueryInfoFlags.NONE, null); } catch (_e) { continue; }
        for (let info = dir.next_file(null); info; info = dir.next_file(null)) {
            const name = info.get_name();
            if (found.has(name)) continue;
            const key = new GLib.KeyFile();
            try { key.load_from_file(GLib.build_filenamev([root, name, 'index.theme']), GLib.KeyFileFlags.NONE); } catch (_e) { continue; }
            try { if (key.get_boolean('Icon Theme', 'Hidden')) continue; } catch (_e) { /* not hidden */ }
            let directories = '';
            try { directories = key.get_string('Icon Theme', 'Directories'); } catch (_e) { /* a cursor theme */ }
            if (!directories || /^cursors?$/.test(directories)) continue;
            let label = name;
            try { label = key.get_locale_string('Icon Theme', 'Name', null); } catch (_e) { /* its folder's name */ }
            found.set(name, label === name ? name : `${label} (${name})`);
        }
    }
    return [...found].sort((a, b) => a[1].localeCompare(b[1])).map(([value, label]) => ({value, label}));
}

export function settingsSelect(item: Item, binding: Binding, ctx: Context) {
    if (item.dynamic === 'icon-themes') {
        const live = installedIconThemes();
        item = {...item, options: [...(item.options ?? []), ...live]};
    }
    const labels = item.options.map(o => o.label);
    if (labels.length <= 4 && labels.join('').length <= 26 && !item.dynamic) return segments(item, binding, ctx);
    const drop = Gtk.DropDown.new_from_strings(labels);
    drop.set_valign(Gtk.Align.CENTER);
    let busy = false;
    bound(binding, v => {
        busy = true;
        const at = item.options.findIndex(o => String(o.value) === String(v));
        drop.set_selected(at < 0 ? 0 : at);
        busy = false;
    });
    drop.connect('notify::selected', () => {
        if (busy) return;
        const value = item.options[drop.get_selected()].value;
        guard(ctx, item.title, () => binding.write(value));
    });
    drop.update_property([Gtk.AccessibleProperty.LABEL], [item.title]);
    return {widget: drop, focus: drop};
}

/** A few short choices, all in sight: the chosen one is white. */
function segments(item: Item, binding: Binding, ctx: Context) {
    const box = new Gtk.Box({css_classes: ['niro-segments'], valign: Gtk.Align.CENTER, accessible_role: Gtk.AccessibleRole.RADIO_GROUP});
    box.update_property([Gtk.AccessibleProperty.LABEL], [item.title]);
    const buttons = item.options.map(o => new Gtk.ToggleButton({label: o.label}));
    let busy = false;
    buttons.forEach((b, i) => {
        if (i) b.set_group(buttons[0]);
        b.connect('toggled', () => { if (!busy && b.get_active()) guard(ctx, item.title, () => binding.write(item.options[i].value)); });
        box.append(b);
    });
    bound(binding, v => { busy = true; buttons.forEach((b, i) => b.set_active(String(item.options[i].value) === String(v))); busy = false; });
    return {widget: box, focus: buttons[0]};
}

const hexOf = rgba => '#' + [rgba.red, rgba.green, rgba.blue].map(c => Math.round(c * 255).toString(16).padStart(2, '0')).join('').toUpperCase();
const rgbaOf = hex => { const c = new Gdk.RGBA(); c.parse(hex); return c; };

/** A colour swatch that opens the colour dialog; `withHex` adds a field for the hex value. */
export interface ColorGate {
    /** Advice for a colour about to be written (never changes it); null when it reads. */
    advise?: (hex: string) => ColorAdvice | null;
    /** Asked only for an unreadable colour: 'keep' writes it as chosen, 'suggested' writes the suggestion, 'cancel' writes nothing. */
    /** false when the advice's suggestion is for ANOTHER colour (the tint's advice suggests a different accent): no one-click replace here. */
    own?: boolean;
    confirm?: (advice: ColorAdvice) => Promise<'keep' | 'suggested' | 'cancel'>;
}

function askUnreadable(ctx: Context, advice: ColorAdvice, offerSuggestion: boolean): Promise<'keep' | 'suggested' | 'cancel'> {
    return new Promise(resolve => {
        const dialog = Adw.AlertDialog.new('This colour is hard to see', `${advice.text}\n\nUse it anyway?`);
        dialog.add_response('cancel', 'Keep the current colour');
        if (offerSuggestion) dialog.add_response('suggested', `Use ${advice.suggestion}`);
        dialog.add_response('keep', 'Use it anyway');
        dialog.set_response_appearance('keep', Adw.ResponseAppearance.DESTRUCTIVE);
        dialog.set_default_response('cancel'); dialog.set_close_response('cancel');
        dialog.connect('response', (_d, response) => resolve(response === 'keep' || response === 'suggested' ? response : 'cancel'));
        dialog.present(ctx.window ?? null);
    });
}

export function colorPicker(item: Item, binding: Binding, ctx: Context, withHex = false, gate: ColorGate = {}) {
    const box = new Gtk.Box({spacing: 8, valign: Gtk.Align.CENTER});
    const button = new Gtk.ColorDialogButton({dialog: new Gtk.ColorDialog(), valign: Gtk.Align.CENTER, css_classes: ['niro-color'], tooltip_text: 'Another colour…'});
    button.get_first_child()?.get_child?.()?.set_size_request(18, 18);   // a round swatch like the tones beside it, not GTK's wide one
    button.update_property([Gtk.AccessibleProperty.LABEL], [item.title]);
    const entry = new Gtk.Entry({max_length: 9, width_chars: 9, visible: withHex, css_classes: ['monospace']});
    let busy = false;
    bound(binding, v => { busy = true; button.set_rgba(rgbaOf(v)); entry.set_text(String(v).toUpperCase()); busy = false; });
    // Every way in (dialog, hex field, a test) goes through here: a colour that cannot be seen asks first; the rest is written, with the note
    // shown by the page. Nothing is ever changed without the user's say.
    const commit = async (hex: string) => {
        const advice = gate.advise?.(hex) ?? null;
        if (advice?.level === 'unreadable') {
            const answer = await (gate.confirm ?? (a => askUnreadable(ctx, a, gate.own !== false)))(advice);
            if (answer === 'cancel') { busy = true; button.set_rgba(rgbaOf(binding.read())); entry.set_text(String(binding.read()).toUpperCase()); busy = false; return 'cancel'; }
            if (answer === 'suggested' && gate.own !== false) hex = advice.suggestion;
            guard(ctx, item.title, () => binding.write(hex));
            return answer;
        }
        guard(ctx, item.title, () => binding.write(hex));
        return 'written';
    };
    button.connect('notify::rgba', () => {
        if (busy) return;
        void commit(hexOf(button.get_rgba()));
    });
    const applyHex = () => {
        const text = entry.get_text().trim();
        const c = new Gdk.RGBA();
        if (!/^#[0-9a-fA-F]{6}$/.test(text) || !c.parse(text)) {
            ctx.toast(`"${text}" isn't a colour: write it as #RRGGBB`);
            entry.set_text(binding.read());
            return;
        }
        void commit(text.toUpperCase());
    };
    entry.connect('activate', applyHex);
    box.append(button); if (withHex) box.append(entry);
    return {widget: box, focus: button, commit, entry};
}

/** The tones as dots (an accent with the tint that goes with it), then the way to a colour of one's own. */
export function tonePicker(item: Item, tones: string[][], current: () => string, use: (accent: string, tint: string) => void, own: any, binding: Binding) {
    const box = new Gtk.Box({valign: Gtk.Align.CENTER, spacing: 4, accessible_role: Gtk.AccessibleRole.RADIO_GROUP});
    box.update_property([Gtk.AccessibleProperty.LABEL], [item.title]);
    const dots = tones.map(([name, accent, tint]) => {
        const dot = new Gtk.DrawingArea({content_width: 26, content_height: 26});
        const button = new Gtk.ToggleButton({child: dot, css_classes: ['niro-dot'], tooltip_text: `${name}: its accent and its tint`});
        button.update_property([Gtk.AccessibleProperty.LABEL], [`The ${name} tone`]);
        dot.set_draw_func((_a, cr, w, h) => {
            Gdk.cairo_set_source_rgba(cr, rgbaOf(accent)); cr.arc(w / 2, h / 2, 9, 0, 6.3); cr.fill();
            if (button.get_active()) { Gdk.cairo_set_source_rgba(cr, button.get_color()); cr.setLineWidth(2); cr.arc(w / 2, h / 2, 12, 0, 6.3); cr.stroke(); }
            cr.$dispose?.();
        });
        button.connect('clicked', () => { use(accent, tint); show(); });
        box.append(button);
        return {button, dot, accent};
    });
    const show = () => dots.forEach(d => { d.button.set_active(d.accent === String(current()).toUpperCase()); d.dot.queue_draw(); });
    show(); binding.subscribe(show);
    box.append(own);
    return {widget: box};
}

export function settingsText(item: Item, binding: Binding, ctx: Context, list = false) {
    const entry = new Gtk.Entry({width_chars: list ? 26 : 22, valign: Gtk.Align.CENTER, hexpand: false,
        placeholder_text: list ? 'comma-separated' : ''});
    let busy = false;
    bound(binding, v => { busy = true; entry.set_text(list ? v.join(', ') : String(v)); busy = false; });
    const apply = () => {
        if (busy) return;
        const text = entry.get_text();
        guard(ctx, item.title, () => binding.write(list ? text.split(',').map(t => t.trim()).filter(Boolean) : text));
    };
    entry.connect('activate', apply);
    const focus = new Gtk.EventControllerFocus();
    focus.connect('leave', apply);
    entry.add_controller(focus);
    entry.update_property([Gtk.AccessibleProperty.LABEL], [item.title]);
    return {widget: entry, focus: entry};
}

// ---- ShortcutRecorder
const MODIFIER_KEYS = new Set([Gdk.KEY_Shift_L, Gdk.KEY_Shift_R, Gdk.KEY_Control_L, Gdk.KEY_Control_R, Gdk.KEY_Alt_L, Gdk.KEY_Alt_R,
    Gdk.KEY_Super_L, Gdk.KEY_Super_R, Gdk.KEY_Meta_L, Gdk.KEY_Meta_R, Gdk.KEY_ISO_Level3_Shift, Gdk.KEY_Caps_Lock]);

/** Records a key combination; refuses one another shortcut already uses. Backspace clears, Esc cancels. */
export function shortcutRecorder(title: string, binding: Binding, ctx: Context, siblings: Binding[] = [binding]) {
    const box = new Gtk.Box({spacing: 4, valign: Gtk.Align.CENTER});
    const button = new Gtk.Button({css_classes: ['flat', 'niro-keys'], can_focus: true});
    const shown = new Gtk.Box({spacing: 4});
    const hint = new Gtk.Label({label: 'Press the new shortcut…', css_classes: ['dim-label']});
    const stack = new Gtk.Stack({hhomogeneous: false, interpolate_size: true}); stack.add_named(shown, 'shown'); stack.add_named(hint, 'hint');
    button.set_child(stack);
    button.set_tooltip_text('Click, then press the shortcut. Backspace clears; Esc cancels.');
    button.update_property([Gtk.AccessibleProperty.LABEL], [`${title}: shortcut`]);
    let recording = false;
    const show = () => {
        const [first] = binding.read(), [ok, key, mods] = Gtk.accelerator_parse(first ?? '');
        const caps = first && ok && key ? [...Gtk.accelerator_get_label(0, mods).split('+'), Gtk.accelerator_get_label(key, 0)].filter(Boolean) : ['Set a key'];
        for (let c = shown.get_first_child(); c; c = shown.get_first_child()) shown.remove(c);
        for (const cap of caps) shown.append(new Gtk.Label({label: cap, css_classes: ['niro-key']}));
        button.update_property([Gtk.AccessibleProperty.DESCRIPTION], [caps.join(' ')]);
    };
    show(); binding.subscribe(show);

    const stop = () => { recording = false; stack.set_visible_child_name('shown'); ctx.inhibitShortcuts(false); };
    const commit = accel => {
        if (accel && !hasModifier(accel)) { ctx.toast('Use at least one modifier key (Super, Alt, Ctrl) with it'); return; }
        const clash = accel && findConflict(accel, ctx.takenShortcuts(siblings));
        if (clash) {
            // one of ours gives its key up when asked to; GNOME's own are left alone
            const take = clash.binding && (() => guard(ctx, title, () => ctx.together(title, () => { clash.binding.write([]); stop(); binding.write([canonicalAccel(accel)]); })));
            ctx.toast(`Already used by ${clash.owner}`, take || undefined, 'Use it here');
            return;
        }
        stop();
        guard(ctx, title, () => binding.write(accel ? [canonicalAccel(accel)] : []));
    };
    button.connect('clicked', () => {
        if (recording) { stop(); return; }
        recording = true; stack.set_visible_child_name('hint'); ctx.inhibitShortcuts(true); button.grab_focus();
    });
    const press = (keyval, state) => {
        if (!recording) return false;
        if (keyval === Gdk.KEY_Escape) { stop(); return true; }
        if (keyval === Gdk.KEY_BackSpace || keyval === Gdk.KEY_Delete) { commit(''); return true; }
        if (MODIFIER_KEYS.has(keyval)) return true;
        const accel = Gtk.accelerator_name(Gdk.keyval_to_lower(keyval), state & Gtk.accelerator_get_default_mod_mask());
        if (accel) commit(accel);
        return true;
    };
    const keys = new Gtk.EventControllerKey({propagation_phase: Gtk.PropagationPhase.CAPTURE});
    keys.connect('key-pressed', (_c, keyval, _code, state) => press(keyval, state));
    button.add_controller(keys);
    const focus = new Gtk.EventControllerFocus();
    focus.connect('leave', () => recording && stop());
    button.add_controller(focus);

    // Where the system keeps the key from the app (Super+…), a typed shortcut does the same job.
    const type = new Gtk.MenuButton({icon_name: 'document-edit-symbolic', css_classes: ['niro-round', 'niro-quiet'], valign: Gtk.Align.CENTER,
        tooltip_text: 'Type the shortcut, as <Super>space'});
    type.update_property([Gtk.AccessibleProperty.LABEL], [`Type the shortcut for ${title}`]);
    const pop = new Gtk.Popover();
    const entry = new Gtk.Entry({placeholder_text: '<Super>space', width_chars: 18});
    entry.connect('activate', () => {
        const text = entry.get_text().trim();
        const [ok] = text ? Gtk.accelerator_parse(text) : [true];
        if (!ok) { ctx.toast(`"${text}" isn't a shortcut: write it like <Super>space`); return; }
        pop.popdown(); commit(text);
    });
    pop.set_child(entry); type.set_popover(pop);
    box.append(button); box.append(type);
    return {widget: box, focus: button, press, click: () => button.emit('clicked'), type};
}

// ---- SettingsRow: what it is on the left, what it does under it, the control on the right. `short`: one line, for the first page
export const titleOf = (item: Item) => item.label ?? item.title;
export function settingsRow(item: Item, control: {widget: any; activatable?: any; focus?: any}, binding: Binding | null, ctx: Context, short = false) {
    const row = new Adw.ActionRow({title: GLib.markup_escape_text(titleOf(item), -1), subtitle: short ? '' : GLib.markup_escape_text(brief(item.help), -1),
        subtitle_lines: 2, title_lines: 2});
    row.set_name(item.id);
    if (item.detail && item.detail !== item.help)
        row.set_tooltip_text(item.detail);
    if (binding && !short)
        row.add_suffix(resetControl(binding, ctx, titleOf(item), defaultText(item)));
    row.add_suffix(control.widget);
    row._control = control.widget;
    if (control.activatable)
        row.set_activatable_widget(control.activatable);
    else if (control.focus && !(control.focus instanceof Gtk.ToggleButton))   // (a click on the row would press the first of the choices)
        row.set_activatable_widget(control.focus);
    return row;
}

/** A setting Look writes: its current value, and the way to Look. Never a second place to change it. */
export function managedRow(item: Item, value: string, ctx: Context) {
    const row = new Adw.ActionRow({title: GLib.markup_escape_text(item.title, -1), subtitle: GLib.markup_escape_text(brief(item.help) || 'Set in Look', -1),
        subtitle_lines: 2});
    row.set_name(item.id);
    row._value = new Gtk.Label({label: value, css_classes: ['dim-label', 'numeric']});
    row.add_suffix(row._value);
    const open = new Gtk.Button({label: 'Change in Look', valign: Gtk.Align.CENTER});
    open.connect('clicked', () => ctx.openLook());
    row.add_suffix(open);
    return row;
}

// ---- SettingsSection
export function settingsSection(title: string, description = '', onReset?: () => void) {
    const group = new Adw.PreferencesGroup({title: GLib.markup_escape_text(title, -1), description: GLib.markup_escape_text(description, -1)});
    if (onReset) {
        const reset = new Gtk.Button({label: 'Reset', valign: Gtk.Align.CENTER});
        reset.connect('clicked', onReset);
        group.set_header_suffix(reset);
    }
    return group;
}

// ---- The search over every setting
export function settingsSearch(onChange: (query: string) => void, count: number) {
    const entry = new Gtk.SearchEntry({placeholder_text: `Search ${count} settings`, width_request: 220, valign: Gtk.Align.CENTER, search_delay: 80});
    entry.update_property([Gtk.AccessibleProperty.LABEL], ['Search all settings']);
    entry.connect('search-changed', () => onChange(entry.get_text()));
    return entry;
}

// ---- PreviewPanel: a drawn preview in a quiet frame, with a caption
export function previewPanel(caption: string, drawFn: (cr: any, w: number, h: number, area: any) => void, height = 190) {
    const frame = new Gtk.Frame({css_classes: ['niro-preview']});
    const box = new Gtk.Box({orientation: Gtk.Orientation.VERTICAL});
    const area = new Gtk.DrawingArea({content_height: height, hexpand: true});
    area.set_draw_func((a, cr, w, h) => { drawFn(cr, w, h, a); cr.$dispose?.(); });
    area.update_property([Gtk.AccessibleProperty.LABEL], [`${caption} (a drawing)`]);
    box.append(area);
    box.append(new Gtk.Label({label: caption, css_classes: ['dim-label', 'caption'], margin_top: 8, margin_bottom: 8}));
    frame.set_child(box);
    return {frame, area};
}
