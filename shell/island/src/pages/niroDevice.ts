// @ts-nocheck: converted from JavaScript; types are added file by file
// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

// The Niro Devices page: the phones paired with this Niro, a card each: whether it is here, its battery, network, memory and
// storage, what it plays, its newest notifications, and its screen in a window (one per phone, as many at once as there are).
// Add one by a code to scan, forget one. The code is only handed over once, by `StartPairing`, so it is kept here while it lasts.
// Off until its switch in Settings is on. It changes only as island-daemon's state does.

import Clutter from 'gi://Clutter';
import GObject from 'gi://GObject';
import Pango from 'gi://Pango';
import St from 'gi://St';

import {VERTICAL} from '../compat.js';
import {noteLine, phoneMedia, phoneStatus, phoneSystem, phoneWatch} from '../niroDeviceRules.js';
import {GREETING_MS, baseMood, greetingFor, summarize} from '../niroMascotRules.js';
import {SlimeView} from '../slimeView.js';
import {iconButton, label, pillButton, wrapFixedLines} from '../widgets.js';
import {PhoneCode} from './phone.js';
import {Page} from './page.js';

/** Niro's size beside the list, in CSS pixels. */
const SLIME_SIZE = 108;
/** As tall as the other tall pages: its list scrolls, the pairing code beside it never does. */
const NIRO_HEIGHT = 176;
/** The code's most: the page without its 6 px above, three pixels a module at 100%. */
const CODE_HEIGHT = NIRO_HEIGHT - 6;
/** A phone's newest notifications on its card; the rest are on the Notifications page. */
const NOTES_SHOWN = 1;

export const NiroDevicePage = GObject.registerClass(
class NiroDevicePage extends Page {
    /** `height` is the expanded island's page height; this page is taller. */
    _init(daemon, {height}) {
        super._init(daemon, {
            style_class: 'island-page island-nd-page',
            layout_manager: new Clutter.BoxLayout({orientation: Clutter.Orientation.VERTICAL}),
            height: Math.max(height, NIRO_HEIGHT),
        });
        this.name = 'niro';
        /** What `StartPairing` returned while the code is open (`{rows, code}`); it is not in any property. */
        this._code = null;
        /** Each phone's notifications as last asked for, by id: `{news, list}`. */
        this._notes = new Map();
        /** Why a phone's window did not open, by id, until it is tried again. */
        this._errors = new Map();
        this._sharing = false;
        this._shown = '';

        // Niro the slime beside the list: it shows the mood of what is paired, and boings when it is poked.
        this._slime = new SlimeView(SLIME_SIZE, {mood: 'curious'});
        this._slime.y_align = Clutter.ActorAlign.END;
        this._summary = null;
        this._greeting = null;
        const column = new St.BoxLayout({...VERTICAL, style_class: 'island-nd', x_expand: true, y_expand: true});
        const header = new St.BoxLayout({style_class: 'island-nd-header'});
        header.add_child(label('Niro Devices', 'island-nd-title', {x_expand: true}));
        // The owner's phone gets this computer's own things (screen, servers, clipboard); a guest's, none of them.
        this._guest = pillButton('Add a guest', 'island-pill-small', () => this._toggle(false));
        this._action = pillButton('Add my phone', 'island-pill-small', () => this._toggle(true));
        header.add_child(this._guest);
        header.add_child(this._action);
        column.add_child(header);

        this._list = new St.BoxLayout({...VERTICAL, style_class: 'island-nd-list'});
        const scroll = new St.ScrollView({
            style_class: 'island-nd-scroll',
            hscrollbar_policy: St.PolicyType.NEVER,
            vscrollbar_policy: St.PolicyType.EXTERNAL,
            x_expand: true,
            y_expand: true,
        });
        scroll.set_child(this._list);
        column.add_child(scroll);
        const row = new St.BoxLayout({style_class: 'island-nd-row-of', x_expand: true, y_expand: true});
        this._corner = new St.Bin({style_class: 'island-nd-slime', child: this._slime, y_align: Clutter.ActorAlign.END});
        row.add_child(this._corner);
        // The code takes Niro's place beside the list, whole: in the list it was taller than what shows, and half a code cannot be scanned.
        this._codeView = new PhoneCode({height: CODE_HEIGHT, accessibleName: 'Code to pair a phone'});
        this._codeView.hide();
        row.add_child(this._codeView);
        row.add_child(column);
        this.add_child(row);

        this._slime.paused = true;
        this.watch(['phones'], () => this._update());
        this._update();
    }

    get relevant() {
        return Boolean(this.daemon.state.phones?.pairing);
    }

    /** While the screen is shared, what others write stays out of sight. */
    set sharing(sharing) {
        this._sharing = sharing;
        this._update();
    }

    onActivate() {
        this._slime.paused = false;
        this._update();
    }

    /** Off screen, the slime holds still and costs nothing. */
    onDeactivate() {
        this._slime.paused = true;
    }

    /** Its mood, from what is paired: a short greeting first when something just changed. */
    _feelings() {
        // Before island-daemon said: the phones it then lists are not new.
        if (!this.daemon.state.phones)
            return;
        const facts = summarize(this.daemon.state.phones);
        const greeting = greetingFor(this._summary, facts);
        this._summary = facts;
        if (greeting) {
            this._greeting = greeting;
            this.later('greeting', GREETING_MS, () => {
                this._greeting = null;
                this._slime.mood = baseMood(this._summary);
            }, {keep: true});
        }
        this._slime.mood = this._greeting ?? baseMood(facts);
    }

    /** Add the owner's phone or a guest's, or give the code up. */
    async _toggle(owner) {
        if (this.daemon.state.phones?.pairing) {
            await this.daemon.call('phone', 'CancelPairing');
            return;
        }
        this._owner = owner;
        // A method's out arguments come back as an array: the code, as JSON, is its first. Said once.
        const {result, error} = await this.daemon.attempt('phone', 'StartPairing', owner);
        if (this._destroyed)
            return;
        this._code = result ? JSON.parse(result[0]) : null;
        this._codeError = result ? null : error ?? 'Could not make a code: is Island’s service running?';
        this._update();
    }

    /** Opens the phone's screen in a window, or closes it. */
    async _mirror(phone) {
        this._errors.delete(phone.id);
        const {error} = await this.daemon.attempt('phone', 'Mirror', phone.id, !phone.mirroring);
        if (this._destroyed)
            return;
        if (error)
            this._errors.set(phone.id, error);
        this._update();
    }

    /** Asks for a phone's notifications when they changed, while the page is on screen. */
    async _read({id, news}) {
        if (!this.active || this._notes.get(id)?.news === news)
            return;
        this._notes.set(id, {news, list: this._notes.get(id)?.list ?? []});
        const result = await this.daemon.call('phone', 'Notifications', id);
        if (this._destroyed || !result || this._notes.get(id)?.news !== news)
            return;
        this._notes.set(id, {news, list: JSON.parse(result[0])});
        this._update();
    }

    /** What a phone's card says. */
    _view(phone) {
        const list = phone.notifications ? this._notes.get(phone.id)?.list ?? [] : [];
        const more = phone.notifications - NOTES_SHOWN;
        const notes = list.slice(0, NOTES_SHOWN).map(noteLine);
        if (more > 0 && notes.length)
            notes.push(`${more} more`);
        return {
            id: phone.id,
            name: `${phone.name} · ${phone.owner ? 'Owner' : 'Guest'}`,
            online: phone.connected,
            status: phoneStatus(phone),
            system: phoneSystem(phone),
            watch: phoneWatch(phone),
            media: this._sharing ? '' : phoneMedia(phone),
            playing: Boolean(phone.media?.playing),
            notes: this._sharing && notes.length ? [`${phone.notifications} notifications, hidden while sharing`] : notes,
            mirroring: phone.mirroring,
            error: this._errors.get(phone.id) ?? null,
        };
    }

    /** Rebuilt only when what it shows changed, so a button under the pointer is not replaced each time. */
    _update() {
        const {phones = [], pairing = false, servers = []} = this.daemon.state.phones ?? {};
        if (!pairing)
            this._code = null;
        else
            this._codeError = null;
        phones.forEach(phone => this._read(phone));
        const views = phones.map(phone => this._view(phone));
        this._feelings();
        const shown = JSON.stringify([views, pairing, this._code, this._codeError, servers]);
        if (shown === this._shown)
            return;
        this._shown = shown;

        this._action.label = pairing ? 'Cancel' : 'Add my phone';
        this._guest.visible = !pairing;
        this._codeView.visible = Boolean(this._code);
        this._corner.visible = !this._code;
        if (this._code)
            this._codeView.rows = this._code.rows;
        this._list.destroy_all_children();
        if (pairing)
            this._list.add_child(this._codeCard());
        if (this._codeError)
            this._list.add_child(this._text(this._codeError, 'island-nd-error'));
        for (const view of views) {
            this._list.add_child(this._phoneCard(view));
            if (view.watch)
                this._list.add_child(this._watchCard(view.watch));
        }
        if (!phones.length && !pairing) {
            this._list.add_child(this._text('No phone yet. Install the Niro Control app on your phones and add each one: their status, ' +
                'notifications and screens show here.', 'island-nd-note'));
        }
        // The servers in ~/.config/niro-control/servers.json, read every minute (island-daemon's servers.rs).
        if (servers.length)
            this._list.add_child(this._text('Servers', 'island-nd-hint'));
        for (const server of servers)
            this._list.add_child(this._serverCard(server));
    }

    /** A server: green when its reading is fine, amber when something is nearly full, red when unreachable. */
    _serverCard(server) {
        const state = !server.ok ? ' down' : server.warn ? ' warn' : ' online';
        const card = new St.BoxLayout({style_class: `island-nd-row${state}`});
        card.add_child(new St.Widget({style_class: 'island-nd-dot', y_align: Clutter.ActorAlign.START}));
        const words = new St.BoxLayout({...VERTICAL, style_class: 'island-nd-words', x_expand: true, y_align: Clutter.ActorAlign.CENTER});
        words.add_child(this._line(server.name, 'island-nd-name'));
        words.add_child(this._text(server.line, 'island-nd-note-line'));
        card.add_child(words);
        return card;
    }

    /** One line of text, cut at the card's edge. */
    _line(text, styleClass = 'island-nd-hint') {
        const line = label(text, styleClass, {x_expand: true});
        line.clutter_text.ellipsize = Pango.EllipsizeMode.END;
        return line;
    }

    /** Text over as many lines as it needs. */
    _text(text, styleClass) {
        const words = label(text, styleClass, {x_expand: true});
        wrapFixedLines(words);
        return words;
    }

    /** What to do with the code beside it. */
    _codeCard() {
        const card = new St.BoxLayout({style_class: 'island-nd-card island-nd-pair'});
        if (!this._code) {
            // The code is handed over once; after the island restarted, a new one is the way.
            card.add_child(this._line('A code is open, but it is not shown here. Cancel, then add again.'));
            return card;
        }
        const steps = new St.BoxLayout({...VERTICAL, style_class: 'island-nd-steps', x_expand: true, y_align: Clutter.ActorAlign.CENTER});
        for (const step of ['Same Wi-Fi as this computer, with the Niro Control app installed', 'Scan the code with the camera',
            this._owner ? 'Your own phone: it gets this computer’s screen, servers and clipboard'
                : 'A guest’s phone: its notifications show here; it gets nothing of this computer’s'])
            steps.add_child(this._text(step, 'island-nd-hint'));
        // Another computer named alike can't pass for this one: its digits differ.
        steps.add_child(this._text(`Tap Pair only if the phone shows ${this._code.code}`, 'island-nd-name'));
        card.add_child(steps);
        return card;
    }

    /** The watch a phone has: whether it is on it, and its battery. */
    _watchCard(watch) {
        const card = new St.BoxLayout({style_class: `island-nd-row${watch.online ? ' online' : ''}`});
        card.add_child(new St.Widget({style_class: 'island-nd-dot', y_align: Clutter.ActorAlign.START}));
        const words = new St.BoxLayout({...VERTICAL, style_class: 'island-nd-words', x_expand: true, y_align: Clutter.ActorAlign.CENTER});
        words.add_child(this._line(watch.name, 'island-nd-name'));
        words.add_child(this._line(watch.status));
        card.add_child(words);
        return card;
    }

    /** A phone: how it is, what it plays and shows, its screen, and a way to forget it. */
    _phoneCard(view) {
        const card = new St.BoxLayout({style_class: `island-nd-row${view.online ? ' online' : ''}`});
        card.add_child(new St.Widget({style_class: 'island-nd-dot', y_align: Clutter.ActorAlign.START}));
        const words = new St.BoxLayout({...VERTICAL, style_class: 'island-nd-words', x_expand: true, y_align: Clutter.ActorAlign.CENTER});
        words.add_child(this._line(view.name, 'island-nd-name'));
        words.add_child(this._line(view.status));
        if (view.system)
            words.add_child(this._line(view.system));
        if (view.media)
            words.add_child(this._line(`♪ ${view.media}`));
        for (const note of view.notes)
            words.add_child(this._line(note, 'island-nd-note-line'));
        if (view.error)
            words.add_child(this._text(view.error, 'island-nd-error'));
        card.add_child(words);

        const buttons = new St.BoxLayout({style_class: 'island-nd-buttons', y_align: Clutter.ActorAlign.START});
        if (view.media) {
            buttons.add_child(iconButton(view.playing ? 'island-pause-symbolic' : 'island-play-symbolic', 'island-nd-forget',
                () => this.daemon.call('phone', 'Send', view.id, JSON.stringify({t: 'media-cmd', do: view.playing ? 'pause' : 'play'})),
                {size: 12, accessibleName: `${view.playing ? 'Pause' : 'Play'} on ${view.name}`}));
        }
        const mirror = pillButton(view.mirroring ? 'Close screen' : 'Mirror', 'island-pill-small', () => this._mirror(view));
        mirror.accessible_name = view.mirroring ? `Close the screen of ${view.name}` : `Show the screen of ${view.name} in a window`;
        buttons.add_child(mirror);
        buttons.add_child(iconButton('island-close-symbolic', 'island-nd-forget',
            () => this.daemon.call('phone', 'Forget', view.id), {size: 12, accessibleName: `Forget ${view.name}`}));
        card.add_child(buttons);
        return card;
    }
});
