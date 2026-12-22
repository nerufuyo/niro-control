// @ts-nocheck: converted from JavaScript; types are added file by file
// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

// Island: a notch-style island for the GNOME top bar. The extension only draws;
// island-daemon (the Rust daemon) tracks media, timers and system state over D-Bus.

import {Extension} from 'resource:///org/gnome/shell/extensions/extension.js';

import {Controller} from './src/controller.js';
import {releaseIconTheme, setIconDir} from './src/widgets.js';

/** The entry point GNOME Shell loads; everything else hangs off the controller. */
export default class IslandExtension extends Extension {
    /** Icons first: the widgets the controller builds look them up. */
    enable() {
        setIconDir(this.dir.get_child('icons'));
        this._controller = new Controller(this);
    }

    /** For Search: whether the assistant is on. */
    get canAsk() {
        return Boolean(this._controller?._voiceBound);
    }

    /** For Search: opens the assistant ready to type, or asks `text`. False when it is still at work on another request, which it shows instead. */
    ask(text = '') {
        const controller = this._controller;
        if (!this.canAsk || controller._voiceWorking) {
            controller?._reopenVoice();
            return false;
        }
        controller._openVoice({typing: true});
        if (text)
            controller._ask(text);
        return true;
    }

    /** Takes the island down; GNOME also calls this when the screen locks. */
    disable() {
        this._controller?.destroy();
        this._controller = null;
        releaseIconTheme();
    }
}
