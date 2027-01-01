// @ts-nocheck: types are added file by file
// SPDX-License-Identifier: GPL-3.0-or-later

// Dictation into the app in front: one press of the shortcut listens, the next writes what was said there.
// island-daemon listens and turns it into text on this computer (Dictation1).

import Clutter from 'gi://Clutter';
import GLib from 'gi://GLib';
import Meta from 'gi://Meta';
import Shell from 'gi://Shell';
import St from 'gi://St';
import * as Main from 'resource:///org/gnome/shell/ui/main.js';

import * as Alerts from './alerts.js';
import * as Format from './format.js';
import {openSetUp} from './voice.js';

const KEY = 'dictation-shortcut';
/** Typed with these held, the words would be shortcuts: waited for, this long at most. */
const {SHIFT_MASK, CONTROL_MASK, MOD1_MASK, MOD4_MASK, SUPER_MASK} = Clutter.ModifierType;
const MODIFIERS = SHIFT_MASK | CONTROL_MASK | MOD1_MASK | MOD4_MASK | SUPER_MASK;
const RELEASE_CHECK_MS = 50;
const RELEASE_CHECKS = 40;

export class Dictation {
    /** `post` and `withdraw` show and take away an alert; `makeRoom` readies the island, and says whether it can be seen. */
    constructor(daemon, settings, writer, {post, withdraw, makeRoom}) {
        this._daemon = daemon;
        this._settings = settings;
        this._writer = writer;
        this._island = {post, withdraw, makeRoom};
        /** Between the press that starts it and the last word written. */
        this._on = false;
        /** The window in front at the press that ends it; none when it stopped by itself. */
        this._target = null;
        this._wait = 0;
        this._listeners = [
            daemon.connect('changed', (_daemon, key) => key === 'dictation' && this._onState()),
            daemon.connect('dictated', (_daemon, text) => this._onHeard(text)),
        ];
        Main.wm.addKeybinding(KEY, settings, Meta.KeyBindingFlags.IGNORE_AUTOREPEAT,
            Shell.ActionMode.NORMAL | Shell.ActionMode.OVERVIEW | Shell.ActionMode.POPUP, () => this._onKey());
    }

    get _shortcut() {
        return Format.shortcutLabel(this._settings.get_strv(KEY)[0] ?? '');
    }

    _onKey() {
        if (!this._on) {
            this._start();
        } else if (!this._target) {
            this._target = global.display.focus_window;
            this._daemon.call('dictation', 'Stop');
        }
    }

    async _start() {
        // Nowhere to show that it listens: it does not.
        if (!this._island.makeRoom())
            return;
        this._on = true;
        this._target = null;
        const {result} = await this._daemon.attempt('dictation', 'Start', JSON.stringify({
            whisper_model: this._settings.get_string('voice-speech-model'),
            language: this._settings.get_string('voice-language'),
        }));
        if (!result && this._on)
            this._fail({error: 'Dictation is not ready', hint: 'Log out and back in to finish the update of Niro.'});
    }

    /** Stops listening and forgets what was said. */
    cancel() {
        if (!this._on)
            return;
        this._end();
        this._daemon.call('dictation', 'Cancel');
    }

    _end() {
        this._on = false;
        if (this._wait)
            GLib.source_remove(this._wait);
        this._wait = 0;
        this._island.withdraw('dictation');
    }

    _fail(state) {
        this._end();
        this._island.post(Alerts.dictationFailed(state, () => openSetUp(state.model, this._shortcut)));
    }

    _onState() {
        const state = this._daemon.state.dictation;
        const busy = state?.phase === 'listening' || state?.phase === 'writing';
        if (!this._on) {
            // Started by an Island that is gone: nobody waits for its words.
            if (busy)
                this._daemon.call('dictation', 'Cancel');
        } else if (busy) {
            this._island.post(Alerts.dictating(state.phase, this._shortcut, () => this.cancel()));
        } else if (state?.phase === 'error') {
            this._fail(state);
            // Put away, or the same one the next time would be no change to tell.
            this._daemon.call('dictation', 'Cancel');
        } else if (!state) {
            this._fail({error: 'Dictation stopped', hint: 'Niro’s background service restarted. Dictate again.'});
        } else if (!this._wait) {
            this._end();
        }
    }

    _onHeard(text) {
        if (!this._on)
            return;
        let left = RELEASE_CHECKS;
        const write = () => {
            const held = global.get_pointer()[2] & MODIFIERS;
            if (held && left-- > 0)
                return GLib.SOURCE_CONTINUE;
            this._wait = 0;
            this._end();
            if (held || !this._writer.write(text, this._target, {line: true})) {
                St.Clipboard.get_default().set_text(St.ClipboardType.CLIPBOARD, text);
                this._island.post(Alerts.dictationCopied());
            }
            return GLib.SOURCE_REMOVE;
        };
        this._wait = GLib.timeout_add(GLib.PRIORITY_DEFAULT, RELEASE_CHECK_MS, write);
    }

    destroy() {
        this.cancel();
        Main.wm.removeKeybinding(KEY);
        this._listeners.forEach(id => this._daemon.disconnect(id));
    }
}
