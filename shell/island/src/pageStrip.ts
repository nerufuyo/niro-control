// @ts-nocheck: actors and GObject classes, as the pages are
// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

// Every page of the open island as an icon in one row, at the bottom of a card and of a page in full: one press goes to any of them.
// The page on show is lit, a dot tells that something new waits, and a scroll over it turns the pages.

import Clutter from 'gi://Clutter';
import GObject from 'gi://GObject';
import St from 'gi://St';

import {TILES} from './cardRules.js';
import {icon} from './widgets.js';

export const PageStrip = GObject.registerClass({
    Signals: {
        // An icon was pressed: its page's name.
        'picked': {param_types: [GObject.TYPE_STRING]},
        // The pointer (or the keyboard) is on an icon: what it is called, '' once it is on none.
        'pointed': {param_types: [GObject.TYPE_STRING]},
    },
}, class PageStrip extends St.BoxLayout {
    _init(expanded) {
        super._init({style_class: 'island-segmented island-strip', reactive: true, x_expand: true});
        this.layout_manager.homogeneous = true;
        this._expanded = expanded;
        this._items = expanded.pages.map(page => {
            const {label, icon: glyph} = TILES[page.name];
            const news = new St.Widget({style_class: 'island-strip-news', x_expand: true, y_expand: true, x_align: Clutter.ActorAlign.END, y_align: Clutter.ActorAlign.START});
            const mark = new St.Widget({layout_manager: new Clutter.BinLayout(), x_align: Clutter.ActorAlign.CENTER, y_align: Clutter.ActorAlign.CENTER});
            mark.add_child(new St.Icon({gicon: icon(glyph), icon_size: 14}));
            mark.add_child(news);
            const button = new St.Button({style_class: 'island-segment', can_focus: true, x_expand: true, accessible_name: label, child: mark});
            button.connect('clicked', () => this.emit('picked', page.name));
            for (const signal of ['notify::hover', 'key-focus-in', 'key-focus-out'])
                button.connect(signal, () => this._point());
            this.add_child(button);
            for (const signal of ['news-changed', 'availability-changed'])
                page.connectObject(signal, () => this.sync(), this);   // either may be destroyed first
            return {page, label, button, news};
        });
        this.connect('scroll-event', (_actor, event) => expanded.flipFromScroll(event));
        expanded.connectObject('page-changed', () => this.sync(), this);
        this.sync();
    }

    _point() {
        const at = this._items.find(({button}) => button.hover) ?? this._items.find(({button}) => button.has_key_focus());
        this.emit('pointed', at?.label ?? '');
    }

    sync() {
        for (const {page, button, news} of this._items) {
            button.visible = page.available;
            button.checked = page === this._expanded.page;
            news.opacity = page.hasNews ? 255 : 0;
        }
    }
});
