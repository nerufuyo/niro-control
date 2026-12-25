// Where the widgets on the desktop stand (desktopWidgetRules.ts): the same on both sides, inside the screen, never two in one place, and back where they were.
import assert from 'node:assert/strict';
import {test} from 'node:test';

import {GAP, HEIGHT, WIDTH, arrange, cornerOf, drop, inTheWay, nearest, placesOn, skyIcon} from '../../shell/island/build/src/desktopWidgetRules.js';

const NAMES = ['clock', 'calendar', 'system', 'music'];
const KEPT = {clock: [0, 0], calendar: [0, 1], system: [-1, 0], music: [-1, 1]};
const SCREENS = [[1366, 736], [1280, 688], [1920, 1048], [2560, 1048], [3840, 2128], [1080, 1888]].map(([width, height]) => ({width, height}));

test('on every screen the four stand inside it, apart, and as far from the left edge as from the right', () => {
    for (const screen of SCREENS) {
        const at = arrange(NAMES, KEPT, screen), corners = NAMES.map(name => cornerOf(at[name], screen));
        assert.deepEqual(at, KEPT);
        for (const {x, y} of corners)
            assert.ok(x >= GAP && y >= GAP && x + WIDTH + GAP <= screen.width && y + HEIGHT + GAP <= screen.height, `${screen.width}: ${x},${y}`);
        assert.equal(corners[0].x, screen.width - corners[2].x - WIDTH);
        for (const [i, a] of corners.entries())
            for (const b of corners.slice(i + 1))
                assert.ok(Math.abs(a.x - b.x) >= WIDTH + GAP || Math.abs(a.y - b.y) >= HEIGHT + GAP);
    }
});

test('a place that this screen does not have, or two on one: the first free one, and nobody loses theirs', () => {
    const small = {width: 1280, height: 400};
    assert.deepEqual(arrange(['clock', 'system', 'music'], {clock: [0, 4], system: [0, 0], music: [0, 0]}, small), {system: [0, 0], clock: [0, 1], music: [-1, 0]});
    assert.deepEqual(arrange(['clock', 'system'], {}, {width: 400, height: 200}), {clock: [0, 0]});   // room for one
    assert.deepEqual(arrange(['clock'], {}, {width: 300, height: 200}), {});
});

test('dropped: the nearest place, and what stood there changes places with it', () => {
    const screen = {width: 1920, height: 1048}, at = arrange(NAMES, KEPT, screen);
    assert.deepEqual(nearest({x: 40, y: 230}, screen), [0, 1]);
    assert.deepEqual(nearest({x: 1500, y: -30}, screen), [-1, 0]);
    assert.deepEqual(drop('clock', [0, 1], at), {calendar: [0, 0], clock: [0, 1]});
    assert.deepEqual(drop('clock', [1, 2], at), {clock: [1, 2]});
    assert.deepEqual(drop('clock', [0, 0], at), {clock: [0, 0]});
});

test('the open island: clear of all of them on an HD laptop, else those it would touch make room', () => {
    const open = {width: 644, height: 420}, closed = {width: 190, height: 32};
    const touched = (width, island) => NAMES.filter(name => {
        const {x, y} = cornerOf(KEPT[name], {width, height: 700});
        return inTheWay({x, y: y + 32}, island, width);   // (they stand below the top bar)
    });
    assert.deepEqual(touched(1366, open), []);
    assert.deepEqual(touched(1366, {width: 764, height: 474}), NAMES);
    assert.deepEqual(touched(1080, {width: 644, height: 200}), ['clock', 'system']);
    assert.deepEqual(touched(1080, closed), []);
    assert.deepEqual(touched(1080, {width: 0, height: 0}), []);
    assert.ok(!inTheWay({x: 1920 + 16, y: 48}, open, 1920));   // on the display beside it
});

test('the sky by its code', () => {
    assert.deepEqual([[0], [0, false], [2], [3, false], [45], [53], [61], [80], [73], [86], [95]].map(([code, day]) => skyIcon(code, day)),
        ['clear', 'clear-night', 'few-clouds', 'overcast', 'fog', 'showers', 'showers', 'showers', 'snow', 'snow', 'storm'].map(name => `weather-${name}-symbolic`));
});
