// @ts-nocheck: GJS and shell imports, as the other extension files
// A window switcher: every open window as a card with a live picture of it, most recently used first. Arrow keys or Tab move,
// Enter or a click brings the window forward, Esc closes. Off until a shortcut is set (Niro Control › Search › Window switcher).
import Clutter from 'gi://Clutter';
import Meta from 'gi://Meta';
import Shell from 'gi://Shell';
import St from 'gi://St';
import * as Main from 'resource:///org/gnome/shell/ui/main.js';
import {PACKAGE_VERSION} from 'resource:///org/gnome/shell/misc/config.js';

import {px} from './rows.js';
import {move, perRow, rowOf, rowsFor} from './switcherRules.js';

// St.BoxLayout: `vertical` up to GNOME 50, `orientation` from 48.
const VERTICAL = parseInt(PACKAGE_VERSION, 10) >= 48 ? {orientation: Clutter.Orientation.VERTICAL} : {vertical: true};
const CARD_W = 208, CARD_H = 164, PIC_W = 192, PIC_H = 120, GAP = 8;
const HEAD_H = 18 + 14;     // its heading and the room under it
const CARD = 'padding: 6px; border-radius: 12px; spacing: 8px;';
const OPEN_MS = 180;

export class Switcher {
    /** `accentOf`: the accent as [r, g, b], or null for Niro's own. */
    constructor(accentOf) {
        this._accentOf = accentOf;
        this._shade = null;
        this._grab = null;
        this._cards = [];
        this._windows = [];
        this._index = 0;
        this._rows = [];
        this._scroll = null;
        this._count = null;
    }

    get isOpen() { return this._shade !== null; }

    /** Opens on the second window (the one you were in before this one), as Alt+Tab does. */
    open() {
        if (this._shade) return;
        const windows = global.display.get_tab_list(Meta.TabList.NORMAL, null).filter(w => !w.is_skip_taskbar());
        if (!windows.length) { Main.notify('Niro Search', 'There are no windows to switch to.'); return; }
        this._windows = windows;
        this._index = windows.length > 1 ? 1 : 0;

        const monitor = Main.layoutManager.primaryMonitor;
        const work = Main.layoutManager.getWorkAreaForMonitor(monitor.index);
        this._rows = rowsFor(windows.length, perRow(work.width / px(1)));
        this._shade = new St.Bin({style: 'background-color: rgba(0, 0, 0, 0.45);', reactive: true, can_focus: true, x: monitor.x, y: monitor.y, width: monitor.width, height: monitor.height, x_align: Clutter.ActorAlign.CENTER, y_align: Clutter.ActorAlign.CENTER});
        const panel = new St.BoxLayout({...VERTICAL, style_class: 'niro-switcher bms-popup-blur-target niro-glass', style: 'border-radius: 28px; padding: 16px 4px;'});
        panel.translation_y = work.y - monitor.y - (monitor.height - work.height) / 2;     // in the middle of what the bars leave
        this._shade.set_child(panel);
        // whose surface it is, as on the island's cards, and which window is picked
        const head = new St.BoxLayout({style_class: 'niro-switcher-head'});
        head.add_child(new St.Bin({style_class: 'niro-switcher-mark', y_align: Clutter.ActorAlign.CENTER, child: new St.Icon({icon_name: 'focus-windows-symbolic', icon_size: 11})}));
        head.add_child(new St.Label({text: 'Windows', style_class: 'niro-switcher-name', x_expand: true, y_align: Clutter.ActorAlign.CENTER}));
        this._count = new St.Label({style_class: 'niro-switcher-count', y_align: Clutter.ActorAlign.CENTER});
        head.add_child(this._count);
        panel.add_child(head);
        // more rows than the screen has room for: they scroll, whole rows at a time, and the pictures keep their size
        const list = new St.BoxLayout({...VERTICAL, style: `spacing: ${GAP}px; padding: 0 12px;`});     // (room for the scroll bar beside the cards)
        const shown = Math.max(1, Math.floor((work.height / px(1) - 2 * 16 - 2 * 16 - HEAD_H + GAP) / (CARD_H + GAP)));
        this._scroll = new St.ScrollView({hscrollbar_policy: St.PolicyType.NEVER, overlay_scrollbars: true});
        if (this._rows.length > shown) this._scroll.height = px(shown * (CARD_H + GAP) - GAP);
        this._scroll.set_child(list);
        panel.add_child(this._scroll);
        for (const count of this._rows) {
            const row = new St.BoxLayout({style: `spacing: ${GAP}px;`, x_align: Clutter.ActorAlign.CENTER});
            list.add_child(row);
            for (let k = 0; k < count; k++) { const card = this._card(windows[this._cards.length], this._cards.length); row.add_child(card); this._cards.push(card); }
        }
        Main.uiGroup.add_child(this._shade);
        this._grab = Main.pushModal(this._shade, {actionMode: Shell.ActionMode.POPUP});
        if (!this._grab || (this._grab.get_seat_state?.() !== undefined && this._grab.get_seat_state() === Clutter.GrabState.NONE)) { this.close(); return; }
        this._shade.connect('key-press-event', (_a, event) => this._key(event));
        // (a press on a card stops at the card, so one that gets here missed them all; `event.get_source()` is null for a press)
        this._shade.connect('button-press-event', () => { this.close(); return Clutter.EVENT_STOP; });
        global.stage.set_key_focus(this._shade);
        this._paint();
        panel.set_pivot_point(0.5, 0.5);
        panel.set({opacity: 0, scale_x: 0.97, scale_y: 0.97});
        panel.ease({opacity: 255, scale_x: 1, scale_y: 1, duration: OPEN_MS, mode: Clutter.AnimationMode.EASE_OUT_CUBIC});
    }

    _card(win, i) {
        const card = new St.BoxLayout({...VERTICAL, reactive: true, track_hover: true, width: px(CARD_W), height: px(CARD_H), style: CARD});
        const frame = win.get_frame_rect();
        const width = px(PIC_W), height = px(PIC_H), scale = Math.min(width / frame.width, height / frame.height, 1);
        const actor = win.get_compositor_private();
        const holder = new St.Widget({width, height, x_align: Clutter.ActorAlign.CENTER});
        if (actor) {
            const clone = new Clutter.Clone({source: actor, width: Math.round(frame.width * scale), height: Math.round(frame.height * scale)});
            clone.set_position(Math.round((width - clone.width) / 2), Math.round((height - clone.height) / 2));
            holder.add_child(clone);
        }
        card.add_child(holder);
        const tracker = Shell.WindowTracker.get_default();
        const app = tracker.get_window_app(win);
        const label = new St.Label({text: win.get_title() || app?.get_name() || '', style: 'color: white; font-size: 12px;', y_align: Clutter.ActorAlign.CENTER});
        label.clutter_text.set_ellipsize(3);
        // the app's icon first: found before the title is read
        const name = new St.BoxLayout({style: 'spacing: 6px;', x_align: Clutter.ActorAlign.CENTER});
        if (app) name.add_child(app.create_icon_texture(16));
        name.add_child(label);
        card.add_child(name);
        card.connect('button-press-event', () => { this._index = i; this._activate(); return Clutter.EVENT_STOP; });
        // (motion, not enter: a card that scrolls under a resting pointer must not take the choice from the keyboard)
        card.connect('motion-event', () => { if (this._index !== i) { this._index = i; this._paint(); } return Clutter.EVENT_PROPAGATE; });
        return card;
    }

    _paint() {
        const accent = (this._accentOf() ?? [232, 71, 43]).join(', ');
        this._cards.forEach((c, i) => c.set_style(`${CARD} ${i === this._index ? `background-color: rgba(${accent}, 0.4); border: 2px solid rgba(${accent}, 0.9);` : 'border: 2px solid transparent;'}`));
        this._count.text = `${this._index + 1} of ${this._cards.length}`;
        const adj = this._scroll?.vadjustment ?? this._scroll?.get_vscroll_bar?.().adjustment;
        if (!adj) return;
        const top = rowOf(this._index, this._rows)[0] * (CARD_H + GAP);
        adj.value = Math.min(top, Math.max(adj.value, top + CARD_H - adj.page_size));
    }

    _key(event) {
        const key = event.get_key_symbol();
        const shift = (event.get_state() & Clutter.ModifierType.SHIFT_MASK) !== 0;
        const dirs = {[Clutter.KEY_Left]: 'left', [Clutter.KEY_Right]: 'right', [Clutter.KEY_Up]: 'up', [Clutter.KEY_Down]: 'down'};
        if (key === Clutter.KEY_Escape) { this.close(); return Clutter.EVENT_STOP; }
        if (key === Clutter.KEY_Return || key === Clutter.KEY_KP_Enter || key === Clutter.KEY_space) { this._activate(); return Clutter.EVENT_STOP; }
        const dir = dirs[key] ?? (key === Clutter.KEY_Tab ? 'next' : key === Clutter.KEY_ISO_Left_Tab ? 'prev' : null);
        if (dir) { this._index = move(this._index, this._rows, shift && dir === 'next' ? 'prev' : dir); this._paint(); }
        return Clutter.EVENT_STOP;
    }

    _activate() {
        const win = this._windows[this._index];
        this.close();
        if (win) Main.activateWindow(win);
    }

    close() {
        if (this._grab) { try { Main.popModal(this._grab); } catch (_e) { /* already released */ } }
        this._grab = null;
        this._shade?.destroy();
        this._shade = this._scroll = this._count = null;
        this._cards = [];
    }

    destroy() { this.close(); }
}
