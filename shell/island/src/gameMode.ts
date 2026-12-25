// @ts-nocheck: written for the island, which is not typed yet
// SPDX-License-Identifier: GPL-3.0-or-later
// Game Mode: while a game is running (a window named as one, see gameRules.ts, or a client of Feral's gamemoded) it switches to the
// performance power mode, turns Do Not Disturb on and applies the Gaming profile, and gives each back when the last game closes;
// it also says when the CPU or GPU runs hot. Off until Settings turn it on. Only what it changed is undone: a mode or profile
// changed by hand meanwhile stays. What it changed is kept in `game-mode-owned`, so a shell crash or logout during a game is
// undone at the next start.
// shortcut: only the installed `niro-control` is run; without it Game Mode does everything but the profile.

import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import Shell from 'gi://Shell';

import * as Main from 'resource:///org/gnome/shell/ui/main.js';

import * as Alerts from './alerts.js';
import {isGameId, shouldWarn} from './gameRules.js';
import {celsius, findCpuTempPath, findGpu} from './sensors.js';

const CHECK_MS = 10 * 1000;
const GAMEMODE = 'com.feralinteractive.GameMode';

function run(args) {
    return new Promise(resolve => {
        try {
            const proc = Gio.Subprocess.new(args, Gio.SubprocessFlags.STDOUT_PIPE | Gio.SubprocessFlags.STDERR_SILENCE | Gio.SubprocessFlags.INHERIT_FDS);
            proc.communicate_utf8_async(null, null, (_p, res) => {
                try {
                    const out = proc.communicate_utf8_finish(res)[1].trim();
                    resolve(proc.get_successful() ? out : null);
                } catch (_e) {
                    resolve(null);
                }
            });
        } catch (_e) {
            resolve(null);
        }
    });
}

export class GameMode {
    /** `post(alert)` shows an island alert; `powerProfiles` is systemControls' PowerProfiles. */
    constructor(settings, notifications, powerProfiles, post) {
        this._settings = settings;
        this._notifications = notifications;
        this._power = powerProfiles;
        this._post = post;
        this._active = false;
        this._clients = 0; // gamemoded's ClientCount
        // What Game Mode changed and owes back: {power: mode to return to, dnd: true, profile: file of the backup to put back}.
        this._own = this._load();
        this._last = null;
        this._timer = 0;
        this._cpu = findCpuTempPath();
        this._gpu = findGpu();
        this._destroyed = false;
        // By hand from Controls, for this session only.
        settings.set_boolean('game-mode-now', false);

        const apps = Shell.AppSystem.get_default();
        this._appsId = apps.connect('app-state-changed', () => this._sync());
        this._settingId = settings.connect('changed::game-mode', () => this._sync());
        this._nowId = settings.connect('changed::game-mode-now', () => this._sync());
        this._watchGamemoded();
        // A crash or logout during a game left claims: give them back (the power mode once its service answers).
        if (Object.keys(this._own).length)
            this._leave();
        this._sync();
    }

    _load() {
        try {
            const own = JSON.parse(this._settings.get_string('game-mode-owned') || '{}');
            return own && typeof own === 'object' ? own : {};
        } catch (_e) {
            return {};
        }
    }

    _save() {
        const text = Object.keys(this._own).length ? JSON.stringify(this._own) : '';
        if (text !== this._settings.get_string('game-mode-owned'))
            this._settings.set_string('game-mode-owned', text);
    }

    /** Follows gamemoded without starting it: its signals say a game came or went, and ClientCount says how many. */
    _watchGamemoded() {
        this._nameId = Gio.bus_watch_name(Gio.BusType.SESSION, GAMEMODE, Gio.BusNameWatcherFlags.NONE,
            () => this._readClients(), () => {
                this._clients = 0;
                this._sync();
            });
        this._signalId = Gio.DBus.session.signal_subscribe(GAMEMODE, GAMEMODE, null, '/com/feralinteractive/GameMode', null,
            Gio.DBusSignalFlags.NONE, (_c, _s, _p, _i, name) => {
                if (name === 'GameRegistered' || name === 'GameUnregistered')
                    this._readClients();
            });
    }

    _readClients() {
        Gio.DBus.session.call(GAMEMODE, '/com/feralinteractive/GameMode', 'org.freedesktop.DBus.Properties', 'Get',
            new GLib.Variant('(ss)', [GAMEMODE, 'ClientCount']), null, Gio.DBusCallFlags.NO_AUTO_START, -1, null, (conn, res) => {
                try {
                    this._clients = conn.call_finish(res).deep_unpack()[0].deep_unpack();
                } catch (_e) {
                    this._clients = 0;
                }
                if (!this._destroyed)
                    this._sync();
            });
    }

    _gameRunning() {
        return this._clients > 0 || Shell.AppSystem.get_default().get_running().some(app => isGameId(app.get_id()));
    }

    _sync() {
        const want = this._settings.get_boolean('game-mode-now') || (this._settings.get_boolean('game-mode') && this._gameRunning());
        if (want === this._active)
            return;
        this._active = want;
        if (want)
            this._enter();
        else
            this._leave();
    }

    _enter() {
        if (this._power.available && this._power.active !== 'performance' && this._power.profiles.includes('performance')) {
            this._own.power = this._power.active;
            this._power.set('performance');
        }
        if (!this._notifications.dnd) {
            this._own.dnd = true;
            this._notifications.dnd = true;
        }
        this._save();
        this._applyProfile();
        this._timer = GLib.timeout_add(GLib.PRIORITY_DEFAULT, CHECK_MS, () => {
            this._check();
            return GLib.SOURCE_CONTINUE;
        });
    }

    async _applyProfile() {
        const before = await run(['niro-control', '--current-profile']);
        if (before === null || !this._active || before.split(' ')[0] === 'gaming')
            return;
        // The backup made before the switch is what to give back (none: nothing changed).
        const backup = await run(['niro-control', '--apply-profile', 'gaming', '--backup-file']);
        if (backup) {
            this._own.profile = backup;
            this._save();
        }
        // Left while it applied: put it back at once.
        if (!this._active)
            this._restoreProfile();
    }

    async _restoreProfile() {
        const back = this._own.profile;
        if (back === undefined)
            return;
        delete this._own.profile;
        this._save();
        // Another profile was chosen during the game: it stays.
        if ((await run(['niro-control', '--current-profile']))?.split(' ')[0] !== 'gaming')
            return;
        // (a claim older than the backup's path is the id of the profile before, '' for none)
        await run(['niro-control', ...(back && !back.startsWith('/') ? ['--apply-profile', back] : ['--restore-backup', back || 'latest'])]);
    }

    _restorePower() {
        if (this._own.power === undefined)
            return;
        if (!this._power.available) {
            // Its service has not answered yet (just after login): try again when it does.
            const id = this._power.connect('changed', () => {
                if (!this._power.available)
                    return;
                this._power.disconnect(id);
                if (!this._destroyed)
                    this._restorePower();
            });
            return;
        }
        if (this._power.active === 'performance')
            this._power.set(this._own.power);
        delete this._own.power;
        this._save();
    }

    _leave() {
        if (this._timer) {
            GLib.source_remove(this._timer);
            this._timer = 0;
        }
        this._restorePower();
        if (this._own.dnd) {
            delete this._own.dnd;
            this._notifications.dnd = false;
        }
        this._save();
        this._restoreProfile();
    }

    async _check() {
        const gpu = await this._gpu?.read();
        const hot = shouldWarn([celsius(this._cpu), gpu?.temp].map(t => t ?? NaN), GLib.get_monotonic_time() / 1000, this._last);
        if (hot === null || !this._active)
            return;
        this._last = GLib.get_monotonic_time() / 1000;
        this._post(Alerts.hot(hot));
    }

    destroy() {
        this._destroyed = true;
        Shell.AppSystem.get_default().disconnect(this._appsId);
        this._settings.disconnect(this._settingId);
        this._settings.disconnect(this._nowId);
        Gio.bus_unwatch_name(this._nameId);
        Gio.DBus.session.signal_unsubscribe(this._signalId);
        this._active = false;
        // Logging out or locking mid-game: the claims stay saved for the next start rather than flipping the lock screen's DND.
        if (!Main.sessionMode.isLocked)
            this._leave();
        else if (this._timer)
            GLib.source_remove(this._timer);
    }
}
