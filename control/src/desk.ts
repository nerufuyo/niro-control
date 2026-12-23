// @ts-nocheck: GTK / libadwaita are untyped here
// The desktop in small: the island, a window with the search over it, the dock and the wallpaper, drawn from the settings in force. Each part
// is a named button; the chosen one has a white outline and its name, which travel there. Where things go is worked out in deskMap.ts.
import Adw from 'gi://Adw?version=1';
import Gdk from 'gi://Gdk?version=4.0';
import GdkPixbuf from 'gi://GdkPixbuf';
import Gio from 'gi://Gio';
import GObject from 'gi://GObject';
import Gtk from 'gi://Gtk?version=4.0';

import {deskLayout, dotPlace, namePlace} from './deskMap.js';
import {PARTS} from './pageMap.js';

const TILES = ['#4AA8FF', '#5FE0D0', '#FFC145', '#E8EBEF', '#FF6A45', '#8FB4C9', '#C79BFF'];
const WINDOW = {light: ['#F4F1EC', '#DDD6CC', 'rgba(23,24,29,0.2)'], dark: ['#26272C', '#1D1E22', 'rgba(255,255,255,0.2)']};
const rgba = text => { const c = new Gdk.RGBA(); c.parse(text); return c; };
const rect = (x, y, w, h) => Object.assign(new Gdk.Rectangle(), {x: Math.round(x), y: Math.round(y), width: Math.max(1, Math.round(w)), height: Math.max(1, Math.round(h))});
const WATCHED = ['dock.icon-size', 'dock.dock-position', 'dock.dock-style', 'island.island-shape', 'niro.accent', 'tile.enabled', 'tile.gap-inner',
    'corners.global-rounded-corner-settings.borderRadius', 'corners.global-rounded-corner-settings.enabled'];

function round(cr, {x, y, w, h, r}, grow = 0) {
    x -= grow; y -= grow; w += 2 * grow; h += 2 * grow; r = Math.min(r + grow, w / 2, h / 2);
    cr.newSubPath();
    cr.arc(x + w - r, y + r, r, -Math.PI / 2, 0); cr.arc(x + w - r, y + h - r, r, 0, Math.PI / 2);
    cr.arc(x + r, y + h - r, r, Math.PI / 2, Math.PI); cr.arc(x + r, y + r, r, Math.PI, 1.5 * Math.PI);
    cr.closePath();
}
const fill = (cr, colour) => { Gdk.cairo_set_source_rgba(cr, rgba(colour)); cr.fill(); };

/** The person's wallpaper as a small texture, read off the main loop; `done(null)` when there is none that can be read. */
function wallpaper(settings, dark, cancel, done) {
    const uri = settings.get_string(dark ? 'picture-uri-dark' : 'picture-uri') || settings.get_string('picture-uri');
    if (!uri) return done(null);
    Gio.File.new_for_uri(uri).read_async(0, cancel, (file, res) => {
        try {
            GdkPixbuf.Pixbuf.new_from_stream_at_scale_async(file.read_finish(res), 1200, 1200, true, cancel, (_p, res2) => {
                try { done(Gdk.Texture.new_for_pixbuf(GdkPixbuf.Pixbuf.new_from_stream_finish(res2))); } catch (_e) { if (!cancel.is_cancelled()) done(null); }
            });
        } catch (_e) { if (!cancel.is_cancelled()) done(null); }
    });
}

export const Desk = GObject.registerClass(class NiroDesk extends Gtk.Widget {
    constructor(model, chosen) {
        super({css_classes: ['niro-desk'], overflow: Gtk.Overflow.HIDDEN, hexpand: true, accessible_role: Gtk.AccessibleRole.GROUP});
        this.update_property([Gtk.AccessibleProperty.LABEL], ['Parts of the desktop']);
        this.model = model;
        this.part = 'Dock';
        this.t = 1;                 // how far the outline has travelled from `from` to the chosen part
        this.picture = new Gtk.Picture({content_fit: Gtk.ContentFit.COVER, can_shrink: true, can_target: false, accessible_role: Gtk.AccessibleRole.PRESENTATION});
        this.area = new Gtk.DrawingArea({can_target: false, accessible_role: Gtk.AccessibleRole.PRESENTATION});
        this.area.set_draw_func((_a, cr) => { this.paint(cr); cr.$dispose(); });
        this.picture.set_parent(this); this.area.set_parent(this);
        this.buttons = new Map();
        let first = null;
        for (const menu of ['Look', 'Windows', 'Search', 'Island', 'Dock']) {   // from the back to the front
            const b = new Gtk.ToggleButton({css_classes: ['niro-part'], tooltip_text: menu, cursor: Gdk.Cursor.new_from_name('pointer', null), group: first});
            first ??= b;
            b.set_name(`part-${menu.toLowerCase()}`);
            b.update_property([Gtk.AccessibleProperty.LABEL], [menu]);
            b.connect('toggled', () => { if (b.get_active()) { this.travel(menu); chosen(menu); } });
            b.set_parent(this);
            this.buttons.set(menu, b);
        }
        this.label = new Gtk.Label({css_classes: ['niro-part-name'], can_target: false, accessible_role: Gtk.AccessibleRole.PRESENTATION});
        this.label.set_parent(this);
        const again = () => { this.queue_allocate(); this.area.queue_draw(); };
        for (const id of WATCHED) { const b = model.binding(model.item(id)); b?.subscribe(again); }
        this.style = Adw.StyleManager.get_default();
        this.desktop = new Gio.Settings({schema_id: 'org.gnome.desktop.background'});
        const load = () => {
            this.loading?.cancel(); this.loading = new Gio.Cancellable();
            wallpaper(this.desktop, this.style.get_dark(), this.loading, texture => this.picture.set_paintable(texture));
        };
        load();
        this.desktop.connect('changed', load);
        this.style.connect('notify::dark', () => { load(); again(); });
        this.connect('destroy', () => { this.loading?.cancel(); for (let c = this.get_first_child(); c; c = this.get_first_child()) c.unparent(); });
    }

    /** Chooses a part, as a click on it does. */
    choose(menu) { this.buttons.get(menu)?.set_active(true); }

    travel(menu) {
        const from = this.outline();
        this.part = menu; this.label.set_label(menu);
        this.from = from; this.t = 0;
        this.motion?.skip();
        const target = Adw.CallbackAnimationTarget.new(v => { this.t = v; this.queue_allocate(); this.area.queue_draw(); });
        this.motion = new Adw.TimedAnimation({widget: this, value_from: 0, value_to: 1, duration: 220, easing: Adw.Easing.EASE_OUT_CUBIC, target});
        this.motion.play();         // (jumps to the end when GNOME's animations are off)
    }

    values() {
        const read = this.model.read;
        return {iconSize: read('dock.icon-size'), position: read('dock.dock-position'), bar: read('dock.dock-style') === 1, pill: read('island.island-shape') === 'pill',
            radius: read('corners.global-rounded-corner-settings.enabled') === false ? 0 : read('corners.global-rounded-corner-settings.borderRadius'),
            tiled: read('tile.enabled') === true, gap: read('tile.gap-inner')};
    }

    outline() {
        const s = this.plan?.spots[this.part];
        if (!s) return null;
        const f = this.from ?? s, t = this.t, mix = k => f[k] + (s[k] - f[k]) * t;
        return {x: mix('x'), y: mix('y'), w: mix('w'), h: mix('h'), r: mix('r')};
    }

    vfunc_get_request_mode() { return Gtk.SizeRequestMode.HEIGHT_FOR_WIDTH; }
    vfunc_measure(orientation, size) {
        if (orientation === Gtk.Orientation.HORIZONTAL) return [320, 588, -1, -1];
        const h = Math.max(96, Math.round((size < 0 ? 588 : size) * 0.26));   // (low: the settings are to be in sight under it)
        return [h, h, -1, -1];
    }
    vfunc_size_allocate(w, h) {
        this.plan = deskLayout(w, h, this.values());
        this.picture.size_allocate(rect(0, 0, w, h), -1); this.area.size_allocate(rect(0, 0, w, h), -1);
        for (const [menu, b] of this.buttons) {
            const s = this.plan.spots[menu], up = Math.max(6, (28 - s.h) / 2), side = Math.max(6, (28 - s.w) / 2);   // never less than 28 to hit
            b.size_allocate(menu === 'Look' ? rect(0, 0, w, h) : rect(Math.max(0, s.x - side), Math.max(0, s.y - up), Math.min(w, s.w + 2 * side), Math.min(h, s.h + 2 * up)), -1);
        }
        const [, nw] = this.label.measure(Gtk.Orientation.HORIZONTAL, -1), [, nh] = this.label.measure(Gtk.Orientation.VERTICAL, -1);
        const at = namePlace(this.part, {...this.plan.spots, [this.part]: this.outline()}, w, h, nw, nh);
        this.label.size_allocate(rect(at.x, at.y, nw, nh), -1);
    }

    paint(cr) {
        const m = this.plan;
        if (!m) return;
        const {k, spots: s} = m, [face, side, line] = WINDOW[this.style.get_dark() ? 'dark' : 'light'];
        for (const w of m.windows) {
            cr.save();
            round(cr, w); cr.clip();
            cr.rectangle(w.x, w.y, w.w, w.h); fill(cr, face);
            cr.rectangle(w.x, w.y, w.w * 0.26, w.h); fill(cr, side);
            const x = w.x + w.w * 0.31, room = w.x + w.w - x - 12 * k;
            for (let y = w.y + 16 * k, n = 0; y < w.y + w.h - 10 * k; y += 9 * k, n++) {
                if (y > s.Search.y - 8 * k && y < s.Search.y + s.Search.h + 5 * k) continue;
                round(cr, {x, y, w: room * [0.55, 0.8, 0.86, 0.68, 0.76][n % 5], h: 4 * k, r: 2 * k}); fill(cr, line);
            }
            cr.restore();
        }
        round(cr, s.Search); fill(cr, 'rgba(21,22,27,0.95)');
        if (this.style.get_dark()) { round(cr, s.Search); this.edge(cr); }   // (dark on dark: its edge tells it from the window)
        Gdk.cairo_set_source_rgba(cr, rgba('rgba(255,255,255,0.75)')); cr.setLineWidth(1.3 * k);
        const gx = s.Search.x + 11 * k, gy = s.Search.y + s.Search.h / 2 - 0.5 * k;
        cr.arc(gx, gy, 2.8 * k, 0, 6.3); cr.stroke(); cr.moveTo(gx + 2.1 * k, gy + 2.1 * k); cr.lineTo(gx + 4.2 * k, gy + 4.2 * k); cr.stroke();
        this.paintIsland(cr, s.Island, k);
        const d = s.Dock, upright = d.h > d.w, long = 7 * m.icon + 6 * m.pad;
        round(cr, d); fill(cr, 'rgba(21,22,27,0.9)'); round(cr, d); this.edge(cr);
        TILES.forEach((c, i) => {
            const along = i * (m.icon + m.pad);
            round(cr, {x: upright ? d.x + (d.w - m.icon) / 2 : d.x + (d.w - long) / 2 + along, y: upright ? d.y + (d.h - long) / 2 + along : d.y + (d.h - m.icon) / 2, w: m.icon, h: m.icon, r: m.icon * 0.3});
            fill(cr, i === 4 ? String(this.model.read('niro.accent') ?? c) : c);   // (one of them wears the accent)
        });
        // the parts not chosen: a dot at a corner
        for (const {menu} of PARTS) {
            if (menu === this.part) continue;
            const {x, y} = dotPlace(menu, s);
            cr.arc(x, y, 7.5, 0, 6.3); fill(cr, 'rgba(120,120,128,0.5)');
            cr.arc(x, y, 3, 0, 6.3); fill(cr, '#FFFFFF');
        }
        const o = this.outline();
        round(cr, o, this.part === 'Look' ? 0 : 5); Gdk.cairo_set_source_rgba(cr, rgba('rgba(0,0,0,0.35)')); cr.setLineWidth(4); cr.strokePreserve();   // (seen on a white wallpaper too)
        Gdk.cairo_set_source_rgba(cr, rgba('#FFFFFF')); cr.setLineWidth(2); cr.stroke();
    }

    edge(cr) { Gdk.cairo_set_source_rgba(cr, rgba('rgba(255,255,255,0.2)')); cr.setLineWidth(1); cr.stroke(); }

    /** A notch grows out of the edge; a pill stands free of it. */
    paintIsland(cr, i, k) {
        if (i.y > 0) { round(cr, i); return fill(cr, '#0B0C0F'); }
        const r = Math.min(7 * k, i.h / 2);
        cr.newSubPath(); cr.moveTo(i.x, 0); cr.lineTo(i.x + i.w, 0);
        cr.arc(i.x + i.w - r, i.h - r, r, 0, Math.PI / 2); cr.arc(i.x + r, i.h - r, r, Math.PI / 2, Math.PI);
        cr.closePath(); fill(cr, '#0B0C0F');
    }

});
