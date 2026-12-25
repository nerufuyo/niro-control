// @ts-nocheck: actors and GObject classes, as the island is
// SPDX-License-Identifier: GPL-3.0-or-later

// The corners of the screen, where GNOME's top bar had its things: how full the AI plans are, what the user's own program says and the
// next event on the left; the network, the processor, the battery and the day on the right. Plain icons and words on the wallpaper. A press
// opens the island's page about it, another closes it. Each has its switch (`corner-…`), and what the island needs the room of steps aside.
// shortcut: on the main display only, where GNOME has its bar.

import Clutter from 'gi://Clutter';
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import Pango from 'gi://Pango';
import St from 'gi://St';

import * as Main from 'resource:///org/gnome/shell/ui/main.js';

import {px} from './compat.js';
import {cpuLoad, cpuTimes, howManyFit, limitsOf, netTotals, parseOwn, shortRate} from './cornerRules.js';
import * as Format from './format.js';
import {dur} from './motion.js';
import {LOGOS} from './pages/usage.js';
import {celsius, findCpuTempPath, readText} from './sensors.js';
import {Battery} from './systemControls.js';
import {icon, label} from './widgets.js';

const TICK_S = 2;
/** An event further off than this is not news yet. */
const WEEK_DAYS = 7;
/** Every so many ticks: the day, the next event and the user's own program. */
const SLOW_TICKS = 15;
/** Each item has 6 px around it to be hovered (stylesheet.css): with it, 16 to the screen's edge and 18 between two. */
const EDGE = 10;
const GAP = 6;
const HOT = 85;
const WARM = 75;
const LOW_BATTERY = 15;
/** The user's own: any program that prints a line. A file and not a setting, so that no profile from elsewhere can bring one along. */
const OWN = GLib.build_filenamev([GLib.get_user_config_dir(), 'niro-control', 'corner']);

/** From the left edge inwards, and from the right edge inwards. `page` is the island's that a press opens. */
const LEFT = [
    {key: 'ai', name: 'AI plans', page: 'usage'},
    {key: 'own', name: 'Your own'},
    {key: 'event', name: 'Next event', page: 'calendar'},
];
const RIGHT = [
    {key: 'date', name: 'Date', page: 'calendar'},
    {key: 'battery', name: 'Battery', page: 'power'},
    {key: 'processor', name: 'Processor', page: 'system'},
    {key: 'network', name: 'Network', page: 'system'},
];

export class Corners {
    /** `calendar` is the island's page, `isPrivate()` whether what is written must stay out of sight (the screen is shared). */
    constructor(settings, daemon, {calendar, isPrivate, onPress}) {
        this._settings = settings;
        this._daemon = daemon;
        this._calendar = calendar;
        this._isPrivate = isPrivate;
        this._onPress = onPress;
        this._items = new Map();
        /** Stage pixels each corner has. */
        this._room = Infinity;
        this._left = this._side('left', LEFT);
        this._right = this._side('right', RIGHT);
        this._tempPath = findCpuTempPath();
        this._battery = new Battery();
        this._battery.connect('changed', () => this._syncBattery());

        this._changed = [...this._items.keys()].map(key => settings.connect(`changed::corner-${key}`, () => this._start()));
        for (const key of ['usage-warn', 'usage-critical'])
            this._changed.push(settings.connect(`changed::${key}`, () => this._syncAi()));
        daemon.connectObject('changed', (_daemon, key) => key === 'usage' ? this._syncAi() : ['events', 'reminders'].includes(key) && this._syncEvent(), this);
        // GNOME's own bar, when it is shown: beside what it has there.
        for (const box of [Main.panel._leftBox, Main.panel._rightBox])
            box.connectObject('notify::width', () => this._place(), this);
        Main.layoutManager.panelBox.connectObject('notify::translation-y', () => this._place(), 'notify::height', () => this._place(), this);
        this._start();
    }

    /** One corner. A container of its own: a full-screen window hides it, and what is in it stays as it was. */
    _side(side, items) {
        const box = new St.BoxLayout({style_class: 'island-corner', style: `spacing: ${GAP}px;`});
        for (const item of side === 'left' ? items : [...items].reverse()) {
            const content = new St.BoxLayout({style_class: 'island-corner-parts', y_align: Clutter.ActorAlign.CENTER});
            const button = new St.Button({style_class: 'island-corner-item', child: content, can_focus: true, accessible_name: item.name, visible: false});
            button.connect('clicked', () => this._press(item));
            box.add_child(button);
            this._items.set(item.key, {...item, button, content, said: '[]', fits: true});
        }
        box._order = items.map(({key}) => this._items.get(key));
        Main.layoutManager.addChrome(box, {trackFullscreen: true});
        box.connect('notify::width', () => this._place());
        return box;
    }

    _on(key) {
        return this._settings.get_boolean(`corner-${key}`);
    }

    /** Reads everything now, and again as time goes while something here needs it. */
    _start() {
        this._stop();
        this._ticks = 0;
        this._last = null;
        this._tick();
        this._timer = GLib.timeout_add_seconds(GLib.PRIORITY_DEFAULT, TICK_S, () => {
            this._tick();
            return GLib.SOURCE_CONTINUE;
        });
    }

    _stop() {
        if (this._timer)
            GLib.source_remove(this._timer);
        this._timer = 0;
    }

    _tick() {
        this._syncSystem();
        if (this._ticks++ % SLOW_TICKS)
            return;
        this._syncAi();
        this._syncBattery();
        this._syncEvent();
        this._syncOwn();
        this._show('date', [{text: Format.longDate()}]);
    }

    /** Puts `parts` ({icon, name, text, detail, tone}) in the item called `key`; none, or its switch off, and it is gone. */
    _show(key, parts) {
        const item = this._items.get(key);
        const shown = this._on(key) ? parts : [];
        const said = JSON.stringify(shown);
        if (said === item.said)
            return;
        item.said = said;
        item.content.destroy_all_children();
        for (const {icon: glyph, name, text, detail, tone} of shown) {
            const part = new St.BoxLayout({style_class: `island-corner-part ${tone ?? ''}`});
            if (glyph)
                part.add_child(new St.Icon({gicon: icon(glyph), icon_size: 14, y_align: Clutter.ActorAlign.CENTER, accessible_name: name ?? ''}));
            else if (name)
                part.add_child(label(name, 'island-corner-text'));
            const words = label(text, 'island-corner-text');
            words.clutter_text.ellipsize = Pango.EllipsizeMode.END;
            part.add_child(words);
            if (detail)
                part.add_child(label(detail, 'island-corner-detail'));
            item.content.add_child(part);
        }
        item.button.visible = shown.length > 0;
        this._fit();
    }

    _syncAi() {
        const marks = {warn: this._settings.get_int('usage-warn'), critical: this._settings.get_int('usage-critical')};
        this._show('ai', limitsOf(this._daemon.state.usage?.providers, marks).map(({id, name, text, tone}) => ({icon: LOGOS[id], name, text, tone})));
    }

    _syncSystem() {
        const network = this._on('network'), processor = this._on('processor');
        const now = {at: GLib.get_monotonic_time() / 1e6, net: network ? netTotals(readText('/proc/net/dev')) : null, cpu: processor ? cpuTimes(readText('/proc/stat')) : null};
        const last = this._last;
        this._last = now;
        const seconds = last ? now.at - last.at : 0;
        const rate = key => shortRate(Math.max(0, now.net[key] - last.net[key]) / seconds);
        if (!network || last?.net)
            this._show('network', network ? [{icon: 'island-globe', text: `↓${rate('rx')} ↑${rate('tx')}`}] : []);
        const load = cpuLoad(last?.cpu, now.cpu);
        if (processor && load === null)
            return;
        const heat = processor && this._tempPath ? celsius(this._tempPath) : null, percent = Math.round(load * 100);
        this._show('processor', processor ? [{icon: 'island-cpu', text: heat ? `${percent}% · ${Math.round(heat)}°` : `${percent}%`,
            tone: heat >= HOT ? 'bad' : heat >= WARM ? 'warn' : ''}] : []);
    }

    _syncBattery() {
        const {available, percent, state} = this._battery;
        const charging = state === 'charging' || state === 'full';
        this._show('battery', available ? [{icon: charging ? 'island-bolt' : percent <= LOW_BATTERY ? 'island-battery-low-symbolic' : 'island-battery-symbolic',
            text: `${percent}%`, tone: !charging && percent <= LOW_BATTERY ? 'bad' : ''}] : []);
    }

    /** What others may not read goes while the screen is shared. */
    sync() {
        this._syncEvent();
        this._syncOwn();
    }

    _syncEvent() {
        const [next] = this._isPrivate() ? [] : this._calendar.upcoming(WEEK_DAYS, 1);
        this._show('event', next ? [{icon: 'island-calendar', text: next.title, detail: Format.whenShort(next.at)}] : []);
    }

    _syncOwn() {
        // One that is still at it after a whole round hangs.
        this._running?.force_exit();
        this._running = null;
        if (!this._on('own') || this._isPrivate() || !GLib.file_test(OWN, GLib.FileTest.IS_EXECUTABLE)) {
            this._show('own', []);
            return;
        }
        try {
            // One that hangs ends before the next round, with all it started, and one that never stops printing is cut off (in the
            // middle of a character, perhaps: read as bytes).
            const process = this._running = Gio.Subprocess.new(['sh', '-c', 'timeout -k 1 20 "$0" | head -c 4096', OWN],
                Gio.SubprocessFlags.STDOUT_PIPE | Gio.SubprocessFlags.STDERR_SILENCE | Gio.SubprocessFlags.INHERIT_FDS);
            process.communicate_async(null, null, (_process, result) => {
                let output = '';
                try {
                    output = new TextDecoder().decode(process.communicate_finish(result)[1].toArray());
                } catch (e) {
                    console.warn(`Island: could not read ${OWN}: ${e.message}`);
                }
                // Stopped above, or the island is gone.
                if (this._running !== process)
                    return;
                this._running = null;
                const said = parseOwn(output);
                this._items.get('own').open = said?.open;
                this._show('own', said ? [said] : []);
            });
        } catch (e) {
            console.warn(`Island: could not run ${OWN}: ${e.message}`);
            this._show('own', []);
        }
    }

    _press({key, page}) {
        const {open} = this._items.get(key);
        if (page)
            this._onPress(page);
        else if (open)
            Gio.AppInfo.launch_default_for_uri(open, global.create_app_launch_context(0, -1));
    }

    /** The island takes `width` stage pixels in the middle of the main display (0: it is on another one). */
    leaveRoom(width) {
        const monitor = Main.layoutManager.primaryMonitor;
        this._room = monitor ? (monitor.width - width) / 2 - px(EDGE) - px(GAP) : 0;
        this._fit();
    }

    /** What stands where the island is now fades out, and comes back as it closes. */
    _fit() {
        for (const [side, bar] of [[this._left, Main.panel._leftBox], [this._right, Main.panel._rightBox]]) {
            const items = side._order.filter(({button}) => button.visible);
            const most = howManyFit(items.map(({button}) => button.get_preferred_width(-1)[1]), this._room - this._barRoom(bar), px(GAP));
            items.forEach((item, i) => {
                const fits = i < most;
                if (fits === item.fits)
                    return;
                item.fits = item.button.reactive = item.button.can_focus = fits;
                item.button.ease({opacity: fits ? 255 : 0, duration: dur(150), mode: Clutter.AnimationMode.EASE_OUT_QUAD});
            });
        }
        this._place();
    }

    /** What GNOME's bar has at that end while it is shown. */
    _barRoom(box) {
        return Main.layoutManager.panelBox.translation_y === 0 ? box.width : 0;
    }

    _place() {
        const monitor = Main.layoutManager.primaryMonitor;
        if (!monitor || !this._right)
            return;
        const height = Main.layoutManager.panelBox.height;
        for (const side of [this._left, this._right])
            side.height = height;
        this._left.set_position(monitor.x + px(EDGE) + this._barRoom(Main.panel._leftBox), monitor.y);
        this._right.set_position(monitor.x + monitor.width - px(EDGE) - this._barRoom(Main.panel._rightBox) - this._right.width, monitor.y);
    }

    destroy() {
        this._stop();
        this._running?.force_exit();
        this._running = null;
        this._changed.forEach(id => this._settings.disconnect(id));
        this._daemon.disconnectObject(this);
        for (const actor of [Main.panel._leftBox, Main.panel._rightBox, Main.layoutManager.panelBox])
            actor.disconnectObject(this);
        this._battery.destroy();
        this._left.destroy();
        this._right.destroy();
    }
}
