// Core of the widgets in Search (vNext initiative 5; those on the desktop are the island's desktopWidgets.ts). Pure: manifests and a shared data
// hub. No timers and no listeners: the hub is a schedule the caller polls with `due(now)`; nothing here draws.

import {CAPABILITIES} from './permissions.js';

export const MIN_REFRESH_MS = 1000;
export const MAX_WIDGETS = 40;
const ID_RE = /^[a-z][a-z0-9]*(?:[.-][a-z0-9]+)*$/;
const POLICIES = ['interval', 'manual', 'event'];

const isSize = s => s && Number.isInteger(s.w) && Number.isInteger(s.h) && s.w >= 1 && s.h >= 1 && s.w <= 64 && s.h <= 64;

/** {ok, errors[]}. Sizes are in grid cells. A provider id is required so polling can be shared. */
export function validateWidgetManifest(m) {
    const errors = [];
    if (m === null || typeof m !== 'object' || Array.isArray(m))
        return {ok: false, errors: ['manifest must be an object']};
    if (typeof m.id !== 'string' || !ID_RE.test(m.id) || m.id.length > 60)
        errors.push('invalid id');
    if (typeof m.title !== 'string' || m.title.trim() === '' || m.title.length > 60)
        errors.push('title must be 1 to 60 characters');
    const sz = m.size;
    if (!sz || !isSize(sz.min) || !isSize(sz.max) || !isSize(sz.default))
        errors.push('size needs min, max and default as whole cells');
    else if (sz.min.w > sz.max.w || sz.min.h > sz.max.h || sz.default.w < sz.min.w || sz.default.w > sz.max.w || sz.default.h < sz.min.h || sz.default.h > sz.max.h)
        errors.push('size must satisfy min <= default <= max');
    const r = m.refresh;
    if (!r || !POLICIES.includes(r.policy))
        errors.push(`refresh.policy must be one of ${POLICIES.join(', ')}`);
    else if (r.policy === 'interval' && !(Number.isFinite(r.intervalMs) && r.intervalMs >= MIN_REFRESH_MS && r.intervalMs <= 86400000))
        errors.push(`refresh.intervalMs must be at least ${MIN_REFRESH_MS}`);
    if (typeof m.provider !== 'string' || !ID_RE.test(m.provider))
        errors.push('provider id is required');
    if (!Array.isArray(m.permissions) || m.permissions.some(p => !CAPABILITIES.includes(p)))
        errors.push('permissions must be a list of known capabilities');
    return {ok: errors.length === 0, errors};
}

// ---- shared data hub -----------------------------------------------------------------------------------------------------

/** One schedule per provider, however many widgets use it. A provider is due when it has at least one visible, non-errored
 * subscriber and its shortest interval has passed since the last refresh. Manual and event widgets never make a provider due. */
export function createHub() {
    const subs = new Map();       // widgetId -> {provider, intervalMs, visible, errored}
    const last = new Map();       // provider -> time of the last refresh
    const live = s => s.visible && !s.errored;
    return {
        subscribe(widgetId, manifest, {visible = true} = {}) {
            if (!validateWidgetManifest(manifest).ok)
                return false;
            if (!subs.has(widgetId) && subs.size >= MAX_WIDGETS)
                return false;
            subs.set(widgetId, {provider: manifest.provider, intervalMs: manifest.refresh.policy === 'interval' ? manifest.refresh.intervalMs : null, visible, errored: false});
            return true;
        },
        unsubscribe(widgetId) {
            const s = subs.get(widgetId);
            subs.delete(widgetId);
            if (s && ![...subs.values()].some(x => x.provider === s.provider))
                last.delete(s.provider);
        },
        setVisible(widgetId, visible) { const s = subs.get(widgetId); if (s) s.visible = !!visible; },
        /** A failing widget is marked errored and skipped; the others keep refreshing. */
        reportError(widgetId) { const s = subs.get(widgetId); if (s) s.errored = true; },
        clearError(widgetId) { const s = subs.get(widgetId); if (s) s.errored = false; },
        isErrored: widgetId => subs.get(widgetId)?.errored === true,
        /** Providers to refresh at `now`. Empty when every subscriber is hidden or errored. */
        due(now) {
            const intervals = new Map();
            for (const s of subs.values())
                if (live(s) && s.intervalMs !== null)
                    intervals.set(s.provider, Math.min(intervals.get(s.provider) ?? Infinity, s.intervalMs));
            return [...intervals].filter(([p, iv]) => !last.has(p) || now - last.get(p) >= iv).map(([p]) => p);
        },
        markRefreshed(provider, now) { last.set(provider, now); },
        /** Ms until the next provider is due, or null when nothing needs scheduling (so the caller may stop its timer). */
        nextDelay(now) {
            const d = this.due(now);
            if (d.length)
                return 0;
            let best = null;
            const intervals = new Map();
            for (const s of subs.values())
                if (live(s) && s.intervalMs !== null)
                    intervals.set(s.provider, Math.min(intervals.get(s.provider) ?? Infinity, s.intervalMs));
            for (const [p, iv] of intervals) {
                const wait = Math.max(0, iv - (now - (last.get(p) ?? -Infinity)));
                best = best === null ? wait : Math.min(best, wait);
            }
            return best;
        },
        /** Widgets that read a provider, for delivering one fetch to all of them (errored and hidden ones excluded). */
        subscribers: provider => [...subs].filter(([, s]) => s.provider === provider && live(s)).map(([id]) => id),
        count: () => subs.size,
    };
}
