// The panel's pure logic (no GTK): search, dependencies, shortcut conflicts. Tested with node.
import type {Item} from './types.js';

/** HTML entities in a text the schemas hand us (`&quot;`) turned into what they stand for. */
export function decodeEntities(text: string): string {
    return text.replace(/&(apos|quot|amp|lt|gt|#39);/g, (_m, name) =>
        ({apos: "'", '#39': "'", quot: '"', amp: '&', lt: '<', gt: '>'} as Record<string, string>)[name]);
}

const haystack = (item: Item) => [item.title, item.label ?? '', item.was ?? '', item.help, item.group, item.menu, item.key, ...(item.options ?? []).map(o => o.label)]
    .join(' ').toLowerCase();

/** Items matching every word of `query`, best first: a title hit beats a help hit beats a key or group hit. */
export function searchItems(catalog: Item[], query: string): Item[] {
    const words = query.toLowerCase().split(/\s+/).filter(Boolean);
    if (!words.length)
        return [];
    const scored: [number, number, Item][] = [];
    const holds = (text: (item: Item) => string) => catalog.some(i => words.every(w => text(i).includes(w)));
    // the long text of a setting counts only when nothing else has the words
    const text = holds(haystack) ? haystack : (item: Item) => `${haystack(item)} ${item.detail}`.toLowerCase();
    catalog.forEach((item, order) => {
        const all = text(item);
        if (!words.every(w => all.includes(w)))
            return;
        const names = [item.label ?? '', item.title].map(t => t.toLowerCase()), title = names.join(' ');
        let score = 0;
        for (const w of words) {
            if (names.some(t => t.startsWith(w))) score += 4;
            else if (title.includes(w)) score += 3;
            else if (item.help.toLowerCase().includes(w)) score += 2;
            else score += 1;
        }
        scored.push([score, order, item]);
    });
    return scored.sort((a, b) => b[0] - a[0] || a[1] - b[1]).map(s => s[2]);
}

/** Letters to add, drop or change to turn `a` into `b`. */
function distance(a: string, b: string): number {
    let row = Array.from({length: b.length + 1}, (_v, i) => i);
    for (let i = 1; i <= a.length; i++) {
        const next = [i];
        for (let j = 1; j <= b.length; j++) next[j] = Math.min(row[j] + 1, next[j - 1] + 1, row[j - 1] + Number(a[i - 1] !== b[j - 1]));
        row = next;
    }
    return row[b.length];
}

/** The query with each word nothing is called put right to the nearest word of a title ("conrer" is "corner"); null when that finds nothing either. */
export function suggestQuery(catalog: Item[], query: string): string | null {
    const known = [...new Set(catalog.flatMap(i => `${i.title} ${i.group}`.toLowerCase().match(/[a-z]{3,}/g) ?? []))];
    const words = query.toLowerCase().split(/\s+/).filter(Boolean).map(w => {
        if (searchItems(catalog, w).length) return w;
        const best = known.map(k => [distance(w, k), k] as [number, string]).sort((a, b) => a[0] - b[0])[0];
        return best && best[0] <= Math.max(1, Math.floor(w.length / 3)) ? best[1] : w;
    }).join(' ');
    return words !== query.toLowerCase().trim() && searchItems(catalog, words).length ? words : null;
}

/** A help text cut at the first place where it can stop: what fits on the one line under a title. */
export function brief(text: string, limit = 78): string {
    let t = text.replace(/\s+/g, ' ').trim();
    if (t.length > limit) t = t.replace(/\s*\([^)]*\)?/g, '');
    for (const stop of ['. ', ': ', '; ', ', ']) {
        const at = t.indexOf(stop);
        if (t.length > limit && at > 12 && at < limit) t = t.slice(0, at);
    }
    return t.replace(/\.$/, '');
}

/** What a value reads as: "On", "38 px", "Bottom"; '' when it has no short form (a list, a shadow, a shortcut). */
export function valueText(item: Item, value: unknown): string {
    switch (item.kind) {
    case 'switch': return value ? 'On' : 'Off';
    case 'slider': case 'stepper': return `${Number(value).toFixed(item.digits ?? 0)}${item.unit ? ` ${item.unit}` : ''}`;
    case 'select': return item.options?.find(o => String(o.value) === String(value))?.label ?? String(value);
    case 'color': case 'text': return String(value);
    default: return '';
    }
}

/** The value a setting starts with, as valueText says it: the catalog keeps the schema's own text. */
export function defaultText(item: Item): string {
    if (item.kind === 'text' && !item.default) return 'empty';
    return valueText(item, item.kind === 'switch' ? item.default === 'true' : item.default);
}

/** Whether `item`'s dependency holds, given a way to read the value of another item. */
export function dependencyMet(item: Item, valueOf: (id: string) => unknown): boolean {
    const dep = item.depends;
    if (!dep)
        return true;
    const value = valueOf(dep.id);
    switch (dep.op) {
    case 'on': return value === true;
    case 'off': return value === false;
    case 'eq': return String(value) === dep.value;
    case 'ne': return String(value) !== dep.value;
    }
}

/** Whether the row of `item` should be disabled: its dependency fails and was verified. An unverified rule only hints, it never blocks. */
export function dependencyBlocks(item: Item, valueOf: (id: string) => unknown): boolean {
    return !!item.depends && !item.depends.unverified && !dependencyMet(item, valueOf);
}

// ---- Shortcuts

const MODIFIERS = ['Primary', 'Control', 'Alt', 'Shift', 'Super', 'Meta', 'Hyper'];

/** `<Alt><Super>m` and `<Super><Alt>M` are the same shortcut: modifiers sorted, the key lower-cased. */
export function normalizeAccel(accel: string): string {
    const mods = [...accel.matchAll(/<([^>]+)>/g)].map(m => m[1].replace('Ctrl', 'Control'));
    const key = accel.replace(/<[^>]+>/g, '').trim().toLowerCase();
    return [...mods.map(m => m.toLowerCase())].sort().map(m => `<${m}>`).join('') + key;
}

export interface Binding {owner: string; accel: string; /** the setting that holds it, when it is one of ours */ binding?: any}

/** The first of `taken` that uses `accel` (an item's own current shortcut excluded by the caller), or null. */
export function findConflict(accel: string, taken: Binding[]): Binding | null {
    const wanted = normalizeAccel(accel);
    if (!wanted)
        return null;
    return taken.find(t => normalizeAccel(t.accel) === wanted) ?? null;
}

/** A shortcut needs a modifier, unless it is a function key. */
export function hasModifier(accel: string): boolean {
    return MODIFIERS.some(m => accel.includes(`<${m}>`)) || /^(F\d{1,2}|XF86\w+)$/.test(accel.replace(/<[^>]+>/g, ''));
}

const ORDER = ['Primary', 'Control', 'Super', 'Alt', 'Shift', 'Meta', 'Hyper'];

/** The way the schemas write a shortcut (`<Super><Alt>m`), whatever order GTK names the modifiers in. */
export function canonicalAccel(accel: string): string {
    const mods = [...accel.matchAll(/<([^>]+)>/g)].map(m => m[1]);
    const key = accel.replace(/<[^>]+>/g, '');
    return [...mods].sort((a, b) => ORDER.indexOf(a) - ORDER.indexOf(b)).map(m => `<${m}>`).join('') + key;
}

// ---- Undo

interface Target {read(): unknown; write(v: any): void; reset(): void; isDefault(): boolean}
interface Entry {title: string; at: number; first: unknown; puts: Map<unknown, () => void>}
/** What was changed in this window, newest last: one entry for one thing the person did, however many settings it wrote. */
export class History {
    entries: Entry[] = [];
    onChange = () => {};
    private open: Entry | null = null;
    private muted = false;

    /** Runs `act`, which writes `target`. A slider's many writes are one entry; so is what the write sets off (a preset writes its values). */
    record(target: Target, title: string, act: () => void, at = Date.now()) {
        if (this.muted) return act();
        const last = this.entries.at(-1), before = target.read(), wasDefault = target.isDefault();
        const put = () => wasDefault ? target.reset() : target.write(before);
        if (this.open) { if (!this.open.puts.has(target)) this.open.puts.set(target, put); return act(); }
        if (typeof before !== 'boolean' && last?.first === target && at - last.at < 1000) { last.at = at; return this.within(last, act); }
        const entry: Entry = {title, at, first: target, puts: new Map([[target, put]])};
        this.within(entry, act);
        if (JSON.stringify(target.read()) !== JSON.stringify(before)) this.push(entry);
    }

    /** Several writes as one entry (a tone, a whole section put back). */
    together(title: string, act: () => void) {
        if (this.muted || this.open) return act();
        const entry: Entry = {title, at: 0, first: null, puts: new Map()};
        this.within(entry, act);
        if (entry.puts.size) this.push(entry);
    }

    /** Writes the panel makes by itself (a preset's name kept in step): part of the change that caused them, never one of their own. */
    quietly(act: () => void) {
        if (this.open || this.muted) return act();
        this.muted = true;
        try { act(); } finally { this.muted = false; }
    }

    /** A change made elsewhere that knows how to take itself back (a profile). */
    add(title: string, undo: () => void): Entry { const entry = {title, at: 0, first: null, puts: new Map([[undo, undo]])}; this.push(entry); return entry; }

    /** Takes the newest change back (or `entry`); its title, or null when there is none. */
    undo(entry = this.entries.at(-1)): string | null {
        if (!entry || !this.entries.includes(entry)) return null;
        this.entries.splice(this.entries.indexOf(entry), 1);
        this.muted = true;
        try { [...entry.puts.values()].reverse().forEach(put => put()); } finally { this.muted = false; this.onChange(); }
        return entry.title;
    }

    private within(entry: Entry, act: () => void) { const outer = this.open; this.open = entry; try { act(); } finally { this.open = outer; } }
    private push(entry: Entry) { this.entries.push(entry); if (this.entries.length > 50) this.entries.shift(); this.onChange(); }
}
