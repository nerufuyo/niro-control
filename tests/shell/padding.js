// Run in the shell (island-steps-padding.sh, screens.sh): `__pad(root)` measures the room inside every painted box in `root`, on the actors as they
// stand: left against right, top against bottom, from the box's edge to what is drawn in it. It answers with a line for each box that is off by
// more than 2 px ("UNEVEN …"), or for every box with `all`; `box` is the surface around `root` when that is not an actor of its own.
// One side over FREE px is simply free (a short text in a wide row).      (gdbus eats backslashes, so there are none here)
(function () {
    const {Clutter, St} = imports.gi, FREE = 20;
    // Uneven for a reason one can see: choices of which only the picked one is painted, a field with a round button in its end, a switch's knob.
    const MEANT = ['island-segmented', 'niro-search-segments', 'island-voice-entry', 'niro-search-switch'];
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
    const join = boxes => boxes.length ? [0, 1, 2, 3].map(i => (i < 2 ? Math.min : Math.max)(...boxes.map(b => b[i]))) : null;
    const inside = a => join(a.get_children().map(ink).filter(Boolean));
    const ink = a => {
        if (!seen(a) || a instanceof St.ScrollBar)   // (it stands in the room at the side)
            return null;
        if (a instanceof Clutter.Text) {
            const [, l] = a.get_layout().get_pixel_extents(), [ox, oy] = a.get_layout_offsets(), [x, y] = a.get_transformed_position();
            return a.text ? [x + ox + l.x, y + oy + l.y, x + ox + l.x + l.width, y + oy + l.y + l.height] : null;
        }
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
            const [l, t, r, b] = [c[0] - x1, c[1] - y1, x2 - c[2], y2 - c[3]].map(v => Math.round(v * 10) / 10);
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
})();
1
