// @ts-nocheck: converted from JavaScript; types are added file by file
// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

// Client for island-daemon, the Rust service that does the actual work. Each interface's state comes as
// JSON string properties, parsed here into plain objects on `Daemon.state`.

import Gio from 'gi://Gio';
import GLib from 'gi://GLib';

import * as Signals from 'resource:///org/gnome/shell/misc/signals.js';

const BUS_NAME = 'org.niro.island.Daemon';
const OBJECT_PATH = '/org/niro/island/Daemon';

// One island-daemon interface's introspection XML.
const node = (name, body) =>
    `<node><interface name="org.niro.island.${name}">${body}</interface></node>`;

// Each interface, its JSON properties and the `state` keys they map to.
const INTERFACES = {
    media: {
        xml: node('Media1', `
            <method name="PlayPause"/>
            <method name="Next"/>
            <method name="Previous"/>
            <method name="SetPosition"><arg name="position_us" type="x" direction="in"/></method>
            <method name="Raise"/>
            <method name="Choose"><arg name="name" type="s" direction="in"/></method>
            <method name="Dismiss"/>
            <method name="SetLyrics"><arg name="enabled" type="b" direction="in"/></method>
            <method name="ShiftLyrics"><arg name="track" type="s" direction="in"/><arg name="shift_ms" type="x" direction="in"/></method>
            <method name="SetWatching"><arg name="watching" type="b" direction="in"/></method>
            <property name="NowPlaying" type="s" access="read"/>
            <property name="Lyrics" type="s" access="read"/>
            <property name="Players" type="s" access="read"/>`),
        properties: {NowPlaying: 'nowPlaying', Lyrics: 'lyrics', Players: 'players'},
    },
    pomodoro: {
        xml: node('Pomodoro1', `
            <method name="Start"/>
            <method name="Pause"/>
            <method name="Stop"/>
            <method name="Skip"/>
            <method name="Extend"><arg name="minutes" type="u" direction="in"/></method>
            <method name="StartPhase"><arg name="phase" type="s" direction="in"/></method>
            <method name="SetConfig"><arg name="config" type="s" direction="in"/></method>
            <signal name="PhaseFinished"><arg name="finished" type="s"/><arg name="next" type="s"/></signal>
            <property name="State" type="s" access="read"/>
            <property name="Config" type="s" access="read"/>`),
        properties: {State: 'pomodoro', Config: 'pomodoroConfig'},
    },
    todo: {
        xml: node('Todo1', `
            <method name="Add"><arg name="text" type="s" direction="in"/><arg type="t" direction="out"/></method>
            <method name="SetDone"><arg name="id" type="t" direction="in"/><arg name="done" type="b" direction="in"/></method>
            <method name="Rename"><arg name="id" type="t" direction="in"/><arg name="title" type="s" direction="in"/></method>
            <method name="Remove"><arg name="id" type="t" direction="in"/></method>
            <method name="ClearDone"/>
            <property name="Items" type="s" access="read"/>`),
        properties: {Items: 'tasks'},
    },
    shelf: {
        xml: node('Shelf1', `
            <method name="Add"><arg name="uris" type="as" direction="in"/></method>
            <method name="Remove"><arg name="uri" type="s" direction="in"/></method>
            <method name="Clear"/>
            <method name="Refresh"/>
            <property name="Items" type="s" access="read"/>`),
        properties: {Items: 'shelf'},
    },
    convert: {
        xml: node('Convert1', `
            <method name="Offers"><arg name="uri" type="s" direction="in"/><arg type="s" direction="out"/></method>
            <method name="Make"><arg name="uri" type="s" direction="in"/><arg name="what" type="s" direction="in"/><arg type="s" direction="out"/></method>`),
        properties: {},
        // Milliseconds: Make answers once the file is there, and island-daemon gives up sooner (convert.rs).
        timeout: 240_000,
    },
    share: {
        xml: node('Share1', `
            <method name="Start"/>
            <method name="Stop"/>
            <method name="Answer"><arg name="id" type="s" direction="in"/><arg name="allow" type="b" direction="in"/></method>
            <method name="Remove"><arg name="id" type="s" direction="in"/></method>
            <method name="Code"><arg type="s" direction="out"/></method>
            <signal name="Received"><arg name="name" type="s"/></signal>
            <property name="State" type="s" access="read"/>`),
        properties: {State: 'share'},
    },
    niroDevices: {
        xml: node('Devices1', `
            <method name="StartPairing"><arg type="s" direction="out"/></method>
            <method name="CancelPairing"/>
            <method name="Answer"><arg name="allow" type="b" direction="in"/></method>
            <method name="Rename"><arg name="device_id" type="s" direction="in"/><arg name="name" type="s" direction="in"/></method>
            <method name="Forget"><arg name="device_id" type="s" direction="in"/></method>
            <method name="SetConfig"><arg name="device_id" type="s" direction="in"/><arg name="volume" type="u" direction="in"/><arg name="brightness" type="u" direction="in"/><arg name="language" type="s" direction="in"/></method>
            <method name="SetScreen"><arg name="device_id" type="s" direction="in"/><arg name="turn" type="u" direction="in"/><arg name="dim_after_s" type="u" direction="in"/><arg name="dim_to" type="u" direction="in"/><arg name="page_s" type="u" direction="in"/></method>
            <signal name="Button"><arg name="device_id" type="s"/><arg name="id" type="u"/><arg name="action" type="s"/></signal>
            <method name="SetQuiet"><arg name="quiet" type="b" direction="in"/></method>
            <method name="SetWake"><arg name="device_id" type="s" direction="in"/><arg name="on" type="b" direction="in"/></method>
            <method name="SetKind"><arg name="device_id" type="s" direction="in"/><arg name="kind" type="s" direction="in"/><arg name="on" type="b" direction="in"/></method>
            <method name="Face"><arg name="name" type="s" direction="in"/><arg type="u" direction="out"/></method>
            <method name="Notify"><arg name="kind" type="s" direction="in"/><arg name="title" type="s" direction="in"/><arg name="body" type="s" direction="in"/><arg name="urgent" type="b" direction="in"/><arg type="u" direction="out"/></method>
            <property name="Devices" type="s" access="read"/>
            <property name="Pairing" type="s" access="read"/>
            <property name="Request" type="s" access="read"/>`),
        properties: {Devices: 'niroDevices', Pairing: 'niroPairing', Request: 'niroRequest'},
    },
    phone: {
        xml: node('Phone1', `
            <method name="Send"><arg name="phone" type="s" direction="in"/><arg name="message" type="s" direction="in"/></method>
            <method name="Notifications"><arg name="phone" type="s" direction="in"/><arg type="s" direction="out"/></method>
            <method name="StartPairing"><arg name="owner" type="b" direction="in"/><arg type="s" direction="out"/></method>
            <method name="CancelPairing"/>
            <method name="Forget"><arg name="phone" type="s" direction="in"/></method>
            <method name="Mirror"><arg name="phone" type="s" direction="in"/><arg name="on" type="b" direction="in"/></method>
            <method name="SendFile"><arg name="phone" type="s" direction="in"/><arg name="uri" type="s" direction="in"/></method>
            <signal name="Clip"><arg name="text" type="s"/></signal>
            <signal name="Received"><arg name="name" type="s"/></signal>
            <signal name="Sent"><arg name="phone" type="s"/><arg name="name" type="s"/><arg name="error" type="s"/></signal>
            <property name="State" type="s" access="read"/>`),
        properties: {State: 'phones'},
    },
    orca: {
        xml: node('Orca1', `
            <method name="SetWatching"><arg name="watching" type="b" direction="in"/><arg name="page" type="b" direction="in"/></method>
            <property name="Agents" type="s" access="read"/>`),
        properties: {Agents: 'orcaAgents'},
    },
    commands: {
        xml: node('Commands1', `
            <method name="Seen"><arg name="id" type="s" direction="in"/></method>
            <property name="Commands" type="s" access="read"/>`),
        properties: {Commands: 'commands'},
    },
    meeting: {
        xml: node('Meeting1', `
            <method name="Start"><arg name="context" type="s" direction="in"/><arg name="auto" type="b" direction="in"/></method>
            <method name="Stop"/>
            <method name="Ask"><arg name="question" type="s" direction="in"/></method>
            <method name="SetAuto"><arg name="on" type="b" direction="in"/></method>
            <method name="Dismiss"/>
            <property name="State" type="s" access="read"/>`),
        properties: {State: 'meeting'},
    },
    dictation: {
        xml: node('Dictation1', `
            <method name="Start"><arg name="context" type="s" direction="in"/></method>
            <method name="Stop"/>
            <method name="Cancel"/>
            <signal name="Heard"><arg name="text" type="s"/></signal>
            <property name="State" type="s" access="read"/>`),
        properties: {State: 'dictation'},
    },
    clipboard: {
        xml: node('Clipboard1', `
            <method name="AddText"><arg name="text" type="s" direction="in"/><arg name="app_id" type="s" direction="in"/><arg type="t" direction="out"/></method>
            <method name="AddImage"><arg name="png" type="ay" direction="in"/><arg name="app_id" type="s" direction="in"/><arg type="t" direction="out"/></method>
            <method name="AddFiles"><arg name="uris" type="as" direction="in"/><arg name="app_id" type="s" direction="in"/><arg type="t" direction="out"/></method>
            <method name="GetText"><arg name="id" type="t" direction="in"/><arg type="s" direction="out"/></method>
            <method name="Search"><arg name="query" type="s" direction="in"/><arg type="at" direction="out"/></method>
            <method name="Touch"><arg name="id" type="t" direction="in"/></method>
            <method name="SetPinned"><arg name="id" type="t" direction="in"/><arg name="pinned" type="b" direction="in"/></method>
            <method name="Remove"><arg name="id" type="t" direction="in"/></method>
            <method name="Clear"/>
            <property name="Items" type="s" access="read"/>`),
        properties: {Items: 'clipboard'},
    },
    calendar: {
        xml: node('Calendar1', `
            <method name="Add"><arg name="date" type="s" direction="in"/><arg name="text" type="s" direction="in"/><arg type="t" direction="out"/></method>
            <method name="AddTo"><arg name="calendar" type="s" direction="in"/><arg name="date" type="s" direction="in"/><arg name="text" type="s" direction="in"/><arg type="s" direction="out"/></method>
            <method name="Calendars"><arg type="s" direction="out"/></method>
            <method name="Colors"><arg type="s" direction="out"/></method>
            <method name="Parse"><arg name="text" type="s" direction="in"/><arg type="s" direction="out"/></method>
            <method name="Remove"><arg name="id" type="t" direction="in"/></method>
            <method name="MeetingLink"><arg name="source_uid" type="s" direction="in"/><arg name="event_uid" type="s" direction="in"/><arg type="s" direction="out"/></method>
            <property name="Events" type="s" access="read"/>`),
        properties: {Events: 'events'},
    },
    system: {
        xml: node('System1', `
            <signal name="Event"><arg name="event" type="s"/></signal>
            <property name="State" type="s" access="read"/>`),
        properties: {State: 'system'},
    },
    reminders: {
        xml: node('Reminders1', `
            <method name="Add"><arg name="delay_ms" type="t" direction="in"/><arg name="text" type="s" direction="in"/><arg type="t" direction="out"/></method>
            <method name="Dismiss"><arg name="id" type="t" direction="in"/></method>
            <property name="Items" type="s" access="read"/>`),
        properties: {Items: 'reminders'},
    },
    appUsage: {
        xml: node('AppUsage1', `
            <method name="Report">
                <arg name="stretches" type="a(ssxx)" direction="in"/>
            </method>
            <method name="GetStats"><arg name="stats" type="s" direction="out"/></method>
            <method name="Clear"/>`),
        properties: {},
    },
    usage: {
        xml: node('Usage1', `
            <method name="SetConfig"><arg name="config" type="s" direction="in"/></method>
            <method name="Refresh"/>
            <signal name="Alert"><arg name="provider" type="s"/><arg name="window" type="s"/><arg name="percent" type="d"/><arg name="resets_at_ms" type="x"/></signal>
            <property name="Usage" type="s" access="read"/>`),
        properties: {Usage: 'usage'},
    },
    updates: {
        xml: node('Updates1', `
            <method name="SetEnabled"><arg name="enabled" type="b" direction="in"/></method>
            <method name="Check"/>
            <property name="Latest" type="s" access="read"/>`),
        properties: {Latest: 'updates'},
    },
    agents: {
        xml: node('Agents1', `
            <method name="SetHooked"><arg name="provider" type="s" direction="in"/><arg name="on" type="b" direction="in"/></method>
            <method name="Resolve"><arg name="id" type="s" direction="in"/><arg name="decision" type="s" direction="in"/></method>
            <method name="SetPresent"><arg name="present" type="b" direction="in"/></method>
            <signal name="Event"><arg name="event" type="s"/></signal>
            <signal name="Asking"><arg name="request" type="s"/></signal>
            <signal name="Withdrawn"><arg name="id" type="s"/></signal>
            <property name="Agents" type="s" access="read"/>`),
        properties: {Agents: 'agents'},
    },
    assistant: {
        xml: node('Assistant1', `
            <method name="Warm"><arg name="context" type="s" direction="in"/></method>
            <method name="Listen"><arg name="context" type="s" direction="in"/></method>
            <method name="Ask"><arg name="text" type="s" direction="in"/><arg name="context" type="s" direction="in"/></method>
            <method name="Stop"/>
            <method name="End"/>
            <method name="Results"><arg name="step" type="t" direction="in"/><arg name="results" type="s" direction="in"/></method>
            <method name="Cancel"/>
            <method name="NewChat"/>
            <method name="UndoNewChat"/>
            <method name="ClearChat"/>
            <signal name="Level"><arg name="level" type="d"/></signal>
            <signal name="Notice"><arg name="text" type="s"/><arg name="ok" type="b"/></signal>
            <signal name="ModelSwitched"><arg name="provider" type="s"/><arg name="plan" type="s"/><arg name="picked" type="s"/><arg name="used" type="s"/></signal>
            <property name="State" type="s" access="read"/>
            <property name="History" type="s" access="read"/>`),
        properties: {State: 'assistant', History: 'chat'},
    },
};
/** State keys whose property is plain text rather than JSON. */
const PLAIN = new Set(['updates']);

// Signals: `changed` (key) when `state[key]` is new; `appeared` (interface), `running-changed` and `assistant-lost`
// (a request in flight dies) as island-daemon comes and goes; island-daemon's own signals, renamed in `_onSignal`.
export class Daemon extends Signals.EventEmitter {
    /** Makes a proxy per interface and starts island-daemon if needed. */
    constructor() {
        super();
        /** Parsed state; a key is `null` until the daemon has reported it. */
        this.state = {};
        /** The JSON each key last had, to tell a real change from the same value sent again. */
        this._raw = {};
        this._proxies = {};
        /** Calls each proxy awaits; one is disposed only once they are answered (see `destroy`). */
        this._inFlight = new Map();
        this._cancellable = new Gio.Cancellable();

        for (const [name, {xml, properties, timeout}] of Object.entries(INTERFACES)) {
            for (const key of Object.values(properties))
                this.state[key] = null;
            this._connect(name, xml, properties, timeout);
        }
        /** Whether island-daemon is on the bus. */
        this.running = false;
        this._nameWatch = Gio.bus_watch_name(Gio.BusType.SESSION, BUS_NAME, Gio.BusNameWatcherFlags.NONE,
            () => this._setRunning(true), () => this._setRunning(false));
        this.start();
    }

    /** Called by the bus name watcher. */
    _setRunning(running) {
        if (running === this.running)
            return;
        this.running = running;
        this.emit('running-changed');
    }

    /** Starts island-daemon through D-Bus activation if it is not running. */
    start() {
        Gio.DBus.session.call(
            'org.freedesktop.DBus', '/org/freedesktop/DBus', 'org.freedesktop.DBus',
            'StartServiceByName', new GLib.Variant('(su)', [BUS_NAME, 0]), null,
            Gio.DBusCallFlags.NONE, -1, this._cancellable,
            (connection, result) => {
                try {
                    connection.call_finish(result);
                } catch (e) {
                    if (!e.matches(Gio.IOErrorEnum, Gio.IOErrorEnum.CANCELLED))
                        console.warn(`Island: could not start island-daemon: ${e.message}`);
                }
            });
    }

    /** Makes the proxy for interface `name` and keeps its `properties` mirrored in `state`. */
    _connect(name, xml, properties, timeout = -1) {
        const DaemonProxy = Gio.DBusProxy.makeProxyWrapper(xml);
        // The proxy is created even while island-daemon is not running, and picks up
        // its state whenever it appears (or restarts).
        new DaemonProxy(Gio.DBus.session, BUS_NAME, OBJECT_PATH, (proxy, error) => {
            if (error) {
                if (!error.matches(Gio.IOErrorEnum, Gio.IOErrorEnum.CANCELLED))
                    console.warn(`Island: could not create the ${name} proxy: ${error.message}`);
                return;
            }
            proxy.set_default_timeout(timeout);
            this._proxies[name] = proxy;

            const refresh = () => {
                for (const [property, key] of Object.entries(properties))
                    this._update(key, proxy[property]);
            };
            // Only what changed: NowPlaying changing many times a song should not re-read the lyrics. Its
            // names only (`unpack`, not `deep_unpack`): the values, large JSON, are read once, below.
            proxy.connect('g-properties-changed', (_proxy, changed, invalidated) => {
                for (const property of [...Object.keys(changed.unpack()), ...invalidated]) {
                    if (property in properties)
                        this._update(properties[property], proxy[property]);
                }
            });
            // The daemon restarted (or stopped): re-read everything.
            proxy.connect('notify::g-name-owner', refresh);
            proxy.connect('notify::g-name-owner', () => {
                if (proxy.g_name_owner)
                    this.emit('appeared', name);
            });
            // Whatever it was doing for the voice assistant is lost with it; not when it first starts.
            if (name === 'assistant') {
                let owner = proxy.g_name_owner;
                proxy.connect('notify::g-name-owner', () => {
                    const was = owner;
                    owner = proxy.g_name_owner;
                    if (was && was !== owner)
                        this.emit('assistant-lost');
                });
            }
            proxy.connect('g-signal', (_proxy, _sender, signal, parameters) =>
                this._onSignal(name, signal, parameters.deep_unpack()));
            refresh();
            if (proxy.g_name_owner)
                this.emit('appeared', name);
        }, this._cancellable, Gio.DBusProxyFlags.DO_NOT_AUTO_START_AT_CONSTRUCTION);
    }

    /** Keeps what it would tell (changes, signals) until `release`: Island, being built a part at a time, has
     * listeners still to connect, and each must hear the first state as it would have. */
    hold() {
        this._held ??= [];
    }

    /** Tells everything kept since `hold`, in order. */
    release() {
        const held = this._held ?? [];
        this._held = null;
        for (const args of held)
            this.emit(...args);
    }

    /** Emits now, or keeps it while held. */
    emit(...args) {
        if (!this._held)
            return super.emit(...args);
        // A key changed twice meanwhile is told once: its state is the latest anyway.
        if (args[0] !== 'changed' || !this._held.some(([name, key]) => name === 'changed' && key === args[1]))
            this._held.push(args);
        return undefined;
    }

    /** Parses a property's new JSON into `state[key]`. */
    _update(key, json) {
        // island-daemon may send a value again unchanged; nobody needs to hear it twice.
        if (key in this._raw && this._raw[key] === json)
            return;
        this._raw[key] = json;
        let value = null;
        try {
            // Updates1's Latest is a bare version ("1.5.1"), not JSON.
            value = !json ? null : PLAIN.has(key) ? json : JSON.parse(json);
        } catch (e) {
            console.warn(`Island: invalid ${key} from island-daemon: ${e.message}`);
        }
        this.state[key] = value;
        this.emit('changed', key);
    }

    /** Passes a D-Bus signal on under its Island name. */
    _onSignal(name, signal, args) {
        switch (signal) {
        case 'PhaseFinished':
            this.emit('pomodoro-finished', ...args);
            break;
        case 'Button':
            this.emit('device-button', ...args);
            break;
        case 'Level':
            this.emit('voice-level', args[0]);
            break;
        case 'Notice':
            this.emit('assistant-notice', args[0], args[1]);
            break;
        case 'ModelSwitched':
            this.emit('model-switched', ...args);
            break;
        case 'Withdrawn':
            this.emit('agent-withdrawn', args[0]);
            break;
        case 'Asking':
            try {
                this.emit('agent-asking', JSON.parse(args[0]));
            } catch (e) {
                console.warn(`Island: invalid permission request: ${e.message}`);
            }
            break;
        case 'Alert':
            this.emit('usage-alert', ...args);
            break;
        case 'Received':
            // Share1's or Phone1's: a file from a phone, by QR code or over its own link.
            this.emit('phone-received', args[0]);
            break;
        case 'Sent':
            this.emit('phone-sent', ...args);
            break;
        case 'Clip':
            // Phone1's: text copied on a phone (sent to GNOME Shell alone).
            this.emit('phone-clip', args[0]);
            break;
        case 'Heard':
            this.emit('dictated', args[0]);
            break;
        case 'Event':
            try {
                // System1's and Agents1's: the computer, or an AI agent that needs you or is done.
                this.emit(name === 'agents' ? 'agent-event' : 'system-event', JSON.parse(args[0]));
            } catch (e) {
                console.warn(`Island: invalid ${name} event: ${e.message}`);
            }
            break;
        }
    }

    /** Calls `method` on interface `name`. Failures are logged, not thrown, as callers can rarely do better. */
    call(name, method, ...args) {
        return this.attempt(name, method, ...args).then(({result}) => result);
    }

    /** Adds an event to `calendar` (see Calendar1.AddTo); [where it went], or null if refused. An island-daemon from
     * before AddTo (Island updated, island-daemon not yet restarted) keeps it in Island's own instead. */
    async addEvent(calendar, date, text) {
        const {result, unknownMethod} = await this.attempt('calendar', 'AddTo', calendar, date, text);
        // Only for an island-daemon without AddTo: one slow to answer may still add it, and it would show twice.
        if (!unknownMethod)
            return result;
        return await this.call('calendar', 'Add', date, text) ? [''] : null;
    }

    /** As `call`, with why it failed: {result, error}; `error` is island-daemon's own message when it refused. */
    attempt(name, method, ...args) {
        return this._attempt(name, method, args, false);
    }

    /** As `attempt`, logging nothing: for a call whose refusal is an answer (Parse, on a line with no title). */
    attemptQuietly(name, method, ...args) {
        return this._attempt(name, method, args, true);
    }

    _attempt(name, method, args, quiet) {
        const proxy = this._proxies[name];
        if (!proxy)
            return Promise.resolve({result: null, error: null});
        return new Promise(resolve => {
            try {
                proxy[`${method}Remote`](...args, (result, error) => {
                    this._settle(proxy);
                    // Sent as Island went (SetWatching(false) from the Music page): island-daemon has it; nobody waits.
                    if (this._destroyed) {
                        resolve({result: null, error: null});
                        return;
                    }
                    if (error && !quiet)
                        console.warn(`Island: ${method} failed: ${error.message}`);
                    // island-daemon's own words: why it would not (Failed), or what was wrong with what it was asked (InvalidArgs).
                    const name = error ? Gio.DBusError.get_remote_error(error) : null;
                    const refused = ['org.freedesktop.DBus.Error.Failed', 'org.freedesktop.DBus.Error.InvalidArgs'].includes(name);
                    // "GDBus.Error:org.freedesktop.DBus.Error.Failed: <island-daemon's words>"
                    resolve({result: error ? null : result, error: refused ? error.message.replace(/^GDBus\.Error:[\w.]+:\s*/, '') : null,
                        unknownMethod: name === 'org.freedesktop.DBus.Error.UnknownMethod'});
                });
                this._inFlight.set(proxy, (this._inFlight.get(proxy) ?? 0) + 1);
            } catch (e) {
                // Arguments that do not fit the method's signature.
                console.warn(`Island: ${method} failed: ${e.message}`);
                resolve({result: null, error: null});
            }
        });
    }

    /** One call on `proxy` was answered; a proxy left over from `destroy` goes with its last. */
    _settle(proxy) {
        const left = (this._inFlight.get(proxy) ?? 1) - 1;
        if (left > 0) {
            this._inFlight.set(proxy, left);
            return;
        }
        this._inFlight.delete(proxy);
        if (this._destroyed)
            proxy.run_dispose();
    }

    /** Cancels pending calls and drops the proxies. */
    destroy() {
        this._destroyed = true;
        // Tell no one about changes made while tearing down.
        this.disconnectAll();
        this._cancellable.cancel();
        Gio.bus_unwatch_name(this._nameWatch);
        // A call still out reads its answer from its proxy: that one goes with the answer (`_settle`).
        for (const proxy of Object.values(this._proxies)) {
            if (!this._inFlight.has(proxy))
                proxy.run_dispose();
        }
        this._proxies = {};
    }
}
