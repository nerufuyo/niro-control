let painted_view = null;
let view_paints = 0;
let tracked_by = null;
let window_damage = new Map();

export function track_painted_views(connections) {
    tracked_by = connections;
    window_damage = new Map();
    connections.connect(global.stage, 'before-paint', (_, view) => {
        painted_view = view;
        view_paints++;
    });
    connections.connect(global.stage, 'after-paint', () => painted_view = null);
}

export function get_painted_view() {
    return painted_view;
}

/// Changes every time a stage view starts being painted.
export function get_view_paint() {
    return view_paints;
}

/// Whether a window drew new content since that view paint. It is followed from the first question on,
/// which is answered with yes.
export function window_damaged_since(window_actor, view_paint) {
    if (!window_damage.has(window_actor)) {
        window_damage.set(window_actor, view_paints);
        tracked_by.connect(window_actor, 'damaged',
            () => window_damage.set(window_actor, view_paints));
        tracked_by.connect(window_actor, 'destroy', () => window_damage.delete(window_actor));
    }
    return window_damage.get(window_actor) >= view_paint;
}

/// The framebuffer being painted, but only while a stage view is painted. Screencasts using shared
/// memory paint the stage into a new framebuffer for every frame, and holding one from JS would keep
/// each of them alive until the next garbage collection.
export function get_view_framebuffer(paint_context) {
    return painted_view ? paint_context.get_framebuffer() : null;
}
