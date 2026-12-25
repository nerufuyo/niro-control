// @ts-nocheck: written for the island, which is not typed yet
// SPDX-License-Identifier: GPL-3.0-or-later

// With the island on, GNOME's own top bar is not needed (the island has the clock, the calendar, the system and power
// pages, the notifications): this takes it away, so the island stands alone at the top. Its room stays reserved, so
// maximized windows start under the island rather than behind it. Setting `hide-top-bar`.
//
// The bar is slid off the screen, not hidden: its buttons then still have a place (Quick Settings on Super+S, the calendar and
// the menus of other extensions anchor to them), and it is not under the pointer. GNOME reserves the room for a bar from
// where it is (`LayoutManager._updateRegions`), so a bar slid off keeps none: an empty strut holds its place instead.

import Clutter from 'gi://Clutter';
import Shell from 'gi://Shell';
import {isWayland} from './compat.js';
import {dur} from './motion.js';

import * as Main from 'resource:///org/gnome/shell/ui/main.js';

export class BarHider {
    /** `onChange` is called after the bar went or came back (the island lays itself out again). */
    constructor(settings, onChange = () => {}) {
        this._settings = settings;
        this._onChange = onChange;
        this._hidden = false;
        this._changed = settings.connect('changed::hide-top-bar', () => this.sync(true));
        this.sync(false);
    }

    /** Whether the bar is away now. */
    get hidden() {
        return this._hidden;
    }

    /** Takes the bar away or brings it back as the setting says; `animate` slides it. */
    sync(animate = true) {
        const wanted = this._settings.get_boolean('hide-top-bar');
        if (wanted === this._hidden)
            return;
        if (wanted)
            this._hide(animate);
        else
            this._show(animate);
    }

    _hide(animate) {
        const box = Main.layoutManager.panelBox;
        this._hidden = true;
        Main.uiGroup.add_style_class_name('niro-bar-away');
        // The room is the empty strut's now; the bar still goes away with a full-screen window as before.
        Main.layoutManager.untrackChrome(box);
        Main.layoutManager.trackChrome(box, {affectsStruts: false, trackFullscreen: true});
        this._room = new Clutter.Actor();
        // X11 only (GNOME 49 and older): out of the input region, so a full-screen window keeps its clicks there.
        const params = {affectsStruts: true};
        if (!isWayland())
            params.affectsInputRegion = false;
        Main.layoutManager.addChrome(this._room, params);
        this._monitorsId = Main.layoutManager.connect('monitors-changed', () => this._placeRoom());
        this._placeRoom();
        // The bar's height may change (scale, another style): it stays out, and the room follows.
        this._heightId = box.connect('notify::height', () => {
            if (this._hidden) {
                box.translation_y = -box.height;
                this._placeRoom();
            }
        });
        this._slide(-box.height, animate, Clutter.AnimationMode.EASE_IN_QUAD, () => this._away(this._hidden));   // (a slide cut short by the way back ends here too)
    }

    /** Across the top of the main display, as tall as the bar.
     * shortcut: main display only, as GNOME's bar; reserve on others if the island there gets in the way. */
    _placeRoom() {
        const monitor = Main.layoutManager.primaryMonitor;
        if (!monitor)
            return;
        this._room.set_position(monitor.x, monitor.y);
        this._room.set_size(monitor.width, Main.layoutManager.panelBox.height);
    }

    _show(animate) {
        const box = Main.layoutManager.panelBox;
        this._hidden = false;
        Main.uiGroup.remove_style_class_name('niro-bar-away');
        Main.layoutManager.disconnect(this._monitorsId);
        const room = this._room;
        this._room = null;
        if (this._heightId) {
            box.disconnect(this._heightId);
            this._heightId = 0;
        }
        Main.layoutManager.untrackChrome(box);
        Main.layoutManager.trackChrome(box, {affectsStruts: true, trackFullscreen: true});
        // The room stays until the bar is back: gone at once, windows grew to the top and shrank again.
        this._away(false);
        this._slide(0, animate, Clutter.AnimationMode.EASE_OUT_QUAD, () => {
            Main.layoutManager.removeChrome(room);
            room.destroy();
        });
    }

    /** Off its display it may stand on the one above: neither seen nor pressed there. */
    _away(away) {
        const box = Main.layoutManager.panelBox;
        box.opacity = away ? 0 : 255;
        Shell.util_set_hidden_from_pick(box, away);
    }

    _slide(to, animate, mode, after = null) {
        const box = Main.layoutManager.panelBox;
        box.remove_all_transitions();
        const done = () => {
            after?.();
            Main.layoutManager._queueUpdateRegions?.();
            this._onChange();
        };
        if (!animate || box.translation_y === to) {
            box.translation_y = to;
            done();
            return;
        }
        box.ease({translation_y: to, duration: dur(220), mode, onStopped: done});
    }

    /** The bar as GNOME has it (the island is going, or the setting is off). */
    destroy() {
        this._settings.disconnect(this._changed);
        if (this._hidden)
            this._show(false);
    }
}
