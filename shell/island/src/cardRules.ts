// @ts-nocheck: plain rules, tested outside GJS (tests/island/cardRules.test.js)
// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

// What the open island's cards and the circles beside it show: which page is which tile, what runs besides the one on show, and how a
// card tells an update from another card. No GNOME here.

/** Every page as the "All" card lists it, five to a row: its name there, its icon and its colour. */
export const TILES = {
    music: {label: 'Music', icon: 'island-music', tint: '#ff8fb1'},
    notifications: {label: 'Alerts', title: 'Notifications', icon: 'island-bell', tint: '#8fd3f0'},
    focus: {label: 'Timer', icon: 'island-timer', tint: '#f5b84b'},
    reminders: {label: 'Reminders', icon: 'island-tasks', tint: '#3ddc84'},
    calendar: {label: 'Calendar', icon: 'island-calendar', tint: '#ff6b61'},
    shelf: {label: 'Shelf', icon: 'island-shelf', tint: '#a9bccb'},
    niro: {label: 'Phones', icon: 'island-smartphone', tint: '#5fe0d0'},
    devices: {label: 'Devices', icon: 'island-headphones', tint: '#5ab0ff'},
    meeting: {label: 'Meeting', icon: 'island-meeting', tint: '#5ab0ff'},
    call: {label: 'Call', icon: 'island-phone', tint: '#3ddc84'},
    usage: {label: 'AI usage', icon: 'island-gauge', tint: '#d97757'},
    apps: {label: 'Screen time', icon: 'island-apps', tint: '#c79bff'},
    system: {label: 'System', icon: 'island-bolt', tint: '#5fe0d0'},
    power: {label: 'Power', icon: 'island-power', tint: '#3ddc84'},
    controls: {label: 'Controls', icon: 'island-settings', tint: '#c3cbd4'},
};
export const TILES_PER_ROW = 5;

/** The page names in tiles of `TILES_PER_ROW`, those not in `available` left out. */
export function tileRows(available) {
    const names = Object.keys(TILES).filter(name => available.includes(name));
    const rows = [];
    for (let i = 0; i < names.length; i += TILES_PER_ROW)
        rows.push(names.slice(i, i + TILES_PER_ROW));
    return rows;
}

/** What runs now, the most pressing first. */
export const LIVE_ORDER = ['call', 'recording', 'meeting', 'music', 'focus', 'usage'];

/**
 * The circles beside the island: of the `live` things all but `shown` (the one the island itself is about), at most `most` of them.
 * The first goes to the right, the second to the left, so two sit evenly; more than fit are counted on the left one (`more`).
 */
export function circlesFor(live, shown, most) {
    const rest = LIVE_ORDER.filter(name => live.includes(name) && name !== shown);
    const [right = null, left = null] = rest.slice(0, Math.max(0, most));
    return {left, right, more: most >= 2 ? Math.max(0, rest.length - 2) : 0};
}

/** The seven days of `today`'s week, from `firstDay` (0 Sunday, 1 Monday). */
export function weekOf(today, firstDay = 1) {
    const back = (today.getDay() - firstDay + 7) % 7;
    return Array.from({length: 7}, (_, i) => new Date(today.getFullYear(), today.getMonth(), today.getDate() - back + i));
}

/** Shares of `values` against their sum, the first `most` alone and the others as one; [] for nothing. */
export function shares(values, most = 3) {
    const total = values.reduce((sum, value) => sum + Math.max(0, value), 0);
    if (!total)
        return [];
    const head = values.slice(0, most).map(value => Math.max(0, value) / total);
    const rest = values.slice(most).reduce((sum, value) => sum + Math.max(0, value), 0) / total;
    return rest > 0 ? [...head, rest] : head;
}

/** What only moves on (a time, a level) is not part of a card's shape: with the same shape a card is updated in place, so a button
 * under the pointer is never replaced. */
const MOVES = ['title', 'sub', 'value', 'line', 'foot', 'note', 'art', 'data', 'source', 'on'];

/** `card`'s shape as a string: which parts it has and what its buttons say. */
export function shapeOf(card) {
    return JSON.stringify(card, (key, value) => typeof value === 'function' ? undefined
        : MOVES.includes(key) ? (Array.isArray(value) ? `list${value.length}` : value === undefined || value === null ? null : 1) : value);
}
