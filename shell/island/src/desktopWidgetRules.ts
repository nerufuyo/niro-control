// @ts-nocheck: plain rules, tested outside GJS (tests/island/desktopWidgetRules.test.js)
// SPDX-License-Identifier: GPL-3.0-or-later

// Where the widgets on the desktop stand (desktopWidgets.ts). They are all one size, so a place is a [column, row]: columns 0, 1… from the left
// edge and -1, -2… from the right one, so both sides always line up, on any screen. No GNOME here.

/** A widget, and the room between two and at the screen's edges, in CSS pixels. (No wider: the open island goes between the two sides of an HD laptop.) */
export const WIDTH = 300, HEIGHT = 164, GAP = 16;

/** Every place on a screen `width` × `height`, in the order they fill: as many columns on the left as on the right, what is left over in the middle free. */
export function placesOn({width, height}) {
    const fit = Math.floor((width - GAP) / (WIDTH + GAP)), rows = Math.max(0, Math.floor((height - GAP) / (HEIGHT + GAP)));
    const columns = fit > 1 ? Array.from({length: Math.floor(fit / 2)}, (_, i) => [i, -1 - i]).flat() : fit === 1 ? [0] : [];
    return columns.flatMap(column => Array.from({length: rows}, (_, row) => [column, row]));
}

/** A place's left top corner, from the screen's. */
export const cornerOf = ([column, row], {width}) => ({x: (column < 0 ? width : GAP) + column * (WIDTH + GAP), y: GAP + row * (HEIGHT + GAP)});

const same = (a, b) => String(a) === String(b);

/** Where each of `names` goes: the place kept for it (`kept`, by name) where this screen has it free, else the first free one. One that finds none is left out. */
export function arrange(names, kept, screen) {
    const free = placesOn(screen), at = {};
    const take = (name, place) => {
        const i = free.findIndex(each => same(each, place));
        if (i >= 0)
            [at[name]] = free.splice(i, 1);
    };
    names.forEach(name => take(name, kept[name]));
    names.filter(name => !at[name] && free.length).forEach(name => take(name, free[0]));
    return at;
}

/** Whether a widget with its corner at `x`, `y` is in the way of the island, `width` × `height` from the top middle of a screen `across` wide. */
export const inTheWay = ({x, y}, {width, height}, across) => y < height + GAP && x < (across + width) / 2 + GAP && x + WIDTH + GAP > (across - width) / 2;

/** The place whose corner is nearest to `x`, `y`. */
export function nearest({x, y}, screen) {
    const far = place => Math.hypot(cornerOf(place, screen).x - x, cornerOf(place, screen).y - y);
    return placesOn(screen).reduce((a, b) => far(b) < far(a) ? b : a);
}

/** What to keep once `name` is dropped on `place` (the widgets stand as `at` says): what stood there changes places with it. */
export function drop(name, place, at) {
    const other = Object.keys(at).find(each => same(at[each], place));
    return {...other && {[other]: at[name]}, [name]: place};
}

/** GNOME's icon for a WMO weather code. */
export function skyIcon(code, day = true) {
    const name = code <= 1 ? 'clear' : code === 2 ? 'few-clouds' : code === 3 ? 'overcast' : code <= 48 ? 'fog' : code >= 95 ? 'storm'
        : [71, 73, 75, 77, 85, 86].includes(code) ? 'snow' : 'showers';
    return `weather-${name}${!day && code <= 2 ? '-night' : ''}-symbolic`;
}
