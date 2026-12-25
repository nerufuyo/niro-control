// @ts-nocheck: GJS and shell imports, as the other extension files
// What Search's list is made of: a result as a row, a tile, an emoji or an answer, the control of a setting, a question. Rows are 40 px (more
// with a second line about it) with a 26 px picture; what a row says or changes stands at its end.
import Clutter from 'gi://Clutter';
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import Pango from 'gi://Pango';
import St from 'gi://St';

import * as Main from 'resource:///org/gnome/shell/ui/main.js';
import {PACKAGE_VERSION} from 'resource:///org/gnome/shell/misc/config.js';

import {askText, brief} from './listRules.js';
import {allowed, controlOf, nextValue, segmentWidth, valueText} from './settingRules.js';

const {CENTER, START, END} = Clutter.ActorAlign;
// St.BoxLayout: `vertical` up to GNOME 50, `orientation` from 48 (GNOME 51 dropped `vertical`).
export const VERTICAL = parseInt(PACKAGE_VERSION, 10) >= 48 ? {orientation: Clutter.Orientation.VERTICAL} : {vertical: true};

/** `n` CSS pixels in stage pixels, for a size set from code: St scales only what CSS sizes, and GNOME 46 to 49 lay out a 200% screen in its own pixels. */
export const px = n => n * St.ThemeContext.get_for_stage(global.stage).scale_factor;

const add = (parent, ...children) => { for (const c of children) if (c) parent.add_child(c); return parent; };
const box = (cls, props = {}) => new St.BoxLayout({style_class: cls, y_align: CENTER, ...props});
export const text = (s, cls, props = {}) => new St.Label({text: s, style_class: cls, y_align: CENTER, ...props});
const css = ([r, g, b], alpha = 1) => `rgba(${r}, ${g}, ${b}, ${alpha})`;
const symbol = (name, size, props = {}) => new St.Icon({icon_name: name, icon_size: size, x_align: CENTER, y_align: CENTER, ...props});
/** A button inside a row or beside others; the keyboard stays in the text field. */
export const press = (cls, name, run, child = null) => { const b = new St.Button({style_class: cls, can_focus: false, y_align: CENTER, accessible_name: name, child}); b.connect('clicked', run); return b; };
/** What every kind of result is: a button that names itself. */
const result = (r, cls, child, props = {}) => new St.Button({style_class: cls, can_focus: false, accessible_name: r.title, child, ...props});

/** An application's own icon, or a symbol on a small square (`tint`: the colour of where it comes from). */
function picture(r) {
    if (r.icon) return new St.Icon({gicon: r.icon, icon_size: 26, y_align: CENTER});
    return symbol(r.iconName ?? 'application-x-executable-symbolic', 15, {style_class: `niro-search-picture ${r.tint ? 'niro-search-picture-tinted' : ''}`, style: r.tint ? `background-color: ${r.tint};` : null});
}

/** Niro's own words, on as many lines as they take. */
function whole(words, cls) {
    const says = text(words, cls);
    Object.assign(says.clutter_text, {line_wrap: true, line_wrap_mode: Pango.WrapMode.WORD_CHAR, ellipsize: Pango.EllipsizeMode.NONE});
    return says;
}

/** `end`: the actor at the row's end, a control or a button; without one, `hint` says there what Enter does while the row is chosen. */
export function resultRow(r, end = null, hint = '') {
    const under = brief(r.subtitle), more = !end && hint ? text(hint, 'niro-search-end', {opacity: 0}) : null;
    const words = add(new St.BoxLayout({...VERTICAL, y_align: CENTER, x_expand: true}), r.setting ? whole(r.title, 'niro-search-name') : text(r.title, 'niro-search-name'), under && whole(under, 'niro-search-description'));
    const row = result(r, 'niro-search-row', add(new St.BoxLayout({style_class: 'niro-search-line', x_expand: true}), picture(r), words, end ?? more), {x_expand: true});
    row._hint = more;
    return row;
}

/** Something to do at once: a disc with its name under it, lit while it is on. */
export function tile(r, width, accent) {
    const disc = symbol(r.iconName, 17, {style_class: 'niro-search-disc', style: r.on ? `background-color: ${css(accent)};` : null});
    const row = result(r, 'niro-search-tile', add(new St.BoxLayout({...VERTICAL, style_class: 'niro-search-tile-body', x_align: CENTER}), disc, text(r.title, 'niro-search-tile-name', {x_align: CENTER})), {width});
    row._disc = disc; row._on = r.on;
    return row;
}

export const emojiCell = (r, width) => result(r, `niro-search-emoji ${r.per === 9 ? '' : 'niro-search-emoji-words'}`, text(r.emoji, '', {x_align: CENTER}), {width, accessible_name: r.name ?? r.title});

/** The answer to a sum: the largest thing there, what was asked under it, and Copy. */
export function answer(r, alone) {
    const words = add(new St.BoxLayout({...VERTICAL, y_align: CENTER, x_expand: true}), text(r.title, 'niro-search-number'), text(brief(r.subtitle), 'niro-search-description'));
    const row = result(r, 'niro-search-answer', add(new St.BoxLayout({x_expand: true}), words, new St.Bin({style_class: 'niro-search-button niro-search-main', y_align: CENTER, child: text('Copy', '', {x_align: CENTER})})), {x_expand: true});
    row._still = alone;
    return row;
}

/** A question about `about` in the place of the results, with its two buttons (results like any other, so the arrows and Enter work on them). */
export function question(words, results, about) {
    const [title, rest] = askText(words);
    const rows = results.map((r, i) => result(r, `niro-search-button ${i ? 'niro-search-main' : ''}`, text(r.title, '')));
    for (const row of rows) row._ring = true;
    const body = rest ? text(rest, 'niro-search-question-text') : null;
    if (body) body.clutter_text.line_wrap = true;
    const card = add(new St.BoxLayout({...VERTICAL, style_class: 'niro-search-question', x_expand: true}),
        add(new St.BoxLayout({style_class: 'niro-search-line', x_expand: true}), picture(about), add(new St.BoxLayout({...VERTICAL, x_expand: true, y_align: CENTER}), text(title, 'niro-search-title'), body)),
        add(new St.BoxLayout({style_class: 'niro-search-choices', x_align: END, x_expand: true}), ...rows));
    return {card, rows};
}

/** The look of a result as its highlight grows from 0 to 1. */
export function paint(row, accent, alpha) {
    if (!row || row._still) return;
    const on = alpha > 0.01, white = a => `background-color: rgba(255, 255, 255, ${a.toFixed(3)});`;
    // (null, not '': for St that is another style, and every row would be styled again)
    if (row._ring) row.set_style(on ? `border-color: ${css(accent, alpha.toFixed(3))};` : null);
    else if (!row._disc) row.set_style(on ? white(0.12 * alpha) : null);
    else if (row._on) row._disc.set_style(`background-color: ${css(accent)};${on ? ` box-shadow: 0 0 0 2px rgba(255, 255, 255, ${(0.7 * alpha).toFixed(3)});` : ''}`);
    else row._disc.set_style(on ? white(0.17 + 0.17 * alpha) : null);
    if (row._hint) row._hint.opacity = Math.round(255 * alpha);      // (it keeps its room, so a row is as high chosen as not)
}

/** Waiting: a light runs along a line under the field, and the shape of a row keeps the panel's height. */
export function waiting(width) {
    const run = new St.Widget({style_class: 'niro-search-wait-run'}), says = text('', 'niro-search-description');
    const line = add(new St.Widget({style_class: 'niro-search-wait-line', width, clip_to_allocation: true}), run);
    const bones = add(box('niro-search-line niro-search-bones'), new St.Widget({style_class: 'niro-search-picture', y_align: CENTER}),
        add(new St.BoxLayout({...VERTICAL, style_class: 'niro-search-bone-lines', y_align: CENTER}), new St.Widget({style_class: 'niro-search-bone', width: px(170)}), new St.Widget({style_class: 'niro-search-bone', width: px(110)})));
    const actor = add(new St.BoxLayout({...VERTICAL, style_class: 'niro-search-wait', visible: false}), line, says, bones);
    return {actor, show(words, accent) {
        says.text = words ?? '';
        if (Boolean(words) === actor.visible) return;
        actor.visible = Boolean(words);
        run.remove_all_transitions();
        if (!words) return;
        run.set_style(`background-color: ${css(accent)};`);
        run.translation_x = 0;
        run.ease({translation_x: width - px(120), duration: 900, mode: Clutter.AnimationMode.EASE_IN_OUT_SINE, repeatCount: -1, autoReverse: true});
    }};
}

// ---- What changes something in its row
/** A switch that shows `value`; `flip` runs when it is pressed. */
export function switchControl(title, value, accent, flip) {
    const knob = new St.Widget({style_class: 'niro-search-knob', x_expand: true, y_align: CENTER});
    const actor = press('niro-search-switch', title, flip, knob);
    actor.toggle_mode = false;
    const show = on => { knob.x_align = on ? END : START; actor.set_style(on ? `background-color: ${css(accent)};` : ''); };
    show(value);
    return {actor, show};
}

const SCHEMA = {island: 'island', dock: 'dock', blur: 'blur-my-shell.applications', corners: 'rounded-window-corners-reborn', tile: 'tile', emoji: 'emoji-copy'};

/** Reads and writes one setting of the index, or null when its extension is not on (or the key is not there, or locked). */
export function openSetting(item) {
    try {
        const s = item.source === 'niro' ? new Gio.Settings({schema_id: 'org.niro.control'})
            : Main.extensionManager.lookup(`${item.source}@niro.local`)?.stateObj?.getSettings(`org.gnome.shell.extensions.${SCHEMA[item.source]}`);
        if (!s?.settings_schema.has_key(item.key) || !s.is_writable(item.key)) return null;
        const key = s.settings_schema.get_key(item.key), type = key.get_value_type().dup_string();
        return {
            read: () => s.get_value(item.key).deepUnpack(),
            // (range_check is the schema's own word on it: GSettings only logs a value out of range)
            write: v => { const value = allowed(item, v) ? new GLib.Variant(type, v) : null; return Boolean(value && key.range_check(value) && s.set_value(item.key, value)); },
        };
    } catch (_e) { return null; }
}

/** The switch, − 34 + or choices of `item`. `step(-1 | 1)` is an arrow key; `changed(before)` runs after each write; `show()` reads the value again. */
export function settingControl(item, store, accent, changed) {
    let value = store.read(), draw = () => {}, actor;
    const set = v => { const before = value; if (v !== value && store.write(v)) { value = v; draw(); changed(before); } };
    const by = (dir, icon, name) => press('niro-search-step', `${item.title}: ${name}`, () => set(nextValue(item, value, dir)), symbol(icon, 14));
    const around = (less, more, width) => {
        const says = text('', 'niro-search-value', {style: `min-width: ${width}px;`});
        draw = () => { says.text = valueText(item, value); };
        actor = add(box('niro-search-pill'), by(-1, less, 'less'), says, by(1, more, 'more'));
    };
    switch (controlOf(item)) {
    case 'switch': {
        const s = switchControl(item.title, value, accent, () => set(!value));
        actor = s.actor; draw = () => s.show(value);
        break;
    }
    // (as wide as the longest value, so the row stands still while it changes)
    case 'number': around('list-remove-symbolic', 'list-add-symbolic', 8 * Math.max(valueText(item, item.min).length, valueText(item, item.max).length)); break;
    case 'cycle': around('go-previous-symbolic', 'go-next-symbolic', 7 * Math.max(...item.options.map(o => o.label.length))); break;
    case 'segments': {
        const parts = item.options.map(o => { const b = press('niro-search-segment', `${item.title}: ${o.label}`, () => set(o.value), text(o.label, '')); b.width = px(segmentWidth(item)); return b; });
        draw = () => parts.forEach((b, i) => { b.checked = item.options[i].value === value; });
        actor = add(box('niro-search-pill niro-search-segments'), ...parts);
        break;
    }
    }
    draw();
    return {actor, step: dir => set(nextValue(item, value, dir)), show: () => { value = store.read(); draw(); }};
}

export const joinButton = (title, run) => press('niro-search-button', `Join ${title}`, run, text('Join', ''));
export const chevron = () => symbol('go-next-symbolic', 12);
