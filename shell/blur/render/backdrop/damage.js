import Meta from 'gi://Meta';
import { window_damaged_since } from './painted_view.js';

const captures = new Set();

export function registerBackdrop(capture) {
    captures.add(capture);
}

export function unregisterBackdrop(capture) {
    captures.delete(capture);
}

function overlaps(a, b) {
    return a.origin.x < b.origin.x + b.size.width
        && b.origin.x < a.origin.x + a.size.width
        && a.origin.y < b.origin.y + b.size.height
        && b.origin.y < a.origin.y + a.size.height;
}

export function queueBackdropRedraw(actor) {
    const affected = [{ actor, bounds: actor.get_transformed_extents() }];
    const candidates = new Map();
    for (const capture of captures) {
        const other = capture.get_actor();
        if (other !== actor && other?.mapped)
            candidates.set(capture, other.get_transformed_extents());
    }

    for (let index = 0; index < affected.length; index++) {
        for (const [capture, bounds] of candidates) {
            if (!overlaps(affected[index].bounds, bounds))
                continue;
            capture.blurred = null;
            affected.push({ actor: capture.get_actor(), bounds });
            candidates.delete(capture);
        }
    }

    for (const surface of affected)
        surface.actor.queue_redraw();
}

/// Whether the actor, behind the content of a window, is only painted again because that window drew
/// new content: no window below it did.
export function is_own_window_damage(actor, view_paint) {
    const window_actor = actor.get_parent();
    if (!(window_actor instanceof Meta.WindowActor) || !window_damaged_since(window_actor, view_paint))
        return false;

    const bounds = actor.get_transformed_extents();
    for (let below = window_actor.get_previous_sibling(); below; below = below.get_previous_sibling()) {
        if (below instanceof Meta.WindowActor && below.mapped && window_damaged_since(below, view_paint)
            && overlaps(bounds, below.get_transformed_extents()))
            return false;
    }
    return true;
}
