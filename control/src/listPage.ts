// @ts-nocheck: GTK / libadwaita are untyped here
// All the settings: of one part of the desktop, under the desktop in small, or of all five. The most used are in sight; every other group is a
// card that says what it holds and opens in place. Built a part at a time the first time it is needed; a search, the Changed filter and the part
// only hide what does not fit (and open what does), so a row (and what its signals hold) is made once.
import Adw from 'gi://Adw?version=1';
import Gdk from 'gi://Gdk?version=4.0';
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import GObject from 'gi://GObject';
import Graphene from 'gi://Graphene';
import Gtk from 'gi://Gtk?version=4.0';

import {CATALOG} from './catalog.js';
import {Desk} from './desk.js';
import {searchItems, suggestQuery} from './logic.js';
import {groupsOf, MOST_USED, PARTS, searchTools, TOOLS} from './pageMap.js';
import {contrastNote} from './pages.js';

const GAP = 6;
/** Buttons side by side, going on in the next row where there is no room. (Adw.WrapBox is newer than the oldest libadwaita Niro runs on.) */
export const Chips = GObject.registerClass(class NiroChips extends Gtk.Widget {
    constructor(params) { super(params); this.connect('destroy', () => this.fill([])); }
    place(width, put = null) {
        let x = 0, y = 0, row = 0;
        for (let c = this.get_first_child(); c; c = c.get_next_sibling()) {
            const [, w] = c.measure(Gtk.Orientation.HORIZONTAL, -1), [, h] = c.measure(Gtk.Orientation.VERTICAL, -1);
            if (x && x + w > width) { x = 0; y += row + GAP; row = 0; }
            put?.(c, x, y, Math.min(w, width), h);
            x += w + GAP; row = Math.max(row, h);
        }
        return y + row;
    }
    vfunc_get_request_mode() { return Gtk.SizeRequestMode.HEIGHT_FOR_WIDTH; }
    vfunc_measure(orientation, size) {
        if (orientation === Gtk.Orientation.VERTICAL) { const h = this.place(size < 0 ? 588 : size); return [h, h, -1, -1]; }
        let widest = 0;
        for (let c = this.get_first_child(); c; c = c.get_next_sibling()) widest = Math.max(widest, c.measure(orientation, -1)[0]);
        return [widest, Math.max(widest, 588), -1, -1];
    }
    vfunc_size_allocate(width) { this.place(width, (c, x, y, w, h) => c.size_allocate(Object.assign(new Gdk.Rectangle(), {x, y, width: w, height: h}), -1)); }
    fill(widgets) {
        for (let c = this.get_first_child(); c; c = this.get_first_child()) c.unparent();
        widgets.forEach(w => w.set_parent(this));
        this.set_visible(widgets.length > 0);
    }
});

const heading = text => new Gtk.Label({label: text, xalign: 0, css_classes: ['niro-heading'], accessible_role: Gtk.AccessibleRole.HEADING});
const rows = () => new Gtk.ListBox({selection_mode: Gtk.SelectionMode.NONE, css_classes: ['boxed-list']});

/** `ctx.go(id)` opens a page; `ctx.list(menu, query, changed)` this one. show({menu, query, changed}) filters it; recount() after a change. */
export function listPage(model, ctx) {
    const body = new Gtk.Box({orientation: Gtk.Orientation.VERTICAL, spacing: 18, margin_top: 12, margin_bottom: 4, margin_start: 16, margin_end: 16});
    const widget = new Gtk.ScrolledWindow({child: new Adw.Clamp({child: body, maximum_size: 760, tightening_threshold: 760}), hscrollbar_policy: Gtk.PolicyType.NEVER, vexpand: true});
    let at = {menu: null, query: '', changed: false};
    const desk = new Desk(model, menu => { if (menu !== at.menu) ctx.list(menu); });
    const sectionsBox = new Gtk.Box({orientation: Gtk.Orientation.VERTICAL, spacing: 8});
    const nearby = new Gtk.Box({orientation: Gtk.Orientation.VERTICAL, spacing: 12}), near = new Chips();
    nearby.append(heading('In other parts')); nearby.append(near);
    const nothing = new Gtk.Box({orientation: Gtk.Orientation.VERTICAL, spacing: 12, margin_top: 28, margin_bottom: 16});
    const nothingTitle = new Gtk.Label({css_classes: ['niro-title'], wrap: true, justify: Gtk.Justification.CENTER}), nothingText = new Gtk.Label({css_classes: ['dim-label'], wrap: true, justify: Gtk.Justification.CENTER});
    const nothingActions = new Gtk.Box({spacing: 8, halign: Gtk.Align.CENTER});
    [nothingTitle, nothingText, nothingActions].forEach(w => nothing.append(w));
    [desk, nothing, sectionsBox, nearby].forEach(w => body.append(w));

    const chip = (label, act, name = label) => {
        const b = new Gtk.Button({label});
        b.update_property([Gtk.AccessibleProperty.LABEL], [name]);
        b.connect('clicked', act);
        return b;
    };
    const toolRow = tool => {
        const row = new Adw.ActionRow({title: tool.label, subtitle: tool.sub, activatable: true});
        row.set_name(`tool:${tool.id}`);
        row.add_suffix(new Gtk.Image({icon_name: 'go-next-symbolic'}));
        row.connect('activated', () => ctx.go(tool.id));
        return row;
    };

    // what is not as it came, one press away and back
    const only = new Gtk.ToggleButton({tooltip_text: 'Only what is not as it came', name: 'only-changed'});
    only.connect('clicked', () => ctx.list(at.menu, at.query, !at.changed));
    const recount = () => {
        for (const s of sections) s.syncReset();
        const n = CATALOG.filter(i => (!at.menu || i.menu === at.menu) && model.changed(i)).length;
        only.set_label(at.changed ? 'Show all' : `Changed  ${n}`);
        only.set_active(Boolean(at.changed));
        only.set_visible(Boolean(n || at.changed));
    };

    // ---- the sections: a group of settings, a card that opens in place; built when its part is first shown
    const groups = groupsOf(CATALOG), sections = [];
    const add = (menu, group, items, tools) => {
        const list = rows(), first = group === MOST_USED;
        const name = new Gtk.Label({css_classes: ['niro-fold-name'], xalign: 0});
        const holds = new Gtk.Label({label: items.slice(0, 4).map(i => i.label ?? i.title).join(', '), css_classes: ['dim-label'], xalign: 0, wrap: true});
        const arrow = new Gtk.Image({icon_name: 'go-next-symbolic'});
        const words = new Gtk.Box({orientation: Gtk.Orientation.VERTICAL, valign: Gtk.Align.CENTER, hexpand: true}); [name, holds].forEach(w => words.append(w));
        const line = new Gtk.Box({spacing: 10}); [words, arrow].forEach(w => line.append(w));
        const fold = new Gtk.Button({child: line, css_classes: ['niro-fold-head'], hexpand: true, name: `fold:${menu}/${group}`});
        const reset = new Gtk.Button({label: 'Reset', valign: Gtk.Align.CENTER, margin_end: 12, tooltip_text: `Put ${group} back as it came`});
        reset.connect('clicked', () => model.confirmReset(group, items));
        const head = new Gtk.Box(); head.append(fold); head.append(reset);
        const revealer = new Gtk.Revealer({child: list});
        const box = new Gtk.Box({orientation: Gtk.Orientation.VERTICAL, css_classes: ['niro-fold']}); box.append(head); box.append(revealer);
        const s = {menu, group, box, list, open: first || !menu, items: items.map(item => ({item, row: model.row(item)})), tools: tools.map(tool => ({tool, row: toolRow(tool)}))};
        s.syncReset = () => reset.set_visible(revealer.get_reveal_child() && items.some(i => !i.managed && model.changed(i)));
        /** `found`: under a search or a filter every group that has an answer stands open, with its name as a heading. */
        s.sync = (found, title) => {
            const open = found || s.open;
            head.set_visible(found || !(first && at.menu));
            name.set_label(title); holds.set_visible(!open); arrow.set_visible(!found);
            arrow.set_from_icon_name(open ? 'pan-down-symbolic' : 'go-next-symbolic');
            fold.set_can_target(!found); fold.set_can_focus(!found);
            fold.update_state([Gtk.AccessibleState.EXPANDED], [Number(open)]);   // (GTK reads this one as an integer)
            revealer.set_transition_duration(found ? 0 : 180);   // (GTK jumps when GNOME's animations are off)
            revealer.set_reveal_child(open);
            s.syncReset();
        };
        fold.connect('clicked', () => { s.open = !s.open; s.sync(false, name.get_label()); if (s.open) scrollTo(s); });
        s.items.forEach(x => { list.append(x.row); if (x.item.id === 'niro.accent') list.append(s.note = contrastNote(model)); });
        s.tools.forEach(x => list.append(x.row));
        sectionsBox.append(box);
        sections.push(s);
    };
    const built = new Set();
    const build = menu => {
        if (built.has(menu)) return;
        built.add(menu);
        if (!menu) { add(null, 'More', [], TOOLS.filter(t => !t.menu)); return; }
        for (const g of groups.filter(x => x.menu === menu)) add(menu, g.group, g.items, g.group === MOST_USED ? TOOLS.filter(t => t.menu === menu) : []);
    };

    /** Brings an opened group in sight: as little as it takes, its name never out at the top. */
    const scrollTo = s => {
        const [ok, from] = s.box.compute_point(body, new Graphene.Point({x: 0, y: 0}));
        if (!ok) return;
        const adj = widget.get_vadjustment(), now = adj.get_value(), whole = s.box.measure(Gtk.Orientation.VERTICAL, s.box.get_width())[1] + s.list.measure(Gtk.Orientation.VERTICAL, s.box.get_width())[1];
        const target = Math.min(from.y - 12, Math.max(now, from.y + whole + 16 - adj.get_page_size()));
        // (it grows as it opens: the end it scrolls to is not there yet when it starts)
        const move = Adw.CallbackAnimationTarget.new(v => adj.set_value(v));
        (widget._scroll = new Adw.TimedAnimation({widget, value_from: now, value_to: target, duration: 220, target: move})).play();
    };
    /** Opens one group of a part that is shown. */
    const reveal = (menu, group) => {
        const s = sections.find(x => x.menu === menu && x.group === group);
        if (!s) return;
        s.open = true; s.sync(false, group);
        GLib.idle_add(GLib.PRIORITY_DEFAULT_IDLE, () => { scrollTo(s); s.list.child_focus(Gtk.DirectionType.TAB_FORWARD); return GLib.SOURCE_REMOVE; });
    };

    let shown = [];
    /** Shows the settings of `menu` (null: all five parts) that `query` finds, or only the changed ones. Returns what to say about it. */
    const show = ({menu = null, query = '', changed = false}) => {
        const q = query.trim(), menus = menu ? [menu] : PARTS.map(p => p.menu);
        at = {menu, query, changed};
        [...menus, ...(menu ? [] : [null])].forEach(build);
        const all = CATALOG.filter(i => menus.includes(i.menu)), hits = q ? searchItems(CATALOG, q) : CATALOG;
        const rank = new Map(hits.map((i, n) => [i.id, n])), tools = q ? new Set(searchTools(q).map(t => t.id)) : null;
        const fits = i => menus.includes(i.menu) && rank.has(i.id) && (!changed || model.changed(i));
        for (const s of sections) {
            const mine = menu ? s.menu === menu : true;
            s.best = Infinity;
            for (const x of s.items) { const on = mine && fits(x.item); x.row.set_visible(on); if (on) s.best = Math.min(s.best, rank.get(x.item.id)); }
            for (const x of s.tools) { const on = mine && !changed && (!tools || tools.has(x.tool.id)); x.row.set_visible(on); if (on) s.best = Math.min(s.best, q ? 1e4 : 1e6); }
            s.items.forEach(x => x.item.depends && x.row.get_visible() && model.applyDependency(x.item, x.row));
            s.on = s.best < Infinity;
            s.box.set_visible(s.on);
            s.sync(Boolean(q || changed), menu || !s.menu ? s.group : `${s.menu} › ${s.group}`);
            if (s.note && !(mine && rank.has('niro.accent') && !changed)) s.note.set_visible(false);
        }
        // the best answer first; without a search, the order of the parts and of their groups
        const order = s => q ? s.best : s.menu ? PARTS.findIndex(p => p.menu === s.menu) * 1000 + groups.findIndex(g => g.menu === s.menu && g.group === s.group) + (s.items.length ? 0 : 999) : 1e6;
        const sorted = [...sections].sort((a, b) => order(a) - order(b));
        sorted.forEach((s, i) => sectionsBox.reorder_child_after(s.box, sorted[i - 1]?.box ?? null));
        shown = sorted.filter(s => s.on);
        const n = all.filter(fits).length, filtered = Boolean(q || changed);

        desk.set_visible(Boolean(menu && !filtered));
        if (menu) desk.choose(menu);
        recount();
        // what the other parts have
        const elsewhere = q && menu ? PARTS.filter(p => p.menu !== menu).map(p => [p, hits.filter(i => i.menu === p.menu && (!changed || model.changed(i))).length]).filter(([, c]) => c) : [];
        near.fill(elsewhere.map(([p, c]) => chip(`${p.menu}  ${c}`, () => ctx.list(p.menu, q), `${c} in ${p.menu}`)));
        nearby.set_visible(near.get_visible());

        nothing.set_visible(!shown.length);
        if (!shown.length) {
            const guess = q ? suggestQuery(CATALOG, q) : null;
            nothingTitle.set_label(q ? (guess ? `Did you mean “${guess}”?` : `No setting is called “${q}”`) : 'Nothing is changed here');
            nothingText.set_visible(!guess);
            nothingText.set_label(q ? (elsewhere.length ? 'There is something in another part, below.' : 'It may be one of GNOME’s own.') : 'Every setting is as it came.');
            for (let c = nothingActions.get_first_child(); c; c = nothingActions.get_first_child()) nothingActions.remove(c);
            if (guess) nothingActions.append(chip(`Show ${searchItems(CATALOG, guess).length} settings`, () => ctx.list(null, guess)));
            else if (q) nothingActions.append(chip('Open GNOME Settings', () => { try { Gio.DesktopAppInfo.new('org.gnome.Settings.desktop').launch([], null); } catch (e) { ctx.toast(`Couldn't open it: ${e?.message ?? 'not installed'}`); } }));
            nothingActions.set_visible(Boolean(q));
        }
        widget.get_vadjustment().set_value(0);
        return changed && !q ? `${n} of ${all.length} changed` : q ? `${n} of ${all.length} settings match` : `${all.length} settings`;
    };
    /** Puts the keyboard on the first answer. */
    const focusFirst = () => shown[0]?.list.child_focus(Gtk.DirectionType.TAB_FORWARD) ?? false;
    return {widget, show, reveal, recount, only, focusFirst, desk, ensureAll: () => [...PARTS.map(p => p.menu), null].forEach(build)};
}
