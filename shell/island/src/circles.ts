// @ts-nocheck: actors and GObject classes, as the island is
// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

// The circles beside the island: what runs besides the thing it shows, one a side, each with how far along it is round its
// edge, or how many there are of it. They come out of the island's edge and go back into it, and keep 8 px from it as it changes size.
// shortcut: on the island itself only, not on its copies on other displays; add them to mirror.ts if someone misses them there.

import Clutter from 'gi://Clutter';
import GLib from 'gi://GLib';
import St from 'gi://St';

import {TILES} from './pageRules.js';
import {px} from './compat.js';
import {GlassBackdrop} from './glass.js';
import {dur, motionOn} from './motion.js';
import * as Theme from './theme.js';
import {Ring, icon} from './widgets.js';

const GAP = 8;
const SIZE = 32;
const SHOW_MS = 320;
const HIDE_MS = 180;
const TICK_MS = 1000;
/** How far past its way (CSS px, and a share of it) a circle's glass reaches: the island springs past its size. */
const SLACK = 8;
const OVERSHOOT = 0.1;
/** Things with no page of their own open the nearest one. */
const OTHERS = {
    recording: {label: 'Recording the screen', icon: 'island-record-symbolic', tint: '#ff453a', page: 'controls'},
};
const metaOf = name => OTHERS[name] ?? {...TILES[name], page: name};
const rgb = hex => [1, 3, 5].map(i => parseInt(hex.slice(i, i + 2), 16) / 255);

export class Circles {
    /** `onPress(page)` is called with the page to show; `progressOf(name)` says how far along it is, 0..1; `countOf(name)`, for what
     * is counted, `{text, label, tint}` to show in place of its icon, else null. */
    constructor(island, {onPress, progressOf, countOf}) {
        this._island = island;
        this._progressOf = progressOf;
        this._countOf = countOf;
        this._onPress = onPress;
        this._slots = {left: this._make(-1), right: this._make(1)};
        this._tick = 0;
        this._size = px(SIZE);
        this._top = 0;
        this._geometry = island.connect('geometry-changed', () => this._place());
    }

    _make(side) {
        const glyph = new St.Icon({icon_size: 14});
        const count = new St.Label({style_class: 'island-circle-count', x_align: Clutter.ActorAlign.CENTER, y_align: Clutter.ActorAlign.CENTER});
        const inside = new St.Widget({layout_manager: new Clutter.BinLayout()});
        inside.add_child(glyph);
        inside.add_child(count);
        const ring = new Ring({size: SIZE, lineWidth: 2.5, trackOpacity: 0.16, child: inside});
        const button = new St.Button({style_class: 'island-circle', can_focus: true, child: ring, visible: false, opacity: 0});
        button.set_pivot_point(0.5, 0.5);
        const glass = new GlassBackdrop();
        const slot = {side, glyph, count, ring, button, glass, span: null, name: null, shown: false};
        button.connect('clicked', () => slot.name && this._onPress(metaOf(slot.name).page));
        for (const property of ['opacity', 'scale-x', 'scale-y', 'visible'])
            button.connect(`notify::${property}`, () => this._followGlass(slot));
        this._island.addCompanion(glass);
        this._island.addCompanion(button);
        return slot;
    }

    /** The page of the circle under the pointer, or null. */
    get pointed() {
        const slot = Object.values(this._slots).find(({shown, button}) => shown && button.hover);
        return slot ? metaOf(slot.name).page : null;
    }

    /** The room they take on each side of the island: the top bar keeps it free on both. */
    get room() {
        return Object.values(this._slots).some(({shown}) => shown) ? this._size + px(GAP) : 0;
    }

    /** Shows `names` ({left, right}: a live thing's name or null) `size` px across, `top` px below the island's top. */
    show(names, {size, top}) {
        this._size = size;
        this._top = top;
        for (const [key, slot] of Object.entries(this._slots)) {
            const name = names[key] ?? null;
            if (name && name !== slot.name) {
                slot.name = name;
                slot.glyph.gicon = icon(metaOf(name).icon);
            }
            slot.ring.resize(size / px(1));
            slot.glass.look = name || slot.button.visible ? Theme.blur() : null;
            this._setShown(slot, Boolean(name));
        }
        this._place();
        this._sync();
        const any = Object.values(this._slots).some(({shown}) => shown);
        if (any && !this._tick) {
            this._tick = GLib.timeout_add(GLib.PRIORITY_DEFAULT, TICK_MS, () => {
                this._sync();
                return GLib.SOURCE_CONTINUE;
            });
        } else if (!any) {
            this._stop();
        }
    }

    // Out of the island's edge as it grows to full size, back into it as it shrinks.
    _setShown(slot, shown) {
        if (shown === slot.shown)
            return;
        slot.shown = shown;
        const {button, side} = slot;
        const inside = -side * (this._size + px(GAP)) / 2;
        button.remove_all_transitions();
        if (!motionOn() || !this._island.mapped) {
            button.set({visible: shown, opacity: shown ? 255 : 0, scale_x: 1, scale_y: 1, translation_x: 0});
            return;
        }
        if (shown) {
            if (!button.visible)
                button.set({visible: true, opacity: 0, scale_x: 0.5, scale_y: 0.5, translation_x: inside});
            button.ease({opacity: 255, scale_x: 1, scale_y: 1, translation_x: 0, duration: dur(SHOW_MS), mode: Clutter.AnimationMode.EASE_OUT_BACK});
        } else {
            button.ease({opacity: 0, scale_x: 0.5, scale_y: 0.5, translation_x: inside, duration: dur(HIDE_MS), mode: Clutter.AnimationMode.EASE_IN_QUAD,
                onComplete: () => {
                    button.hide();
                    slot.glass.look = null;
                }});
        }
    }

    _sync() {
        for (const {name, shown, ring, glyph, count, button} of Object.values(this._slots)) {
            if (!shown)
                continue;
            const counted = this._countOf(name), {label, tint} = {...metaOf(name), ...counted};
            ring.progress = this._progressOf(name);
            ring.color = rgb(tint);
            button.accessible_name = label;
            glyph.visible = !counted;
            count.visible = Boolean(counted);
            count.text = counted?.text ?? '';
        }
    }

    /** Beside the island as it is drawn this frame. */
    _place() {
        const {left, right} = this._island.bodyEdges;
        const step = this._size + px(GAP);
        for (const slot of Object.values(this._slots)) {
            if (!slot.button.visible)
                continue;
            const x = slot.side < 0 ? left - step : right + px(GAP);
            slot.button.set_position(Math.round(x), this._top);
            slot.button.set_size(this._size, this._size);
            this._followGlass(slot);
        }
    }

    /** While the island moves, a circle's glass stays put on the screen, over all of the circle's way, and only the round shape cut from
     * it moves, as the island's own does (see its `_placeBackdrop`): going along, it was copied and blurred again every frame. */
    _followGlass(slot) {
        const {button, glass, side} = slot;
        if (!Theme.blur() || !button.visible)
            return;
        const [islandX, islandY] = this._island.get_position(), size = this._size;
        const x = islandX + button.x, way = side * this._island.widthToGo / 2;
        if (way === 0) {
            slot.span = {from: x, to: x + size};
        } else if (!slot.span || x < slot.span.from || x + size > slot.span.to) {
            const slack = px(SLACK) + OVERSHOOT * Math.abs(way);
            slot.span = {from: Math.floor(x + Math.min(0, way) - slack), to: Math.ceil(x + size + Math.max(0, way) + slack)};
        }
        const {from, to} = slot.span, left = x - from;
        glass.opacity = button.opacity;
        glass.set_pivot_point((left + size / 2) / (to - from), 0.5);
        glass.set_scale(button.scale_x, button.scale_y);
        glass.translation_x = button.translation_x;
        glass.set_position(from - islandX, button.y);
        glass.place({stageX: from, stageY: islandY + button.y, width: to - from, height: size, left, right: left + size, radius: size / 2,
            crown: size / 2, reach: px(12), open: 0});
    }

    _stop() {
        if (this._tick)
            GLib.source_remove(this._tick);
        this._tick = 0;
    }

    /** The actors go with the island. */
    destroy() {
        this._stop();
        this._island.disconnect(this._geometry);
    }
}
