// @ts-nocheck: written for the island, which is not typed yet
// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

// What the Meeting page says and draws, kept apart from GNOME so tests run it anywhere (tests/).

/** The columns a diagram has room for; a longer chain shares them. */
const MAX_COLUMNS = 4;
/** A diagram without arrows is laid out this many to a column. */
const PER_COLUMN = 3;
/** Room between columns for an arrow's label. */
const GAP_X = 34;
const GAP_Y = 6;
const MAX_NODE_HEIGHT = 24;
const MIN_NODE_HEIGHT = 12;

/** The meeting before any: what the page shows until island-daemon says. */
export const NO_MEETING = {phase: 'idle', started_ms: 0, ended_ms: 0, lines: [], heard: 0, reply: null, notes: null, auto: false, error: '', hint: ''};

/** How long it has gone: "4:07", or "1:02:09" from an hour. */
export function duration(ms) {
    const total = Math.max(0, Math.floor(ms / 1000));
    const [hours, minutes, seconds] = [Math.floor(total / 3600), Math.floor(total / 60) % 60, total % 60];
    const two = n => String(n).padStart(2, '0');
    return hours ? `${hours}:${two(minutes)}:${two(seconds)}` : `${minutes}:${two(seconds)}`;
}

/** The notes as Markdown, for pasting. */
export function notesText(notes) {
    if (!notes)
        return '';
    const list = items => items.map(item => `- ${item}`).join('\n');
    return [
        notes.summary && `## Summary\n${notes.summary}`,
        notes.decisions?.length && `## Decisions\n${list(notes.decisions)}`,
        notes.actions?.length && `## Action items\n${list(notes.actions)}`,
    ].filter(Boolean).join('\n\n');
}

/** `text` cut with "…" to fit `max`, as `measure` (the width of a string) says. */
export function fitText(text, max, measure) {
    if (measure(text) <= max)
        return text;
    let cut = text.length;
    while (cut > 1 && measure(`${text.slice(0, cut)}…`) > max)
        cut--;
    return `${text.slice(0, cut).trimEnd()}…`;
}

/** Each node's column: its distance from where the arrows start (an arrow back never lengthens it), squeezed into
 * `MAX_COLUMNS` for a long chain. */
function columns(diagram) {
    const {nodes, edges} = diagram;
    const index = new Map(nodes.map((node, i) => [node.id, i]));
    const rank = nodes.map(() => 0);
    // As many passes as nodes: a cycle stops lengthening where the passes end.
    for (let pass = 0; pass < nodes.length; pass++) {
        for (const {from, to} of edges) {
            const [a, b] = [index.get(from), index.get(to)];
            if (a !== undefined && b !== undefined && a !== b && rank[b] < rank[a] + 1 && rank[a] + 1 < nodes.length)
                rank[b] = rank[a] + 1;
        }
    }
    const deepest = Math.max(...rank);
    if (deepest === 0 && nodes.length > PER_COLUMN)
        return nodes.map((_node, i) => Math.floor(i / PER_COLUMN));
    return deepest + 1 > MAX_COLUMNS ? rank.map(r => Math.floor(r * MAX_COLUMNS / (deepest + 1))) : rank;
}

/** Lays `diagram` ({nodes: [{id, label}], edges: [{from, to, label}]}) out in `width` x `height` device pixels, left to
 * right: {nodes: [{id, label, x, y, w, h}], arrows: [{x1, y1, x2, y2, label}]}. `scale` is the pixels to a CSS pixel. */
export function layoutDiagram(diagram, width, height, scale = 1) {
    const [gapX, gapY, maxHeight, minHeight] = [GAP_X, GAP_Y, MAX_NODE_HEIGHT, MIN_NODE_HEIGHT].map(n => n * scale);
    const nodes = diagram?.nodes ?? [];
    if (!nodes.length)
        return {nodes: [], arrows: []};
    const column = columns({nodes, edges: diagram.edges ?? []});
    const count = Math.max(...column) + 1;
    const cell = Math.floor((width - gapX * (count - 1)) / count);
    const rows = Array.from({length: count}, () => []);
    nodes.forEach((node, i) => rows[column[i]].push(i));
    const tallest = Math.max(...rows.map(r => r.length));
    const h = Math.max(minHeight, Math.min(maxHeight, Math.floor((height - gapY * (tallest - 1)) / tallest)));
    const placed = new Map();
    rows.forEach((members, c) => {
        const top = (height - (members.length * h + (members.length - 1) * gapY)) / 2;
        members.forEach((i, row) => {
            placed.set(nodes[i].id, {id: nodes[i].id, label: nodes[i].label, x: c * (cell + gapX), y: top + row * (h + gapY), w: cell, h, column: c});
        });
    });
    const arrows = [];
    for (const edge of diagram.edges ?? []) {
        const [a, b] = [placed.get(edge.from), placed.get(edge.to)];
        if (!a || !b || a === b)
            continue;
        const label = edge.label ?? '';
        if (a.column < b.column)
            arrows.push({x1: a.x + a.w, y1: a.y + h / 2, x2: b.x, y2: b.y + h / 2, label});
        else if (a.column > b.column)
            arrows.push({x1: a.x, y1: a.y + h / 2, x2: b.x + b.w, y2: b.y + h / 2, label});
        else
            arrows.push(a.y < b.y ? {x1: a.x + a.w / 2, y1: a.y + h, x2: b.x + b.w / 2, y2: b.y, label} : {x1: a.x + a.w / 2, y1: a.y, x2: b.x + b.w / 2, y2: b.y + h, label});
    }
    return {nodes: [...placed.values()], arrows};
}
