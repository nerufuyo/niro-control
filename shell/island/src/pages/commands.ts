// @ts-nocheck: actors and GObject classes, as the other pages are
// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

// Commands run through niro-run, a card each: a ring with how far along it is, its name over when it started or ended, and at the end
// how long it took over "Running", "42%", "Finished" or "Failed", running ones first. Cards sit as the Devices page's do. The tab
// shows while there are any: island-daemon keeps those that ended for an hour.

import Clutter from 'gi://Clutter';
import GLib from 'gi://GLib';
import GObject from 'gi://GObject';
import Pango from 'gi://Pango';
import St from 'gi://St';

import {VERTICAL} from '../compat.js';
import * as Format from '../format.js';
import {commandEnd} from '../pageRules.js';
import {Ring, icon, label} from '../widgets.js';
import {CardGrid, PAGE_TOP, isDense} from './devices.js';
import {Page} from './page.js';

const TICK_MS = 1000;
const RUNNING = [0.37, 0.88, 0.82], FINISHED = [0.19, 0.82, 0.35], FAILED = [1, 0.27, 0.23], STOPPED = [0.6, 0.6, 0.62];

const clock = ms => Format.timeOfDay(GLib.DateTime.new_from_unix_local(Math.floor(ms / 1000)));

const CommandCard = GObject.registerClass(
class CommandCard extends St.BoxLayout {
    _init() {
        super._init({style_class: 'island-device-card', accessible_role: 'list-item'});
        this._ring = new Ring({size: 28, lineWidth: 2.5, trackOpacity: 0.16,
            child: new St.Icon({gicon: icon('island-terminal-symbolic'), icon_size: 12, style: 'color: #ffffff;'})});
        const column = params => new St.BoxLayout({...VERTICAL, style_class: 'island-device-texts', y_align: Clutter.ActorAlign.CENTER, ...params});
        const texts = column({x_expand: true}), end = column({});
        this._name = label('', 'island-device-name');
        this._when = label('', 'island-device-none');
        for (const each of [this._name, this._when]) {
            each.clutter_text.ellipsize = Pango.EllipsizeMode.END;
            texts.add_child(each);
        }
        this._time = label('', 'island-device-level', {x_align: Clutter.ActorAlign.END});
        const status = new St.BoxLayout({style_class: 'island-device-status', x_align: Clutter.ActorAlign.END});
        this._status = label('', 'island-device-connected');
        status.add_child(this._status);
        end.add_child(this._time);
        end.add_child(status);
        for (const child of [this._ring, texts, end])
            this.add_child(child);
    }

    /** Shows `run` (Commands1's `{name, started_ms, ended_ms, percent, code}`) as it is now. */
    update(run) {
        this._run = run;
        const running = run.ended_ms === null, end = commandEnd(run.code);
        this._name.text = run.name;
        this._when.text = running ? `Started ${clock(run.started_ms)}` : `Ended ${clock(run.ended_ms)}`;
        this._status.text = running ? run.percent === null ? 'Running' : `${run.percent}%` : end.status;
        this._ring.color = running ? RUNNING : end.failed ? FAILED : run.code === 0 ? FINISHED : STOPPED;
        this._ring.progress = running ? (run.percent ?? 0) / 100 : 1;
        if (!running && end.failed)
            this.add_style_class_name('low');
        else
            this.remove_style_class_name('low');
        this.tick();
    }

    /** How long it runs now, or ran. */
    tick() {
        const {name, started_ms: started, ended_ms: ended} = this._run;
        this._time.text = Format.duration((ended ?? Date.now()) - started);
        this.accessible_name = [name, this._status.text, this._time.text, this._when.text].join(', ');
    }
});

export const CommandsPage = GObject.registerClass(
class CommandsPage extends Page {
    /** `height` is the expanded island's page height. */
    _init(daemon, {height}) {
        super._init(daemon, {
            style_class: 'island-page island-commands-page',
            layout_manager: new Clutter.BoxLayout({orientation: Clutter.Orientation.VERTICAL}),
            height,
        });
        this.name = 'commands';
        /** Cards by the command's id, in the order island-daemon lists them. */
        this._cards = new Map();
        this._layout = new CardGrid(height - PAGE_TOP);
        this._grid = new St.Viewport({layout_manager: this._layout});
        const scroll = new St.ScrollView({
            style_class: 'island-devices-scroll',
            hscrollbar_policy: St.PolicyType.NEVER,
            vscrollbar_policy: St.PolicyType.EXTERNAL,
            x_expand: true,
            y_expand: true,
        });
        scroll.set_child(this._grid);
        this.add_child(scroll);
        this.watch(['commands'], () => this._update());
        this._update();
    }

    onPageHeight(height) {
        this._layout.height = height - PAGE_TOP;
    }

    get available() {
        return !this.hidden && this._cards.size > 0;
    }

    get relevant() {
        return !this.hidden && (this.daemon.state.commands ?? []).some(run => run.ended_ms === null);
    }

    onActivate() {
        this._tick();
    }

    _tick() {
        this._cards.forEach(card => card.tick());
        this.later('tick', TICK_MS, () => this._tick());
    }

    _update() {
        const runs = this.daemon.state.commands ?? [];
        const had = this._cards.size > 0;
        const ids = new Set(runs.map(({id}) => id));
        for (const [id, card] of this._cards) {
            if (!ids.has(id)) {
                card.destroy();
                this._cards.delete(id);
            }
        }
        runs.forEach((run, index) => {
            let card = this._cards.get(run.id);
            if (!card) {
                card = new CommandCard();
                this._cards.set(run.id, card);
                this._grid.insert_child_at_index(card, index);
            } else if (this._grid.get_child_at_index(index) !== card) {
                this._grid.set_child_at_index(card, index);
            }
            card.update(run);
        });
        if (isDense(runs.length))
            this._grid.add_style_class_name('island-devices-dense');
        else
            this._grid.remove_style_class_name('island-devices-dense');
        this._layout.layout_changed();
        if ((this._cards.size > 0) !== had)
            this.emit('availability-changed');
    }
});
