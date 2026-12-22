// The desktop in small on the panel's first page: where each part is drawn, from the settings in force. Pure, so node can check that every
// part keeps a place of its own whatever the dock's side or the icons' size.
import type {Menu} from './types.js';

export interface Spot {x: number; y: number; w: number; h: number; r: number}
export type Spots = Record<Menu, Spot>;
export interface DeskValues {iconSize?: number; position?: number; bar?: boolean; pill?: boolean; radius?: number; tiled?: boolean; gap?: number}
export const ICONS = 7;
/** The size the drawing is made for; anything else scales it. */
const DESK_W = 588, DESK_H = 184;
/** The drawn length of a real one: the drawn dock's icons are 13 px for 40. */
const MINI = 13 / 40;

const clamp = (n: number, lo: number, hi: number) => Math.min(hi, Math.max(lo, n));

/** `icon` and `pad` are the drawn icon and the room around it; `windows` the drawn windows (two when they are tiled), inside the Windows spot. */
export function deskLayout(w: number, h: number, v: DeskValues): {k: number; spots: Spots; icon: number; pad: number; windows: Spot[]} {
    const k = Math.max(0.5, Math.min(w / DESK_W, h / DESK_H)), edge = 9 * k;   // (room for the outline of a chosen dock)
    const side = !v.bar && (v.position === 1 || v.position === 2), top = !v.bar && v.position === 3;
    const icon = clamp((v.iconSize ?? 40) * MINI, 8, side ? 17 : 20) * k, pad = 6 * k;
    const long = v.bar ? w : ICONS * icon + (ICONS + 1) * pad, deep = icon + 8 * k;
    const island: Spot = {x: (w - 70 * k) / 2, y: v.pill ? edge : 0, w: 70 * k, h: 14 * k, r: 7 * k};
    const dock: Spot = side ? {x: v.position === 1 ? edge : w - edge - deep, y: (h - long) / 2, w: deep, h: long, r: 10 * k}
        : {x: (w - long) / 2, y: top ? island.y + island.h + edge : h - deep - (v.bar ? 0 : edge), w: long, h: deep, r: v.bar ? 0 : 10 * k};
    // the window takes the middle of what the island and the dock leave
    const from = (top ? dock.y + dock.h : island.y + island.h) + 14 * k, to = (side || top ? h - edge : dock.y) - 12 * k;
    const ww = (v.tiled ? 300 : 252) * k, wh = Math.min(ww * 0.6, to - from);
    const windows: Spot = {x: (w - ww) / 2, y: from + (to - from - wh) / 2, w: ww, h: wh, r: Math.min((v.radius ?? 12) * 0.75 * k, wh / 2)};
    const gap = clamp((v.gap ?? 8) * 0.5, 0, 20) * k, half = (ww - gap) / 2;
    const search: Spot = {x: (w - 120 * k) / 2, y: windows.y + wh * 0.32, w: 120 * k, h: 18 * k, r: 9 * k};
    return {k, icon, pad, spots: {Look: {x: 4, y: 4, w: w - 8, h: h - 8, r: 14}, Island: island, Windows: windows, Search: search, Dock: dock},
        windows: v.tiled ? [{...windows, w: half}, {...windows, x: windows.x + half + gap, w: half}] : [windows]};
}

/** Look is the whole desk, so its dot and its name stand in a top corner: the left one, unless the dock is there. */
const lookRight = (s: Spots) => s.Dock.h > s.Dock.w && s.Dock.x < s.Windows.x;
/** Where the dot of a part that is not chosen goes: a corner of the part. */
export function dotPlace(menu: Menu, spots: Spots): {x: number; y: number} {
    const s = spots[menu];
    if (menu === 'Look') return {x: lookRight(spots) ? s.x + s.w - 22 : s.x + 22, y: s.y + 22};
    return {x: s.x + s.w, y: menu === 'Island' ? s.y + s.h : s.y};
}

/** Where the name of a chosen part goes: beside its outline, on the side with room for it, else above. */
export function namePlace(menu: Menu, spots: Spots, w: number, h: number, nw: number, nh: number): {x: number; y: number} {
    const s = spots[menu];
    if (menu === 'Look') return {x: lookRight(spots) ? s.x + s.w - 12 - nw : s.x + 12, y: s.y + 12};
    const gap = 14, y = clamp(s.y + (s.h - nh) / 2, 6, h - nh - 6);
    if (s.x + s.w + gap + nw <= w - 6) return {x: s.x + s.w + gap, y};
    if (s.x - gap - nw >= 6) return {x: s.x - gap - nw, y};
    return {x: (w - nw) / 2, y: s.y > h / 2 ? s.y - gap - nh : s.y + s.h + gap};
}
