// @ts-nocheck: actors and GObject classes, as the pages are
// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

// The open island at a glance: one card, 380 × 140, about one thing, always in the same four rows (whose it is, what it is, how far
// along, what to do about it), and "All", every page as a tile. What a card says comes from cardModels.ts; its full page opens from
// its heading.

import Clutter from 'gi://Clutter';
import GLib from 'gi://GLib';
import GObject from 'gi://GObject';
import Pango from 'gi://Pango';
import St from 'gi://St';

import {CARDS} from './cardModels.js';
import {TILES, shapeOf, tileRows} from './cardRules.js';
import {VERTICAL, px} from './compat.js';
import {dur, motionOn} from './motion.js';
import {Art, Slider, icon, iconButton, label, pillButton} from './widgets.js';

const WIDTH = 380;
/** With Settings → Size on Large. */
const WIDTH_LARGE = 440;
const HEIGHT = 140;
const HEIGHT_ALL = 212;
const TICK_MS = 1000;
/** What a press changed (a switch, a mode) shows once the system says so, about this soon. */
const AFTER_PRESS_MS = 180;
/** The rows come in one after another, each this much later, rising this far (CSS px). */
const ROW_STEP_MS = 35;
const ROW_RISE = 6;
const ROW_MS = 260;
const SWEEP_MS = 520;
const TRACK = 'rgba(255, 255, 255, 0.18)';

const box = (style, {even = false, ...props} = {}, ...children) => {
    const made = new St.BoxLayout({style_class: style, ...props});
    made.layout_manager.homogeneous = even;
    children.filter(Boolean).forEach(child => made.add_child(child));
    return made;
};

/** How far along: one share in the card's colour, or parts of a whole beside each other ([share, colour or null for the rest]). */
const Line = GObject.registerClass(
class CardLine extends St.Widget {
    _init() {
        super._init({style_class: 'island-glance-line', x_expand: true, y_align: Clutter.ActorAlign.CENTER});
        this._shares = [];
    }

    /** Not `set`: Clutter eases through that one. */
    fillTo(line, tint) {
        this._split = Array.isArray(line);
        const parts = this._split ? line : [[Math.min(1, Math.max(0, line || 0)), tint]];
        const shares = parts.map(([share]) => share);
        while (this.get_n_children() < parts.length)
            this.add_child(new St.Widget({style_class: 'island-glance-line-part'}));
        while (this.get_n_children() > parts.length)
            this.last_child.destroy();
        this.style = this._split ? 'background-color: transparent;' : null;
        this.get_children().forEach((part, i) => {
            const style = `background-color: ${parts[i][1] ?? TRACK};`;
            if (part.style !== style)
                part.style = style;
        });
        if (shares.some((share, i) => share !== this._shares[i])) {
            this._shares = shares;
            this.queue_relayout();
        }
    }

    /** Grows in from the left. */
    sweep(delay) {
        for (const part of this.get_children()) {
            part.set_pivot_point(0, 0.5);
            part.scale_x = 0;
            part.ease({scale_x: 1, delay: dur(delay), duration: dur(SWEEP_MS), mode: Clutter.AnimationMode.EASE_OUT_CUBIC});
        }
    }

    vfunc_get_preferred_width(_forHeight) {
        return [0, 0];
    }

    vfunc_get_preferred_height(_forWidth) {
        return [px(4), px(4)];
    }

    vfunc_allocate(allocation) {
        this.set_allocation(allocation);
        const [width, height] = [allocation.get_width(), allocation.get_height()];
        const gap = this._split ? px(2) : 0;
        let from = 0;
        this.get_children().forEach((part, i) => {
            const to = from + width * this._shares[i];
            const last = i === this._shares.length - 1;
            part.allocate(Clutter.ActorBox.new(Math.round(from), 0,
                Math.max(Math.round(from), Math.round(to) - (last ? 0 : gap)), height));
            from = to;
        });
    }
});

/** What a card's own middle may be: each builds its actor from `data` and returns how to update it. */
const BODIES = {
    // Seven days, today on the accent, a dot under those with something on.
    week(card, days) {
        const row = box('island-glance-week', {x_expand: true, even: true});
        const cells = days.map(day => {
            const name = label(day.name, 'island-glance-day-name', {x_align: Clutter.ActorAlign.CENTER});
            const number = label(String(day.date), 'island-glance-day-number', {x_align: Clutter.ActorAlign.CENTER});
            const dot = new St.Widget({style_class: 'island-glance-day-dot', x_align: Clutter.ActorAlign.CENTER});
            const button = new St.Button({style_class: 'island-glance-day', can_focus: true, x_expand: true,
                child: box('', {...VERTICAL, x_align: Clutter.ActorAlign.CENTER}, name, number, dot)});
            button.connect('clicked', () => card.press(button._run));
            row.add_child(button);
            return {button, name, number, dot};
        });
        return {actor: row, update: list => list.forEach((day, i) => {
            const {button, name, number, dot} = cells[i];
            name.text = day.name;
            number.text = String(day.date);
            button.accessible_name = day.label;
            button._run = day.run;
            button.checked = day.today;
            dot.opacity = day.busy ? 255 : 0;
        })};
    },
    // Switches: round, lit when on, each with its name.
    toggles(card, items) {
        const row = box('island-glance-toggles', {x_expand: true, even: true});
        const made = items.map(() => {
            const glyph = new St.Icon({icon_size: 16});
            const name = label('', 'island-glance-toggle-name', {x_align: Clutter.ActorAlign.CENTER});
            const button = new St.Button({style_class: 'island-glance-toggle', can_focus: true, child: glyph, x_align: Clutter.ActorAlign.CENTER});
            button.connect('clicked', () => card.press(button._run));
            row.add_child(box('island-glance-toggle-box', {...VERTICAL, x_expand: true}, button, name));
            return {button, glyph, name};
        });
        return {actor: row, update: list => list.forEach((item, i) => {
            const {button, glyph, name} = made[i];
            glyph.gicon = icon(item.icon);
            name.text = item.name;
            button.accessible_name = item.name;
            button.checked = item.on;
            button._run = item.run;
        })};
    },
    // A few numbers side by side, each with its name and how full it is.
    columns(card, items) {
        const row = box('island-glance-columns', {x_expand: true, even: true});
        const made = items.map(() => {
            const value = label('', 'island-glance-number');
            const unit = label('', 'island-glance-unit');
            const name = label('', 'island-glance-sub', {x_expand: true, x_align: Clutter.ActorAlign.END});
            const line = new Line();
            row.add_child(box('island-glance-column', {...VERTICAL, x_expand: true}, box('', {}, value, unit, name), line));
            return {value, unit, name, line};
        });
        return {actor: row, lines: made.map(({line}) => line), update: list => list.forEach((item, i) => {
            made[i].value.text = item.value;
            made[i].unit.text = item.unit;
            made[i].name.text = item.name;
            made[i].line.fillTo(item.share, card.tint);
        })};
    },
    // Two lines that each say how much is used.
    rows(card, items) {
        const column = box('island-glance-rows', {...VERTICAL, x_expand: true});
        const made = items.map(() => {
            const name = label('', 'island-glance-row-name');
            const sub = label('', 'island-glance-sub', {x_expand: true});
            const value = label('', 'island-glance-row-name');
            const line = new Line();
            column.add_child(box('island-glance-row', {...VERTICAL, x_expand: true}, box('island-glance-row-text', {}, name, sub, value), line));
            return {name, sub, value, line};
        });
        return {actor: column, lines: made.map(({line}) => line), update: list => list.forEach((item, i) => {
            made[i].name.text = item.name;
            made[i].sub.text = item.sub;
            made[i].value.text = item.value;
            made[i].line.fillTo(item.share, item.color ?? card.tint);
        })};
    },
    // Two things with a round letter each.
    people(card, items) {
        const row = box('island-glance-people', {x_expand: true, even: true});
        const made = items.map(() => {
            const letter = new St.Label({style_class: 'island-glance-letter', y_align: Clutter.ActorAlign.CENTER});
            letter.clutter_text.set({x_align: Clutter.ActorAlign.CENTER, y_align: Clutter.ActorAlign.CENTER});
            const name = label('', 'island-glance-row-name');
            const sub = label('', 'island-glance-sub');
            row.add_child(box('island-glance-person', {x_expand: true}, letter, box('', {...VERTICAL, y_align: Clutter.ActorAlign.CENTER}, name, sub)));
            return {letter, name, sub};
        });
        return {actor: row, update: list => list.forEach((item, i) => {
            made[i].letter.text = item.name.slice(0, 1).toUpperCase();
            made[i].letter.style = `background-color: ${item.color};`;
            made[i].name.text = item.name;
            made[i].sub.text = item.sub;
        })};
    },
};

/** The view: the card of the page the open island is on, or "All". */
export const CardsView = GObject.registerClass({
    Signals: {
        // A card's heading: its page in full.
        'open-page': {param_types: [GObject.TYPE_STRING]},
        // A tile of "All": that page's card.
        'show-card': {param_types: [GObject.TYPE_STRING]},
        // Its height or colour changed (a card, or "All").
        'changed': {},
    },
}, class CardsView extends St.Widget {
    _init(daemon, expanded, settings) {
        super._init({style_class: 'island-glances', layout_manager: new Clutter.BinLayout()});
        this._daemon = daemon;
        this._expanded = expanded;
        this._settings = settings;
        this._all = false;
        this._active = false;
        this._shape = null;
        this._parts = null;
        this._tick = this._soon = 0;
        this._changedId = daemon.connect('changed', () => this._refreshSoon());
        this._pageId = expanded.connect('page-changed', () => this._active && this.refresh());
        this.connect('destroy', () => {
            this._stop();
            daemon.disconnect(this._changedId);
            expanded.disconnect(this._pageId);
        });
    }

    /** "All" rather than one page's card. */
    get all() {
        return this._all;
    }

    set all(all) {
        if (all === this._all)
            return;
        this._all = all;
        this.refresh();
        this.enter();
        this.emit('changed');
    }

    get preferredWidth() {
        return px(this._settings.get_string('open-size') === 'large' ? WIDTH_LARGE : WIDTH);
    }

    /** Below the room the island keeps above it, in stage pixels. */
    get contentHeight() {
        return px(this._all ? HEIGHT_ALL : HEIGHT);
    }

    /** The card's colour as CSS, and as RGB (0..1) for the island to be lit with. */
    get tint() {
        return TILES[this._expanded.page?.name]?.tint ?? '#ffffff';
    }

    get wash() {
        // The same array for the same colour: another one would light the island anew.
        if (this._washOf !== this.tint) {
            this._washOf = this.tint;
            this._wash = [1, 3, 5].map(i => parseInt(this.tint.slice(i, i + 2), 16) / 255);
        }
        return this._all ? null : this._wash;
    }

    /** Whether it is on screen (see `setActive`). */
    get active() {
        return this._active;
    }

    /** On screen: it keeps itself up to date, else it costs nothing. */
    setActive(active) {
        if (active === this._active)
            return;
        this._active = active;
        if (!active) {
            this._stop();
            return;
        }
        this.refresh();
        this._tick = GLib.timeout_add(GLib.PRIORITY_DEFAULT, TICK_MS, () => {
            this.refresh();
            return GLib.SOURCE_CONTINUE;
        });
    }

    _stop() {
        for (const name of ['_tick', '_soon']) {
            if (this[name])
                GLib.source_remove(this[name]);
            this[name] = 0;
        }
    }

    _refreshSoon(ms = 0) {
        if (!this._active || this._soon)
            return;
        this._soon = GLib.timeout_add(GLib.PRIORITY_DEFAULT, ms, () => {
            this._soon = 0;
            this.refresh();
            return GLib.SOURCE_REMOVE;
        });
    }

    /** Runs what a button does, then shows what came of it. */
    press(run) {
        run?.();
        this._refreshSoon(AFTER_PRESS_MS);
    }

    /** Shows what is so now: the same card updated where it stands, another built. */
    refresh() {
        const names = this._all ? this._expanded.pages.filter(page => page.available).map(page => page.name) : null;
        const page = this._expanded.page;
        const model = this._all ? {all: names} : this._model(page);
        const shape = `${page?.name}|${shapeOf(model)}`;
        if (shape !== this._shape) {
            this._shape = shape;
            const another = page?.name !== this._shownPage;
            this._shownPage = page?.name;
            // Built with what it says: rebuilt under the pointer only when it became another card.
            this.destroy_all_children();
            this._parts = this._all ? this._buildAll(names) : this._build(model);
            if (another && this._active && this.mapped)
                this.enter();
        }
        if (!this._all)
            this._update(model);
    }

    _model(page) {
        const make = CARDS[page?.name];
        const context = {page, daemon: this._daemon, state: this._daemon.state,
            open: () => this.emit('open-page', page.name)};
        try {
            return make?.(context) ?? {title: TILES[page?.name]?.label ?? 'Niro'};
        } catch (error) {
            // One page's data in an unexpected form leaves its card plain, never the island stuck open and empty.
            logError(error, `island: the ${page?.name} card`);
            return {title: TILES[page.name]?.label ?? page.name, sub: 'Open it to see more'};
        }
    }

    _build(model) {
        const {label: name, icon: glyph} = TILES[this._expanded.page.name];
        const parts = {rows: [], lines: []};
        const mark = new St.Bin({style_class: 'island-glance-mark', style: `background-color: ${this.tint};`, y_align: Clutter.ActorAlign.CENTER,
            child: new St.Icon({gicon: icon(glyph), icon_size: 11})});
        parts.source = label(name, 'island-glance-source');
        parts.note = label('', 'island-glance-note', {x_expand: true, x_align: Clutter.ActorAlign.END});
        const head = new St.Button({style_class: 'island-glance-head', can_focus: true, x_expand: true, accessible_name: `Open ${name}`,
            child: box('island-glance-head-box', {x_expand: true}, mark, parts.source, parts.note,
                new St.Icon({gicon: icon('island-chevron-right-symbolic'), icon_size: 10, style_class: 'island-glance-more', y_align: Clutter.ActorAlign.CENTER}))});
        head.connect('clicked', () => this.emit('open-page', this._expanded.page.name));
        parts.rows.push(head);

        if (model.body) {
            parts.body = BODIES[model.body.kind](this, model.body.data);
            parts.lines.push(...parts.body.lines ?? []);
            parts.rows.push(parts.body.actor);
        } else {
            parts.title = label('', 'island-glance-title');
            parts.sub = label('', 'island-glance-sub');
            for (const text of [parts.title, parts.sub])
                text.clutter_text.ellipsize = Pango.EllipsizeMode.END;
            const text = box('island-glance-text', {...VERTICAL, x_expand: true, y_align: Clutter.ActorAlign.CENTER}, parts.title, parts.sub);
            if (model.art !== undefined)
                parts.art = new Art({size: 38, radius: 10});
            if (model.value)
                parts.value = label('', 'island-glance-value');
            parts.rows.push(box('island-glance-middle', {x_expand: true}, parts.art, text, parts.value, this._buttons(parts, 'side', model.side)));
        }

        if (model.seek) {
            parts.seek = new Slider();
            parts.seek.add_style_class_name('island-glance-seek');
            parts.seek.connect('released', (_slider, value) => this.press(() => parts.seekTo(value)));
            parts.rows.push(parts.seek);
        } else if (model.line !== undefined) {
            parts.line = new Line();
            parts.lines.push(parts.line);
            parts.rows.push(parts.line);
        }

        if (model.sliders) {
            parts.sliders = model.sliders.map(() => new Slider());
            parts.rows.push(box('island-glance-sliders', {x_expand: true}, ...parts.sliders.flatMap((slider, i) => {
                slider.connect('value-changed', (_slider, value) => parts.slide[i](value));
                slider.connect('released', (_slider, value) => parts.slide[i](value));
                slider.accessible_name = model.sliders[i].name;
                return [new St.Icon({gicon: icon(model.sliders[i].icon), icon_size: 14, style_class: 'island-glance-slider-icon', y_align: Clutter.ActorAlign.CENTER}), slider];
            })));
        } else if (!model.noFoot) {
            parts.foot = label('', 'island-glance-foot-text', {x_expand: true});
            parts.foot.clutter_text.ellipsize = Pango.EllipsizeMode.END;
            const lead = model.legend ? this._legend(parts, model.legend) : model.segments ? this._segments(parts, model.segments) : parts.foot;
            parts.rows.push(box('island-glance-foot', {x_expand: true}, lead,
                lead === parts.foot ? null : new St.Widget({x_expand: true}), this._buttons(parts, 'buttons', model.buttons)));
        }
        const style = parts.line || parts.seek ? ' island-glance-tight' : model.body ? ' island-glance-own' : '';
        this.add_child(box(`island-glance${style}`, {...VERTICAL, x_expand: true, y_expand: true}, ...parts.rows));
        return parts;
    }

    /** A row of buttons, kept in `parts[key]`: a word or an icon each, the main one white. */
    _buttons(parts, key, list) {
        if (!list?.length)
            return null;
        parts[key] = list.map(({text, icon: glyph, name, main, lit}) => {
            const style = `island-glance-button${main ? ' island-glance-main' : lit ? ' island-glance-lit' : ''}`;
            const button = glyph
                ? iconButton(glyph, `${style} island-glance-round`, () => this.press(button._run), {size: 14, accessibleName: name})
                : pillButton(text, style, () => this.press(button._run));
            return button;
        });
        return box('island-glance-buttons', {y_align: Clutter.ActorAlign.CENTER}, ...parts[key]);
    }

    _segments(parts, list) {
        parts.segments = list.map(({text}) => {
            const button = new St.Button({style_class: 'island-segment', label: text, can_focus: true});
            button.connect('clicked', () => this.press(button._run));
            return button;
        });
        return box('island-segmented', {y_align: Clutter.ActorAlign.CENTER}, ...parts.segments);
    }

    _legend(parts, list) {
        parts.legend = list.map(() => ({dot: new St.Widget({style_class: 'island-glance-dot', y_align: Clutter.ActorAlign.CENTER}),
            name: label('', 'island-glance-foot-text')}));
        return box('island-glance-legend', {}, ...parts.legend.map(({dot, name}) => box('island-glance-legend-item', {}, dot, name)));
    }

    _update(model) {
        const parts = this._parts;
        const say = (actor, text) => {
            if (actor && actor.text !== (text ?? ''))
                actor.text = text ?? '';
        };
        say(parts.source, model.source ?? TILES[this._expanded.page.name].title ?? TILES[this._expanded.page.name].label);
        say(parts.note, model.note);
        say(parts.title, model.title);
        say(parts.sub, model.sub);
        say(parts.value, model.value);
        say(parts.foot, model.foot);
        parts.art?.setPath(model.art);
        parts.body?.update(model.body.data);
        parts.line?.fillTo(model.line, this.tint);
        if (parts.seek) {
            parts.seek.value = model.seek.value;
            parts.seekTo = model.seek.to;
        }
        if (parts.sliders) {
            parts.slide = model.sliders.map(({set}) => set);
            parts.sliders.forEach((slider, i) => (slider.value = model.sliders[i].value));
        }
        for (const key of ['side', 'buttons', 'segments'])
            parts[key]?.forEach((button, i) => (button._run = model[key][i].run));
        parts.segments?.forEach((button, i) => (button.checked = model.segments[i].on));
        parts.legend?.forEach(({dot, name}, i) => {
            dot.style = `background-color: ${model.legend[i][0] ?? TRACK};`;
            say(name, model.legend[i][1]);
        });
    }

    _buildAll(names) {
        const rows = tileRows(names).map(row => {
            // Tiles of one width, a last row with fewer in the middle.
            const line = box('', {x_align: Clutter.ActorAlign.CENTER});
            for (const name of row) {
                const {label: text, icon: glyph} = TILES[name];
                const disc = new St.Widget({style_class: 'island-glance-tile-icon', layout_manager: new Clutter.BinLayout(), x_align: Clutter.ActorAlign.CENTER});
                disc.add_child(new St.Icon({gicon: icon(glyph), icon_size: 16, x_expand: true, y_expand: true,
                    x_align: Clutter.ActorAlign.CENTER, y_align: Clutter.ActorAlign.CENTER}));
                // Something new waits there.
                if (this._expanded.pageNamed(name).hasNews)
                    disc.add_child(new St.Widget({style_class: 'island-glance-tile-news', x_expand: true, y_expand: true, x_align: Clutter.ActorAlign.END, y_align: Clutter.ActorAlign.START}));
                const button = new St.Button({style_class: 'island-glance-tile', can_focus: true, accessible_name: text,
                    child: box('island-glance-tile-box', {...VERTICAL, x_align: Clutter.ActorAlign.CENTER},
                        disc,
                        label(text, 'island-glance-tile-name', {x_align: Clutter.ActorAlign.CENTER}))});
                button.connect('clicked', () => this.emit('show-card', name));
                line.add_child(button);
            }
            return line;
        });
        this.add_child(box('island-glance-tiles', {...VERTICAL, x_expand: true, y_expand: true}, ...rows));
        return {rows, lines: []};
    }

    /** The rows rise in one after another and the line fills up. */
    enter() {
        if (!motionOn() || !this._parts)
            return;
        this._parts.rows.forEach((row, i) => {
            row.remove_all_transitions();
            row.opacity = 0;
            row.translation_y = px(ROW_RISE);
            row.ease({opacity: 255, translation_y: 0, delay: dur(i * ROW_STEP_MS), duration: dur(ROW_MS), mode: Clutter.AnimationMode.EASE_OUT_CUBIC});
        });
        this._parts.lines.forEach(line => line.sweep(2 * ROW_STEP_MS));
    }
});
