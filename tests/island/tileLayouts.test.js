// The tiling layouts: every window gets room inside the area, windows do not overlap (but in Monocle), gaps are kept.
import assert from 'node:assert/strict';
import {test} from 'node:test';

import {arrange, LAYOUT_IDS, LAYOUTS, WIDE_IDS} from '../../shell/tile/layouts.js';

const AREA = {x: 0, y: 32, width: 2560, height: 1048};
const OPT = {gapInner: 10, gapOuter: 12, masterFactor: 0.55, columnWidth: 0.5, focus: 0};
const hit = (a, b) => a.x < b.x + b.width && b.x < a.x + a.width && a.y < b.y + b.height && b.y < a.y + a.height;

test('there are twenty layouts, each named once, half of them for wide screens', () => {
    assert.equal(LAYOUTS.length, 20);
    assert.equal(new Set(LAYOUT_IDS).size, 20);
    assert.equal(WIDE_IDS.length, 10);
});

for (const layout of LAYOUT_IDS) {
    test(`${layout}: one rectangle per window, inside the area, none empty`, () => {
        for (let n = 1; n <= 12; n++) {
            const rects = arrange(layout, n, AREA, OPT);
            assert.equal(rects.length, n, `${layout} ${n}`);
            for (const r of rects) {
                assert.ok(r.width > 0 && r.height > 0, `${layout} ${n} empty`);
                assert.ok(r.x >= AREA.x + OPT.gapOuter - 1 && r.y >= AREA.y + OPT.gapOuter - 1, `${layout} ${n} outside (start)`);
                assert.ok(r.x + r.width <= AREA.x + AREA.width - OPT.gapOuter + 1 && r.y + r.height <= AREA.y + AREA.height - OPT.gapOuter + 1, `${layout} ${n} outside (end)`);
            }
        }
    });
    if (layout !== 'monocle') test(`${layout}: windows in view do not overlap`, () => {
        for (let n = 1; n <= 12; n++) {
            const rects = arrange(layout, n, AREA, OPT).filter(r => !r.hidden);
            for (let i = 0; i < rects.length; i++)
                for (let j = i + 1; j < rects.length; j++)
                    assert.ok(!hit(rects[i], rects[j]), `${layout} ${n}: ${i} and ${j} overlap`);
        }
    });
}

test('a single window fills the area less the outer gap', () => {
    for (const layout of LAYOUT_IDS.filter(l => l !== 'scrolling' && l !== 'center-stage')) assert.deepEqual(arrange(layout, 1, AREA, OPT)[0], {x: 12, y: 44, width: 2536, height: 1024}, layout);
});

test('scrolling: a single window is one column wide', () => {
    const [r] = arrange('scrolling', 1, AREA, OPT);
    assert.ok(r.width < AREA.width / 2 + 1 && r.height === 1024);
});

test('the master gets its share on the side the layout names', () => {
    const left = arrange('master-left', 3, AREA, OPT);
    const right = arrange('master-right', 3, AREA, OPT);
    assert.ok(left[0].x < left[1].x && right[0].x > right[1].x);
    assert.ok(Math.abs(left[0].width / (left[0].width + left[1].width) - 0.55) < 0.01);
    const centre = arrange('center-master', 3, AREA, OPT);
    assert.ok(centre[1].x > centre[0].x && centre[2].x < centre[0].x, 'the others sit on both sides of the centre');
});

test('on an ultrawide: the main window keeps the middle, a pair shares it, and the cells stay near square', () => {
    const wide = {x: 0, y: 0, width: 3840, height: 1600}, opt = {...OPT, gapInner: 8, gapOuter: 8};
    const middle = r => r.x + r.width / 2;
    const alone = arrange('center-stage', 1, wide, opt)[0];
    for (const n of [1, 2, 3, 6]) assert.deepEqual(arrange('center-stage', n, wide, opt)[0], alone, `the stage moves with ${n} windows`);
    assert.ok(Math.abs(middle(alone) - 1920) <= 1 && alone.width < 2200);
    const pair = arrange('center-pair', 6, wide, opt);
    assert.ok(Math.abs(middle(pair[0]) + middle(pair[1]) - 3840) <= 2 && pair[0].width === pair[1].width, 'the pair is even about the middle');
    assert.ok(pair[2].x > pair[1].x && pair[3].x < pair[0].x && pair[4].x === pair[2].x);
    const cols = (layout, n) => new Set(arrange(layout, n, wide, opt).map(r => r.x)).size;
    assert.deepEqual([3, 4, 8].map(n => cols('wide-grid', n)), [3, 4, 4]);
    assert.equal(cols('four-columns', 9), 4);
    const main = arrange('master-grid', 5, wide, opt);
    assert.equal(new Set(main.slice(1).map(r => r.x)).size, 2, 'the other four are two by two');
});

test('accordion opens the focused window, and leaves the others a tenth of the screen', () => {
    const r = arrange('accordion', 4, AREA, {...OPT, focus: 2});
    assert.ok(r[2].width > 3 * r[0].width && r[0].width === r[1].width);
    for (const n of [6, 9, 12]) {
        const widths = arrange('accordion', n, AREA, OPT).map(x => x.width);
        assert.ok(widths[0] >= widths[1] - 1 && widths[1] >= (2536 - 10 * (n - 1)) * Math.min(0.1, 1 / n) - 1, `${n}: ${widths}`);
    }
});

test('spiral turns inwards: left, top, right, bottom', () => {
    const r = arrange('spiral', 5, {x: 0, y: 0, width: 1600, height: 1000}, {gapInner: 0, gapOuter: 0});
    assert.ok(r[0].x === 0 && r[1].y === 0 && r[1].x === 800);
    assert.ok(r[2].x > r[3].x && r[3].y > r[4].y, JSON.stringify(r));
});

test('on a landscape screen Dwindle fills both halves, the small windows at both edges; on a portrait one the first stays on top', () => {
    for (const area of [AREA, {x: 1080, y: 296, width: 1920, height: 1080}, {x: 0, y: 0, width: 3840, height: 1600}]) {
        const middle = area.x + area.width / 2;
        for (let n = 2; n <= 12; n++) {
            const r = arrange('dwindle', n, area, OPT), left = r.filter(w => w.x + w.width / 2 < middle);
            assert.ok(Math.abs(n - 2 * left.length) <= 1, `${n} windows, ${left.length} on the left`);
            if (n % 2) continue;
            const mirrored = left.map(w => 2 * middle - w.x - w.width);
            assert.ok(mirrored.every(x => r.some(w => Math.abs(w.x - x) <= 2)), `${n}: the halves are no mirror of each other`);
        }
    }
    const tall = arrange('dwindle', 5, {x: 0, y: 0, width: 1080, height: 1920}, OPT);
    assert.ok(tall[0].width === 1056 && tall.slice(1).every(w => w.y > tall[0].y + tall[0].height));
});

test('the layouts with a large window have one for each side', () => {
    for (const [a, b] of [['spiral', 'spiral-right'], ['master-left', 'master-right'], ['master-grid', 'grid-master']])
        for (const n of [2, 5]) {
            const [l, r] = [a, b].map(id => arrange(id, n, AREA, OPT));
            assert.ok(l[0].x < l[1].x && r[0].x > r[1].x && l[0].width === r[0].width, `${a} and ${b}`);
        }
});

test('the innermost split of a direction around a window says its size, which is how a resize is kept', async () => {
    const {dwindleSplits} = await import('../../shell/tile/layouts.js');
    for (const spiral of [false, true]) for (let n = 2; n <= 9; n++) {
        const splits = dwindleSplits(n, {x: 0, y: 0, width: 2536, height: 1024}, 10, [0.6, 0.4, 0.7], spiral);
        assert.ok(splits.length === n - 1 && splits.every(Boolean));
        splits.rects.forEach((r, i) => [[true, 'width'], [false, 'height']].forEach(([wide, size]) => {
            const sp = splits.findLast(x => x.wide === wide && [...x.first, ...x.others].includes(i));
            if (sp) assert.ok(Math.abs(r[size] - (sp.rest[size] - 10) * (sp.first.includes(i) ? sp.share : 1 - sp.share)) <= 1, `${n}: window ${i} ${size}`);
        }));
    }
});

test('the gap between tiles is the inner gap', () => {
    const [a, b] = arrange('horizontal', 2, AREA, OPT);
    assert.equal(b.x - (a.x + a.width), 10);
    const [c, d] = arrange('vertical', 2, AREA, OPT);
    assert.equal(d.y - (c.y + c.height), 10);
});

test('grid: 5 windows are two rows, the shorter row wider', () => {
    const r = arrange('grid', 5, AREA, OPT);
    assert.equal(r.filter(x => x.y === r[0].y).length, 3);
    assert.ok(r[3].width > r[0].width);
});

test('scrolling keeps the focused column in view and hides the ones that do not fit', () => {
    const r = arrange('scrolling', 6, AREA, {...OPT, focus: 5});
    assert.ok(!r[5].hidden && !r[4].hidden);
    assert.ok(r[0].hidden && r[1].hidden);
    const first = arrange('scrolling', 6, AREA, {...OPT, focus: 0});
    assert.ok(!first[0].hidden && first[5].hidden);
});

test('scrolling: every column has its place on the strip, the hidden ones off the area', () => {
    const r = arrange('scrolling', 6, AREA, {...OPT, focus: 3});
    const step = r[1].strip - r[0].strip;
    assert.ok(step > 0 && r.every((c, i) => i === 0 || Math.abs(c.strip - r[i - 1].strip - step) <= 1), 'evenly spaced, in order');
    for (const c of r)
        assert.ok(c.hidden ? c.strip + c.width <= AREA.x + 12 || c.strip >= AREA.x + AREA.width - 12 : c.strip === c.x);
});

test('monocle: all the same rectangle', () => {
    const r = arrange('monocle', 4, AREA, OPT);
    for (const x of r) assert.deepEqual(x, r[0]);
});

test('a nonsense count gives nothing, an unknown layout is Dwindle', () => {
    assert.deepEqual(arrange('grid', 0, AREA, OPT), []);
    assert.deepEqual(arrange('nope', 3, AREA, OPT), arrange('dwindle', 3, AREA, OPT));
});

test('dwindle ratios move the splits, the windows still do not overlap or leave the area', async () => {
    const {dwindleSplits} = await import('../../shell/tile/layouts.js');
    const even = arrange('dwindle', 3, AREA, OPT);
    const wide = arrange('dwindle', 3, AREA, {...OPT, ratios: [0.7]});
    assert.ok(wide[0].width > even[0].width && wide[1].x > even[1].x);
    for (let n = 2; n <= 8; n++) {
        const rects = arrange('dwindle', n, AREA, {...OPT, ratios: [0.3, 0.8, 0.5, 0.2]});
        for (let i = 0; i < n; i++) {
            assert.ok(rects[i].x >= 12 && rects[i].x + rects[i].width <= 2548 + 1 && rects[i].y + rects[i].height <= 1068 + 1);
            for (let j = i + 1; j < n; j++) assert.ok(!hit(rects[i], rects[j]), `${n}: ${i} ${j}`);
        }
    }
    const splits = dwindleSplits(3, {x: 12, y: 44, width: 2536, height: 1024}, 10, [0.3]);
    assert.equal(splits.length, 2);
    assert.ok(splits[0].wide && splits[0].share === 0.3);
});

test('horizontal and vertical weights size the columns and rows in proportion', () => {
    const [a, b] = arrange('horizontal', 2, AREA, {...OPT, weights: [3, 1]});
    assert.ok(Math.abs(a.width / b.width - 3) < 0.02);
    assert.equal(b.x - (a.x + a.width), 10);
    const [c, d] = arrange('vertical', 2, AREA, {...OPT, weights: [1, 3]});
    assert.ok(Math.abs(d.height / c.height - 3) < 0.02);
    // weights for another number of windows are ignored: equal parts
    assert.deepEqual(arrange('horizontal', 3, AREA, {...OPT, weights: [3, 1]}), arrange('horizontal', 3, AREA, OPT));
});

test('a window that insists on a size gets it from its neighbours, in every layout', () => {
    for (const layout of LAYOUT_IDS.filter(l => l !== 'monocle')) for (const gapInner of [0, 10]) for (let n = 2; n <= 6; n++) for (let big = 0; big < n; big++) {
        const least = Array.from({length: n}, (_, i) => (i === big ? {width: 700, height: 400} : {width: 150, height: 100}));
        const opt = {...OPT, gapInner, masterFactor: 0.2, columnWidth: 0.2, focus: (big + 1) % n, ratios: [0.1, 0.9, 0.1, 0.9, 0.1], weights: Array.from({length: n}, (_, i) => (i === big ? 1 : 9))};
        const at = `${layout}, ${n} windows, gap ${gapInner}, window ${big}`;
        const rects = arrange(layout, n, AREA, {...opt, least});
        rects.forEach((r, i) => {
            assert.ok(r.width >= least[i].width && r.height >= least[i].height, `${at}: ${i} got ${r.width}x${r.height}`);
            assert.ok(r.x >= 12 - 1 && r.y >= 44 - 1 && r.x + r.width <= 2548 + 1 && r.y + r.height <= 1068 + 1, `${at}: ${i} outside`);
        });
        const shown = rects.filter(r => !r.hidden);
        // (a gap of 0 lets two tiles share the pixel their edges were rounded to, as without minimums)
        shown.forEach((r, i) => shown.slice(i + 1).forEach(o => assert.ok(!hit({...r, width: r.width - 1, height: r.height - 1}, o), `${at}: overlap`)));
    }
});

test('minimums that already fit change nothing; ones that cannot fit are shared out without overlap', () => {
    for (const layout of LAYOUT_IDS) for (let n = 1; n <= 12; n++)
        assert.deepEqual(arrange(layout, n, AREA, {...OPT, least: Array(n).fill({width: 1, height: 1})}), arrange(layout, n, AREA, OPT), `${layout} ${n}`);
    // Orca (600 wide at least) beside a file manager whose edge was pulled over it, on a 2560x1080 screen
    const [orca, files] = arrange('dwindle', 2, {x: 0, y: 36, width: 2560, height: 1002}, {gapInner: 8, gapOuter: 8, ratios: [0.224], least: [{width: 600, height: 400}, {width: 0, height: 0}]});
    assert.deepEqual([orca.x, orca.width, files.x, files.width], [8, 600, 616, 1936]);
    const [a, b] = arrange('horizontal', 2, AREA, {...OPT, least: [{width: 2000, height: 1}, {width: 2000, height: 1}]});
    assert.deepEqual([a.width, b.x, b.width], [1263, 12 + 1263 + 10, 1263]);
});

test('searching the layouts: every word must be in the id, name or description', async () => {
    const {searchLayouts} = await import('../../shell/tile/layouts.js');
    assert.equal(searchLayouts('').length, 20);
    assert.deepEqual(searchLayouts('', true).slice(0, 10).map(l => l[0]), WIDE_IDS);
    assert.deepEqual(searchLayouts('grid').map(l => l[0]), ['grid', 'master-grid', 'grid-master', 'wide-grid']);
    assert.deepEqual(searchLayouts('MASTER').map(l => l[0]), ['master-left', 'master-right', 'master-top', 'center-master', 'master-grid', 'grid-master']);
    assert.ok(searchLayouts('master left').some(l => l[0] === 'master-left'));
    assert.deepEqual(searchLayouts('zzz'), []);
    const split = searchLayouts('split').map(l => l[0]);
    assert.ok(split.includes('horizontal') && split.includes('vertical') && searchLayouts('scroll')[0][0] === 'scrolling');
});
