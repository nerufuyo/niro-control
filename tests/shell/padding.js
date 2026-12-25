// Run in the shell (island-steps-padding.sh, screens.sh): `__pad(root)` measures the room inside every painted box in `root`, on the actors as they
// stand: left against right, top against bottom, from the box's edge to what is drawn in it. It answers with a line for each box that is off by
// more than 2 px ("UNEVEN …"), or for every box with `all`; `box` is the surface around `root` when that is not an actor of its own.
// One side over FREE px is simply free (a short text in a wide row).      (gdbus eats backslashes, so there are none here)
(function () {
    const {Clutter, St} = imports.gi, FREE = 20;
    const K = () => St.ThemeContext.get_for_stage(global.stage).scale_factor;   // (stage pixels to a CSS pixel)
    // Uneven for a reason one can see: choices of which only the picked one is painted, a field with a round button in its end, a switch's knob, a meter as full as it is.
    const MEANT = ['island-segmented', 'niro-search-segments', 'island-voice-entry', 'niro-search-switch', 'island-sys-track'];
    // Painted only when picked, or a row of its own height that is never painted: measured as if it were.
    const WHOLE = ['island-cal-day', 'niro-search-field'];
    const is = (a, classes) => classes.some(c => a.has_style_class_name?.(c));
    const at = a => { const [x, y] = a.get_transformed_position(), [w, h] = a.get_transformed_size(); return [x, y, x + w, y + h]; };
    const seen = a => a.mapped && a.get_paint_opacity() >= 20 && a.width >= 1 && a.height >= 1;
    const painted = a => {
        if (!(a instanceof St.Widget))
            return false;
        const n = a.get_theme_node();
        return n.get_background_color().alpha >= 10 || (n.get_border_width(St.Side.TOP) > 0 && n.get_border_width(St.Side.BOTTOM) > 0) || // (one side alone is a line between parts)
             Boolean(n.get_background_image());
    };
    // where the letters are; the layout counts in the display's own pixels (two to one at 200%)
    const words = (a, i) => {
        const e = a.get_layout().get_pixel_extents()[i], [ox, oy] = a.get_layout_offsets(), [x, y] = a.get_transformed_position(), s = a.get_resource_scale() || 1;
        return [x + (ox + e.x) / s, y + (oy + e.y) / s, x + (ox + e.x + e.width) / s, y + (oy + e.y + e.height) / s];
    };
    const join = boxes => boxes.length ? [0, 1, 2, 3].map(i => (i < 2 ? Math.min : Math.max)(...boxes.map(b => b[i]))) : null;
    const inside = a => join(a.get_children().map(ink).filter(Boolean));
    const ink = a => {
        if (!seen(a) || a instanceof St.ScrollBar)   // (it stands in the room at the side)
            return null;
        if (a instanceof Clutter.Text)
            return a.text ? words(a, 1) : null;
        if (a instanceof St.ScrollView) {   // what is scrolled out of it is not drawn
            const all = inside(a), own = at(a);
            return all && own.map((v, i) => (i < 2 ? Math.max : Math.min)(v, all[i]));
        }
        return painted(a) || is(a, WHOLE) || a instanceof St.Icon || a instanceof St.DrawingArea || a.content ? at(a) : inside(a);
    };
    globalThis.__pad = (root, {box = null, all = false} = {}) => {
        const lines = new Set();
        const say = (name, [x1, y1, x2, y2], c) => {
            if (!c)
                return;
            const [l, t, r, b] = [c[0] - x1, c[1] - y1, x2 - c[2], y2 - c[3]].map(v => Math.round(v / K() * 10) / 10);
            const off = (p, q) => Math.abs(p - q) > 2 && Math.max(p, q) <= FREE;
            const bad = [off(l, r) && 'sides', off(t, b) && 'ends'].filter(Boolean).join('+');
            if (bad || all)
                lines.add(`${bad ? `UNEVEN ${bad}` : 'even'} ${name} L${l} R${r} T${t} B${b}`);
        };
        const go = a => {
            if (!seen(a))
                return;
            if (painted(a) && a.get_n_children() && !is(a, MEANT))
                say((a.style_class || a.constructor.name).split(' ').slice(0, 2).join('.'), at(a), inside(a));
            a.get_children().forEach(go);
        };
        if (box)
            say('SURFACE', box, ink(root));
        go(root);
        return [...lines].join(' ; ');
    };

    // `__crowd(root)`: what a look would call cut off or in the way: words that end in … or run out of their room, a text or an icon past what clips
    // it or past the screen, and one over another. Words of the user's own (a title, a name) may end in …: `own` says which.
    globalThis.__crowd = (root, own = () => false) => {
        const lines = new Set(), leaves = [], cross = (p, q) => p.map((v, i) => (i < 2 ? Math.max : Math.min)(v, q[i]));
        const screens = Main.layoutManager.monitors.map(m => [m.x, m.y, m.x + m.width, m.y + m.height]);
        const one = K(), drawn = a => a instanceof Clutter.Text ? words(a, 0) : at(a);
        const out = ([x1, y1, x2, y2], [l, t, r, b], scrolls) => [x1 < l - one && 'left', x2 > r + one && 'right', !scrolls && y1 < t - one && 'top', !scrolls && y2 > b + one && 'bottom'].filter(Boolean).join('+');
        const go = (a, clip, scrolls) => {
            if (!seen(a) || a instanceof St.ScrollBar)
                return;
            if (a instanceof St.ScrollView || a.clip_to_allocation)
                [clip, scrolls] = [cross(clip, at(a)), scrolls || a instanceof St.ScrollView];
            const text = a instanceof Clutter.Text && a.text;
            if (text || a instanceof St.Icon) {
                const what = text ? `"${text.slice(0, 40)}"` : `(${a.icon_name ?? a.gicon?.to_string?.()?.split('/').at(-1) ?? 'icon'})`, box = drawn(a), inside = cross(box, clip);
                if (inside[2] - inside[0] < 1 || inside[3] - inside[1] < 1) {
                    if (!scrolls)
                        lines.add(`GONE ${what}`);
                    return;
                }
                if (text && a.get_layout().is_ellipsized() && !own(text))
                    lines.add(`CUT ${what}`);
                if (text && out(box, at(a), false))
                    lines.add(`SLICED ${out(box, at(a), false)} ${what}`);
                if (out(box, clip, scrolls))
                    lines.add(`PAST THE EDGE ${out(box, clip, scrolls)} ${what}`);
                leaves.push([what, inside]);
            }
            a.get_children().forEach(child => go(child, clip, scrolls));
        };
        const [x, y] = at(root), home = screens.find(([l, t, r, b]) => x >= l - 1 && x < r && y >= t - 1 && y < b);
        if (!home)
            return 'OFF THE SCREEN';
        go(root, home, false);
        leaves.forEach(([a, p], i) => leaves.slice(i + 1).forEach(([b, q]) => {
            const [l, t, r, d] = cross(p, q);
            if (r - l > 2 * one && d - t > 2 * one)
                lines.add(`OVER EACH OTHER ${a} ${b}`);
        }));
        return [...lines].join(' ; ');
    };
})();
1
