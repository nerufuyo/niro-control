// SPDX-License-Identifier: GPL-3.0-or-later
// Where each window goes, for every layout. Pure: numbers in, rectangles out, so it is tested without a shell.
//
// `arrange(layout, count, area, options)` returns one rectangle `{x, y, width, height}` for each of `count` windows, in the
// order of the windows (the first is the master or the first tile). `area` is the work area of the monitor; the outer gap is
// taken from it here and the inner gap is kept between tiles.

export const LAYOUTS = [
    ['dwindle', 'Dwindle (BSP)', 'Splits the space in two again and again: the first window half, the next half of the rest'],
    ['spiral', 'Spiral', 'Like Dwindle, but the windows turn inwards around the middle'],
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
 * Each split of Dwindle: the space it divides, whether it divides it left/right (`wide`), and the share the window takes. A `spiral` changes
 * sides at every second split of a direction (`flip`): the window then takes the right or the lower part.
 */
export function dwindleSplits(n, area, gap, ratios = [], spiral = false) {
    const out = [];
    const turns = {true: 0, false: 0};
    let rest = area;
    for (let i = 0; i < n - 1; i++) {
        const wide = rest.width >= rest.height;   // a wide space splits into left and right, a tall one into top and bottom
        const share = clampRatio(ratios[i] ?? 0.5);
        const flip = spiral && turns[wide]++ % 2 === 1;
        out.push({rest, wide, share, flip});
        if (wide) {
            const aw = Math.round((rest.width - gap) * share);
            rest = rect(rest.x + (flip ? 0 : aw + gap), rest.y, rest.width - gap - aw, rest.height);
        } else {
            const ah = Math.round((rest.height - gap) * share);
            rest = rect(rest.x, rest.y + (flip ? 0 : ah + gap), rest.width, rest.height - gap - ah);
        }
    }
    out.last = rest;
    return out;
}

function dwindle(n, area, gap, ratios, spiral) {
    const splits = dwindleSplits(n, area, gap, ratios, spiral);
    const out = splits.map(({rest, wide, share, flip}) => {
        // the second half ends where the space ends: the rounding of the first never pushes it out
        const size = Math.round(((wide ? rest.width : rest.height) - gap) * share);
        return wide
            ? rect(rest.x + (flip ? rest.width - size : 0), rest.y, size, rest.height)
            : rect(rest.x, rest.y + (flip ? rest.height - size : 0), rest.width, size);
    });
    out.push(rect(splits.last.x, splits.last.y, splits.last.width, splits.last.height));
    return out;
}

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
function scrolling(n, area, gap, columnWidth, focus) {
    const width = Math.max(0.15, Math.min(1, columnWidth));
    const w = (area.width - gap * (Math.floor(1 / width) - 1)) * width;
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
 * @param layout one of LAYOUT_IDS
 * @param count how many windows
 * @param area `{x, y, width, height}`: the work area of the monitor
 * @param options `{gapInner, gapOuter, masterFactor (0.1 to 0.9), columnWidth (scrolling, share of the area), focus (index of the focused window: Scrolling, Accordion),
 *   ratios (Dwindle and Spiral: the share each split gives its first half), weights (Horizontal and Vertical: relative sizes)}`
 */
export function arrange(layout, count, area, options = {}) {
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
    case 'center-master': return centerMaster(count, a, gapInner, factor);
    case 'center-stage': return centerMaster(count, a, gapInner, factor, true);
    case 'center-pair': return centerPair(count, a, gapInner, factor);
    case 'grid': return grid(count, a, gapInner);
    case 'wide-grid': return grid(count, a, gapInner, nearSquare(count, a));
    case 'three-columns': return columns(count, a, gapInner, 3);
    case 'four-columns': return columns(count, a, gapInner, 4);
    case 'accordion': return accordion(count, a, gapInner, factor, options.focus ?? 0);
    case 'spiral': return dwindle(count, a, gapInner, options.ratios, true);
    case 'horizontal': return row(a, count, gapInner, options.weights);
    case 'vertical': return column(a, count, gapInner, options.weights);
    case 'scrolling': return scrolling(count, a, gapInner, options.columnWidth ?? 0.5, options.focus ?? 0);
    case 'monocle': return Array.from({length: count}, () => rect(a.x, a.y, a.width, a.height));
    default: return dwindle(count, a, gapInner, options.ratios);
    }
}

/** The area `arrange` works in: the work area less the outer gap. */
export const inner = (area, gapOuter) => rect(area.x + gapOuter, area.y + gapOuter, area.width - 2 * gapOuter, area.height - 2 * gapOuter);

/** Whether a layout lays windows side by side without overlap (all but Monocle, and Scrolling's hidden ones). */
export const overlaps = layout => layout === 'monocle';
