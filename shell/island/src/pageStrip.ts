// @ts-nocheck: actors and GObject classes, as the pages are
// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

// The row at the bottom of the open island: a button for each group of pages (pageRules.ts), named. The group on show is lit, a dot tells
// that something new waits in one, and a scroll over it turns the pages.

import Clutter from 'gi://Clutter';
import GObject from 'gi://GObject';
import St from 'gi://St';

import {GROUPS} from './pageRules.js';
import {icon, label as text} from './widgets.js';

export const PageStrip = GObject.registerClass(
class PageStrip extends St.BoxLayout {
    _init(expanded) {
        super._init({style_class: 'island-segmented island-strip', reactive: true, x_expand: true});
        this.layout_manager.homogeneous = true;
        this._expanded = expanded;
        this._items = GROUPS.map(({label, icon: glyph, pages: names}) => {
            const news = new St.Widget({style_class: 'island-strip-news', x_expand: true, y_expand: true, x_align: Clutter.ActorAlign.END, y_align: Clutter.ActorAlign.START});
            const mark = new St.Widget({layout_manager: new Clutter.BinLayout(), y_align: Clutter.ActorAlign.CENTER});
            mark.add_child(new St.Icon({gicon: icon(glyph), icon_size: 14}));
            mark.add_child(news);
            const child = new St.BoxLayout({style_class: 'island-strip-item', x_align: Clutter.ActorAlign.CENTER, y_align: Clutter.ActorAlign.CENTER});
            child.add_child(mark);
            child.add_child(text(label, 'island-strip-name'));
            const button = new St.Button({style_class: 'island-segment', can_focus: true, x_expand: true, accessible_name: label, child});
            button.connect('clicked', () => expanded.showGroup(label));
            this.add_child(button);
            return {label, pages: names.map(name => expanded.pageNamed(name)), button, news};
        });
        for (const page of expanded.pages) {
            for (const signal of ['news-changed', 'availability-changed'])
                page.connectObject(signal, () => this.sync(), this);   // either may be destroyed first
        }
        this.connect('scroll-event', (_actor, event) => expanded.flipFromScroll(event));
        expanded.connectObject('page-changed', () => this.sync(), this);
        this.sync();
    }

    sync() {
        for (const {pages, button, news} of this._items) {
            button.visible = pages.some(page => page.available);
            button.checked = pages.includes(this._expanded.page);
            news.opacity = pages.some(page => page.available && page.hasNews) ? 255 : 0;
        }
    }
});
