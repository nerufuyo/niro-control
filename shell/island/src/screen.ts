// @ts-nocheck: converted from JavaScript; types are added file by file
// SPDX-License-Identifier: GPL-3.0-or-later

// The assistant's eyes and hands: a screenshot for the AI, then clicks, scrolling and keys through virtual
// devices. Allowed once per request; moving the mouse takes control back. The idea follows Freefall
// (github.com/walidboulanouar/freefall); no code of it is used here.

import Clutter from 'gi://Clutter';
import GdkPixbuf from 'gi://GdkPixbuf';
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import Shell from 'gi://Shell';
import * as Main from 'resource:///org/gnome/shell/ui/main.js';

import {LOOK_EDGE, failed, keysyms, screenCard, toStage} from './actionRules.js';
import {isTerminal} from './clipboard.js';
import {clutterBackend} from './compat.js';

/** Time (ms) for the island to close and a window to draw before its picture is taken. */
const SETTLE_MS = 700;
/** For the pointer to arrive before a press, and for the app to take what was done. */
const MOVE_MS = 80;
const ACT_MS = 200;
/** Further than this (px) from where it was left, the pointer was moved by the user. */
const TAKEOVER_PX = 4;
const SCROLL = {
    up: Clutter.ScrollDirection.UP, down: Clutter.ScrollDirection.DOWN,
    left: Clutter.ScrollDirection.LEFT, right: Clutter.ScrollDirection.RIGHT,
};

/** Where island-daemon reads the picture from, and deletes it (see agent.rs). */
const picturePath = () => GLib.build_filenamev([GLib.get_user_runtime_dir(), 'niro-screen.png']);

export class ScreenControl {
    // `keyboard` is the clipboard history's virtual one, `writer` the TextWriter that types for `write`.
    constructor(keyboard, writer) {
        this._keyboard = keyboard;
        this._writer = writer;
        this._pointer = null;
        this._timeouts = new Set();
        this.end();
    }

    /** The request is over: the next one asks again. */
    end() {
        this._permit = null;
        this._stopped = false;
        /** Stage pixels per picture pixel; 0 until something was seen. */
        this._factor = 0;
        /** Where the pointer was left, to tell when the user moves it. */
        this._at = null;
    }

    /** The screenshot, written for island-daemon. `decide` asks the user; `close` puts the island away. */
    async look(decide, close) {
        if (Main.sessionMode.isLocked)
            return failed('the screen is locked');
        this._permit ??= decide(screenCard(GLib.uuid_string_random())).then(answer => answer === true);
        const permit = this._permit;
        if (!await permit)
            return failed('the user did not allow screen control: do not try again, answer without it');
        if (this._permit !== permit)
            return failed('the request ended');
        const taken = this._takenOver();
        if (taken)
            return failed(taken);
        // Made now: a new device joins the seat a moment later, and drops its first events.
        this._pointer ??= clutterBackend().get_default_seat().create_virtual_device(Clutter.InputDeviceType.POINTER_DEVICE);
        close();
        await this._sleep(SETTLE_MS);
        const [width, height] = await this._capture(picturePath());
        // (moved while the picture was taken: `_at` below would forget it, and the next click would go through)
        const moved = this._takenOver();
        if (moved)
            return failed(moved);
        this._factor = global.stage.width / width;
        this._at = global.get_pointer().slice(0, 2);
        return `screenshot ${width}×${height} attached: give x and y in its pixels`;
    }

    async _capture(path) {
        const stream = Gio.File.new_for_path(path).replace(null, false, Gio.FileCreateFlags.PRIVATE, null);
        const shot = new Shell.Screenshot();
        await new Promise((resolve, reject) => shot.screenshot(false, stream, (_shot, result) => {
            try {
                shot.screenshot_finish(result);
                resolve();
            } catch (e) {
                reject(e);
            }
        }));
        stream.close(null);
        let [, width, height] = GdkPixbuf.Pixbuf.get_file_info(path);
        if (Math.max(width, height) > LOOK_EDGE) {
            const small = GdkPixbuf.Pixbuf.new_from_file_at_scale(path, LOOK_EDGE, LOOK_EDGE, true);
            small.savev(path, 'png', [], []);
            [width, height] = [small.get_width(), small.get_height()];
        }
        return [width, height];
    }

    // Why nothing may be pressed now, or null.
    _refusal() {
        if (!this._factor)
            return 'look at the screen first';
        if (Main.sessionMode.isLocked)
            return 'the screen is locked';
        // Password prompts, system dialogs, menus of the shell and the overview are the user's alone.
        if (Main.modalCount > 0)
            return 'a system dialog, menu or the overview is open: only the user may use it';
        return this._takenOver();
    }

    _takenOver() {
        if (this._at) {
            const [x, y] = global.get_pointer();
            this._stopped ||= Math.abs(x - this._at[0]) > TAKEOVER_PX || Math.abs(y - this._at[1]) > TAKEOVER_PX;
        }
        return this._stopped ? 'the user moved the mouse and took over: stop here and tell them what was done' : null;
    }

    // Whether a window is what a press at stage point `at` would reach.
    _onWindow(at) {
        const actor = global.stage.get_actor_at_pos(Clutter.PickMode.REACTIVE, ...at);
        return !!actor && (global.window_group.contains(actor) || global.top_window_group.contains(actor));
    }

    // Puts the pointer on picture point (x, y), which must be on a window: the shell's own parts (the top bar,
    // dock, island and its Run buttons) are never clicked. Returns why not, or null.
    async _moveTo(x, y) {
        const at = toStage(x, y, this._factor, global.stage.width, global.stage.height);
        if (!at)
            return 'x and y are not on the screenshot';
        const elsewhere = 'no window there: the top bar, dock, island and notifications are not yours to click, use your actions';
        if (!this._onWindow(at))
            return elsewhere;
        // Pressed only where the pointer is seen to be: a new device's first motion can land elsewhere.
        for (let tries = 0; tries < 2; tries++) {
            this._pointer.notify_absolute_motion(GLib.get_monotonic_time(), ...at);
            await this._sleep(MOVE_MS);
            const [px, py] = global.get_pointer();
            this._at = [px, py];
            if (Math.abs(px - at[0]) <= TAKEOVER_PX && Math.abs(py - at[1]) <= TAKEOVER_PX)
                return this._refusal() ?? (this._onWindow(at) ? null : elsewhere);
        }
        return 'the pointer did not get there: look again';
    }

    async click({x, y, command}) {
        const why = this._refusal() ?? await this._moveTo(x, y);
        if (why)
            return failed(why);
        const button = command === 'right' ? Clutter.BUTTON_SECONDARY : Clutter.BUTTON_PRIMARY;
        for (let i = 0; i < (command === 'double' ? 2 : 1); i++) {
            this._pointer.notify_button(GLib.get_monotonic_time(), button, Clutter.ButtonState.PRESSED);
            this._pointer.notify_button(GLib.get_monotonic_time(), button, Clutter.ButtonState.RELEASED);
        }
        await this._sleep(ACT_MS);
    }

    async scroll({x, y, command, level}) {
        if (!(command in SCROLL))
            return failed('scroll up, down, left or right');
        const why = this._refusal() ?? await this._moveTo(x, y);
        if (why)
            return failed(why);
        const notches = Math.min(Math.max(Math.round(level) || 3, 1), 30);
        for (let i = 0; i < notches; i++)
            this._pointer.notify_discrete_scroll(GLib.get_monotonic_time(), SCROLL[command], Clutter.ScrollSource.WHEEL);
        await this._sleep(ACT_MS);
    }

    // The window keys would reach, never a terminal: what is typed there runs, and commands go through Run.
    _keyWindow() {
        const window = global.display.focus_window;
        const focus = global.stage.get_key_focus();
        if (!window || (focus && focus !== global.stage))
            return [null, 'no window has the keyboard: click in one first'];
        if (isTerminal(window))
            return [null, 'nothing is typed into a terminal: use run for commands'];
        return [window, null];
    }

    async press({keys}) {
        const [, unreachable] = this._keyWindow();
        const why = this._refusal() ?? unreachable;
        if (why)
            return failed(why);
        const syms = keysyms(keys);
        if (!syms)
            return failed(`${keys} is not a key you may press`);
        // shortcut: by keysym, so letters need a Latin layout; key codes as in clipboard.ts if that matters.
        for (const sym of syms)
            this._keyboard.notify_keyval(GLib.get_monotonic_time(), sym, Clutter.KeyState.PRESSED);
        for (const sym of syms.reverse())
            this._keyboard.notify_keyval(GLib.get_monotonic_time(), sym, Clutter.KeyState.RELEASED);
        await this._sleep(ACT_MS);
    }

    async type({text}) {
        const [window, unreachable] = this._keyWindow();
        const why = this._refusal() ?? unreachable;
        if (why)
            return failed(why);
        if (typeof text !== 'string' || !text || !this._writer.write(text, window))
            return failed('nothing was typed');
        await this._sleep(ACT_MS);
    }

    _sleep(ms) {
        return new Promise(resolve => {
            const id = GLib.timeout_add(GLib.PRIORITY_DEFAULT, ms, () => {
                this._timeouts.delete(id);
                resolve();
                return GLib.SOURCE_REMOVE;
            });
            this._timeouts.add(id);
        });
    }

    /** Stops what waits and frees the virtual pointer. */
    destroy() {
        this.end();
        this._timeouts.forEach(id => GLib.source_remove(id));
        this._timeouts.clear();
        this._pointer?.run_dispose();
        this._pointer = null;
    }
}
