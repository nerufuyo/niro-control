// SPDX-License-Identifier: GPL-3.0-or-later
// Where each window goes, for every layout. Pure: numbers in, rectangles out, so it is tested without a shell.
//
// `arrange(layout, count, area, options)` returns one rectangle `{x, y, width, height}` for each of `count` windows, in the
// order of the windows (the first is the master or the first tile). `area` is the work area of the monitor; the outer gap is
// taken from it here and the inner gap is kept between tiles.

export const LAYOUTS = [
    ['dwindle', 'Dwindle (BSP)', 'Splits the space in two again and again; on a wide screen the right and the left half in turn'],
    ['spiral', 'Spiral', 'A large window on the left, the others turn inwards on the right'],
    ['spiral-right', 'Spiral right', 'A large window on the right, the others turn inwards on the left'],
    ['master-left', 'Master left', 'A large window on the left, the others stacked on the right'],
    ['master-right', 'Master right', 'A large window on the right, the others stacked on the left'],
    ['master-top', 'Master top', 'A large window above, the others in a row below'],
    ['grid', 'Grid', 'Equal cells in rows and columns'],
    ['horizontal', 'Horizontal split', 'Windows side by side, equal width'],
    ['vertical', 'Vertical split', 'Windows one above the other, equal height'],
    ['monocle', 'Monocle', 'Every window fills the area; the focused one is on top'],
    ['center-master', 'Center master', 'The main window in the middle, the others on both sides'],
    ['center-stage', 'Center stage', 'The main window stays in the middle, even alone: no window is stretched over a wide screen'],
    ['center-pair', 'Center pair', 'Two large windows in the middle, the others on both sides'],
    ['master-grid', 'Master and grid', 'A large window on the left, the others in a grid on the right'],
    ['grid-master', 'Grid and master', 'A large window on the right, the others in a grid on the left'],
    ['wide-grid', 'Wide grid', 'As many columns as keep the cells near square'],
    ['three-columns', 'Three columns', 'Three equal columns; more windows stack in them'],
    ['four-columns', 'Four columns', 'Four equal columns; more windows stack in them'],
    ['accordion', 'Accordion', 'All windows side by side; the focused one opens wide'],
    ['scrolling', 'Scrolling', 'Columns of a set width along a strip; the focused one stays in view'],
];
export const LAYOUT_IDS = LAYOUTS.map(l => l[0]);
/** The ones made for a screen much wider than high. */
export const WIDE_IDS = LAYOUT_IDS.slice(LAYOUT_IDS.indexOf('center-master'));
/** Whether an area is ultrawide (21:9 and more). */
export const isWide = area => area.width / area.height >= 2;

/**
 * The layouts whose id, name or description hold every word of `query` (case does not matter); all of them for an empty one.
 * On a wide screen (`wide`) the ones made for it come first.
 */
export function searchLayouts(query, wide = false) {
    const words = String(query ?? '').toLowerCase().split(/\s+/).filter(Boolean);
    const first = LAYOUTS.filter(([id]) => WIDE_IDS.includes(id) === wide), last = LAYOUTS.filter(([id]) => WIDE_IDS.includes(id) !== wide);
    return [...first, ...last].filter(([id, title, description]) => {
        const hay = `${id} ${title} ${description}`.toLowerCase();
        return words.every(w => hay.includes(w));
    });
}

const rect = (x, y, width, height) => ({x: Math.round(x), y: Math.round(y), width: Math.max(1, Math.round(width)), height: Math.max(1, Math.round(height))});

/** `n` equal parts of `length` with `gap` between them: [offset, size] pairs. */
function parts(length, n, gap) {
    const size = (length - gap * (n - 1)) / n;
    return Array.from({length: n}, (_, i) => [i * (size + gap), size]);
}

/** `n` parts of `length` with `gap` between them, in proportion to `weights` (equal when there are none). */
function weighted(length, n, gap, weights) {
    const w = Array.from({length: n}, (_, i) => Math.max(0.05, weights?.length === n ? weights[i] : 1));
    const total = w.reduce((a, b) => a + b, 0);
    const room = length - gap * (n - 1);
    const out = [];
    let at = 0;
    w.forEach((x, i) => {
        const size = i === n - 1 ? length - at : (room * x) / total;
        out.push([at, size]);
        at += size + gap;
    });
    return out;
}

const column = (area, n, gap, weights) => weighted(area.height, n, gap, weights).map(([o, s]) => rect(area.x, area.y + o, area.width, s));
const row = (area, n, gap, weights) => weighted(area.width, n, gap, weights).map(([o, s]) => rect(area.x + o, area.y, s, area.height));

/** A rectangle's tiles in a stack: top to bottom (`vertical`), or left to right. */
const stack = (area, n, gap, vertical) => (vertical ? column(area, n, gap) : row(area, n, gap));

const clampRatio = r => Math.max(0.1, Math.min(0.9, r));

/**
 * Each split of Dwindle, in the order the windows bring them: the space it divides (`rest`), whether left/right (`wide`), and the `share` that the
 * windows in `first` take of it from the `others`. `rects` has the windows' places. On a landscape area the windows after the second go to the right
 * and the left half in turn, and the left half is the mirror of the right one: the small windows are at both edges. A `spiral` stays one chain that
 * changes sides at every second split of a direction.
 */
export function dwindleSplits(n, area, gap, ratios = [], spiral = false) {
    const out = [], turns = {true: 0, false: 0}, all = Array.from({length: n}, (_, i) => i);
    out.rects = [];
    const split = (first, others, rest, mirrored) => {
        const wide = rest.width >= rest.height;   // a wide space splits into left and right, a tall one into top and bottom
        const at = others[0] - 1, share = clampRatio(ratios[at] ?? 0.5);
        const flip = (mirrored && wide) || (spiral && turns[wide]++ % 2 === 1);
        // the second part is what the first leaves: the rounding of the one never pushes the other out
        const room = (wide ? rest.width : rest.height) - gap, size = Math.round(room * share), left = room - size;
        const part = (from, length) => (wide ? rect(rest.x + from, rest.y, length, rest.height) : rect(rest.x, rest.y + from, rest.width, length));
        out[at] = {rest, wide, share, first, others};
        return flip ? [part(left + gap, size), part(0, left)] : [part(0, size), part(size + gap, left)];
    };
    const chain = (windows, rest, mirrored) => {
        for (; windows.length > 1; windows = windows.slice(1))
            [out.rects[windows[0]], rest] = split([windows[0]], windows.slice(1), rest, mirrored);
        out.rects[windows[0]] = rest;
    };
    if (n > 2 && !spiral && area.width >= area.height) {
        const isLeft = i => i === 0 || (i > 2 && i % 2 === 1), left = all.filter(isLeft), right = all.filter(i => !isLeft(i));
        const [l, r] = split(left, right, area, false);
        chain(left, l, true);
        chain(right, r, false);
    } else {
        chain(all, rect(area.x, area.y, area.width, area.height), false);
    }
    return out;
}

/** The same places with left and right changed over. */
const mirror = (area, rects) => rects.map(r => ({...r, x: 2 * area.x + area.width - r.x - r.width}));

/** The master on one side (`left`, `right`, `top`, `bottom`), `factor` of the space; the rest stacked on the other. */
function master(side, n, area, gap, factor) {
    if (n === 1) return [rect(area.x, area.y, area.width, area.height)];
    const horizontal = side === 'left' || side === 'right';
    const total = horizontal ? area.width : area.height;
    const big = (total - gap) * factor;
    const small = total - gap - big;
    const first = side === 'left' || side === 'top';
    const [m, s] = horizontal
        ? [rect(area.x + (first ? 0 : small + gap), area.y, big, area.height), rect(area.x + (first ? big + gap : 0), area.y, small, area.height)]
        : [rect(area.x, area.y + (first ? 0 : small + gap), area.width, big), rect(area.x, area.y + (first ? big + gap : 0), area.width, small)];
    return [m, ...stack(s, n - 1, gap, horizontal)];
}

/**
 * The master in the middle, the others alternately on the right and the left. With two windows it is a master on the left; on a `stage` it
 * keeps its place and its width however few there are.
 */
function centerMaster(n, area, gap, factor, stage = false) {
    if (n <= 2 && !stage) return master('left', n, area, gap, factor);
    const mid = (area.width - 2 * gap) * factor;
    const side = (area.width - 2 * gap - mid) / 2;
    const rightIdx = [], leftIdx = [];
    for (let i = 1; i < n; i++) (i % 2 === 1 ? rightIdx : leftIdx).push(i);
    const out = new Array(n);
    out[0] = rect(area.x + side + gap, area.y, mid, area.height);
    const right = column(rect(area.x + side + gap + mid + gap, area.y, side, area.height), rightIdx.length, gap);
    const left = column(rect(area.x, area.y, side, area.height), leftIdx.length, gap);
    rightIdx.forEach((w, i) => { out[w] = right[i]; });
    leftIdx.forEach((w, i) => { out[w] = left[i]; });
    return out;
}

/** The first two in the middle, `factor` of the space together; the others alternately on the right and the left. */
function centerPair(n, area, gap, factor) {
    if (n <= 2) return row(area, n, gap);
    const rightIdx = [], leftIdx = [];
    for (let i = 2; i < n; i++) (i % 2 === 0 ? rightIdx : leftIdx).push(i);
    const sides = leftIdx.length ? 2 : 1;
    const big = factor / 2, small = (1 - factor) / sides;
    const cols = row(area, 2 + sides, gap, leftIdx.length ? [small, big, big, small] : [big, big, small]);
    const out = new Array(n);
    [out[0], out[1]] = cols.slice(sides - 1);
    column(cols.at(-1), rightIdx.length, gap).forEach((r, i) => { out[rightIdx[i]] = r; });
    if (leftIdx.length) column(cols[0], leftIdx.length, gap).forEach((r, i) => { out[leftIdx[i]] = r; });
    return out;
}

/** How many columns keep the cells of `n` windows nearest to square, the wider ones of a shorter last row included. */
function nearSquare(n, area) {
    let best = 1, off = Infinity;
    for (let cols = 1; cols <= n; cols++) {
        const rows = Math.ceil(n / cols), h = area.height / rows;
        const worst = Math.max(...[cols, n - (rows - 1) * cols].map(k => Math.abs(Math.log(area.width / k / h))));
        if (worst < off) { best = cols; off = worst; }
    }
    return best;
}

/** One large window on the left, the others in a grid that suits the space they have. */
function masterGrid(n, area, gap, factor) {
    const [m, rest] = master('left', Math.min(2, n), area, gap, factor);
    return rest ? [m, ...grid(n - 1, rest, gap, nearSquare(n - 1, rest))] : [m];
}

/** Side by side, the focused one `factor` wide: less where the others would get under a tenth of the space each. */
function accordion(n, area, gap, factor, focus) {
    const open = Math.max(1 / n, Math.min(factor, 1 - 0.1 * (n - 1)));
    const f = Math.max(0, Math.min(n - 1, focus));
    return row(area, n, gap, Array.from({length: n}, (_, i) => (n === 1 ? 1 : i === f ? open : (1 - open) / (n - 1))));
}

function grid(n, area, gap, cols = Math.ceil(Math.sqrt(n))) {
    const rows = Math.ceil(n / cols);
    const out = [];
    column(area, rows, gap).forEach((r, ri) => {
        const inRow = Math.min(cols, n - ri * cols);   // the last row may be shorter: its windows are wider
        out.push(...row(r, inRow, gap));
    });
    return out;
}

/** `most` equal columns, the windows dealt out over them. */
function columns(n, area, gap, most) {
    const cols = Math.min(most, n);
    const colsRects = row(area, cols, gap);
    const per = Array.from({length: cols}, () => []);
    for (let i = 0; i < n; i++) per[i % cols].push(i);
    const out = new Array(n);
    per.forEach((idx, c) => column(colsRects[c], idx.length, gap).forEach((r, k) => { out[idx[k]] = r; }));
    return out;
}

/** Columns of `columnWidth` of the area, side by side; the ones that do not fit sit behind the nearest visible one (`hidden`). */
function scrolling(n, area, gap, columnWidth, focus, least = []) {
    const width = Math.max(0.15, Math.min(1, columnWidth));
    // no narrower than the widest minimum: that window would lie over the next column
    const w = Math.min(area.width, Math.max((area.width - gap * (Math.floor(1 / width) - 1)) * width, ...least.map(l => l.width)));
    const visible = Math.max(1, Math.floor((area.width + gap) / (w + gap)));
    const f = Math.max(0, Math.min(n - 1, focus));
    const firstVisible = Math.max(0, Math.min(n - visible, f - Math.floor((visible - 1) / 2)));
    const out = [];
    for (let i = 0; i < n; i++) {
        const at = Math.max(0, Math.min(visible - 1, i - firstVisible));
        const r = rect(area.x + at * (w + gap), area.y, w, area.height);
        if (i < firstVisible || i >= firstVisible + visible) r.hidden = true;
        // where the column is on the unbounded strip the view moves along: off the area for a hidden one
        r.strip = Math.round(area.x + (i - firstVisible) * (w + gap));
        out.push(r);
    }
    return out;
}

/**
 * The same tiles with the borders between them moved, so that every window has the size it insists on (`least`: `{width, height}` for each);
 * its neighbours give the room. The tiles are cut apart straight through, again and again, as the layouts put them together. Where two sides
 * ask for more than there is, each gets its part of what they ask.
 */
function makeRoom(rects, least, gap) {
    if (!rects.some((r, i) => r.width < least[i].width || r.height < least[i].height)) return rects;
    const out = [];
    const cut = tiles => {
        for (const [at, size, across] of [['x', 'width', 'height'], ['y', 'height', 'width']]) {
            const line = [...tiles].sort((a, b) => rects[a][at] - rects[b][at]);
            const end = k => Math.max(...line.slice(0, k).map(i => rects[i][at] + rects[i][size]));
            const k = line.findIndex((i, n) => n > 0 && rects[i][at] >= end(n) - 1);   // (-1: every tile is rounded by itself)
            if (k > 0) return {at, size, across, first: line.slice(0, k), second: line.slice(k)};
        }
        throw new Error('tiles that no straight line parts');
    };
    const needs = tiles => {
        if (tiles.length === 1) return least[tiles[0]];
        const {size, across, first, second} = cut(tiles), a = needs(first), b = needs(second);
        return {[size]: a[size] + gap + b[size], [across]: Math.max(a[across], b[across])};
    };
    const span = (tiles, at, size) => Math.max(...tiles.map(i => rects[i][at] + rects[i][size])) - Math.min(...tiles.map(i => rects[i][at]));
    const place = (tiles, space) => {
        if (tiles.length === 1) {
            out[tiles[0]] = space;
            return;
        }
        const {at, size, first, second} = cut(tiles), a = needs(first)[size], b = needs(second)[size];
        const room = space[size] - gap, was = span(first, at, size);
        const part = Math.round(a + b > room ? (room * a) / (a + b) : Math.max(a, Math.min(room - b, (room * was) / (was + span(second, at, size)))));
        place(first, {...space, [size]: part});
        place(second, {...space, [at]: space[at] + part + gap, [size]: room - part});
    };
    const all = rects.map((_, i) => i), [x, y] = ['x', 'y'].map(at => Math.min(...rects.map(r => r[at])));
    place(all, {x, y, width: span(all, 'x', 'width'), height: span(all, 'y', 'height')});
    return out;
}

/**
 * @param layout one of LAYOUT_IDS
 * @param count how many windows
 * @param area `{x, y, width, height}`: the work area of the monitor
 * @param options `{gapInner, gapOuter, masterFactor (0.1 to 0.9), columnWidth (scrolling, share of the area), focus (index of the focused window: Scrolling, Accordion),
 *   ratios (Dwindle and Spiral: the share each split gives its first half), weights (Horizontal and Vertical: relative sizes),
 *   least (`{width, height}` of each window: the size it does not get smaller than)}`
 */
export function arrange(layout, count, area, options = {}) {
    const rects = cells(layout, count, area, options);
    return options.least && layout !== 'monocle' && layout !== 'scrolling' ? makeRoom(rects, options.least, options.gapInner ?? 8) : rects;
}

function cells(layout, count, area, options) {
    if (count <= 0) return [];
    const gapInner = options.gapInner ?? 8;
    const gapOuter = options.gapOuter ?? 8;
    const factor = Math.max(0.1, Math.min(0.9, options.masterFactor ?? 0.55));
    // a single window does not need the gaps between tiles, only the one to the screen's edge
    const a = rect(area.x + gapOuter, area.y + gapOuter, area.width - 2 * gapOuter, area.height - 2 * gapOuter);
    switch (layout) {
    case 'master-left': return master('left', count, a, gapInner, factor);
    case 'master-right': return master('right', count, a, gapInner, factor);
    case 'master-top': return master('top', count, a, gapInner, factor);
    case 'master-grid': return masterGrid(count, a, gapInner, factor);
    case 'grid-master': return mirror(a, masterGrid(count, a, gapInner, factor));
    case 'center-master': return centerMaster(count, a, gapInner, factor);
    case 'center-stage': return centerMaster(count, a, gapInner, factor, true);
    case 'center-pair': return centerPair(count, a, gapInner, factor);
    case 'grid': return grid(count, a, gapInner);
    case 'wide-grid': return grid(count, a, gapInner, nearSquare(count, a));
    case 'three-columns': return columns(count, a, gapInner, 3);
    case 'four-columns': return columns(count, a, gapInner, 4);
    case 'accordion': return accordion(count, a, gapInner, factor, options.focus ?? 0);
    case 'spiral': return dwindleSplits(count, a, gapInner, options.ratios, true).rects;
    case 'spiral-right': return mirror(a, dwindleSplits(count, a, gapInner, options.ratios, true).rects);
    case 'horizontal': return row(a, count, gapInner, options.weights);
    case 'vertical': return column(a, count, gapInner, options.weights);
    case 'scrolling': return scrolling(count, a, gapInner, options.columnWidth ?? 0.5, options.focus ?? 0, options.least);
    case 'monocle': return Array.from({length: count}, () => rect(a.x, a.y, a.width, a.height));
    default: return dwindleSplits(count, a, gapInner, options.ratios).rects;
    }
}

/** The area `arrange` works in: the work area less the outer gap. */
export const inner = (area, gapOuter) => rect(area.x + gapOuter, area.y + gapOuter, area.width - 2 * gapOuter, area.height - 2 * gapOuter);

/** Whether a layout lays windows side by side without overlap (all but Monocle, and Scrolling's hidden ones). */
export const overlaps = layout => layout === 'monocle';
