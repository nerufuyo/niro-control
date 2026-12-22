// Changing a setting in its own row: which control it gets, the next value, and what may be written. Pure, so node tests it.
import type {Item} from './types.js';

export type Control = 'switch' | 'number' | 'segments' | 'cycle';

/** The settings a look preset is made of (control/src/appearance.ts): one changed by hand makes the preset "custom". */
export const PRESET_KEYS = ['opacity', 'blur', 'blur-strength', 'sidebar-opacity', 'content-opacity', 'elevated-opacity', 'performance-mode'];

const ROOM = 244;       // the widest a row's choices may be: what is left still holds the setting's name
/** Every choice is as wide as the longest, so the strip stays even. */
export const segmentWidth = (item: Item): number => Math.round(Math.max(...item.options!.map(o => o.label.length)) * 6.7) + 20;

/** The control of `item`, or null for one that is changed in Niro Control only (the index gives no `source` for those). */
export function controlOf(item: Item): Control | null {
    if (!item.source) return null;
    if (item.kind === 'switch') return 'switch';
    if (item.kind === 'select') return !item.options?.length ? null : item.options.length * segmentWidth(item) <= ROOM ? 'segments' : 'cycle';
    return item.min !== undefined && item.max !== undefined ? 'number' : null;
}

/** `n` on the setting's own steps, inside its range. */
export function fit(item: Item, n: number): number {
    const {min = 0, max = 0, step = 1, digits = 0} = item;
    return Number(Math.min(max, Math.max(min, min + Math.round((n - min) / step) * step)).toFixed(digits));
}

/** One press of an arrow: a step, or several where the range is so long that a step would not be felt. */
const press = ({min = 0, max = 0, step = 1}: Item): number => step * ((max - min) / step > 400 ? 10 : (max - min) / step > 120 ? 5 : 1);

/** What Left (-1) or Right (1) makes of `value`; the same value at an end. */
export function nextValue(item: Item, value: unknown, dir: -1 | 1): unknown {
    switch (controlOf(item)) {
    case 'switch': return dir > 0;
    case 'number': return fit(item, Number(value) + dir * press(item));
    case null: return value;
    }
    const all = item.options!, at = all.findIndex(o => o.value === value);
    return all[Math.min(all.length - 1, Math.max(0, at + dir))].value;
}

/** Whether `value` may be written: the right type, inside the range, one of the choices. */
export function allowed(item: Item, value: unknown): boolean {
    switch (controlOf(item)) {
    case 'switch': return typeof value === 'boolean';
    case 'number': return typeof value === 'number' && value >= item.min! && value <= item.max!;
    case null: return false;
    }
    return item.options!.some(o => o.value === value);
}

export function valueText(item: Item, value: unknown): string {
    if (controlOf(item) !== 'number') return item.options?.find(o => o.value === value)?.label ?? String(value);
    return `${Number(value).toFixed(item.digits ?? 0)}${item.unit === '%' ? '%' : item.unit ? ` ${item.unit}` : ''}`;
}
