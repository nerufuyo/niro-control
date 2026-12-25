// Pure dock logic (shell/dock/src/lib/dockLogic.ts, loaded by node's type stripping) plus the shared engine's maths the dock
// relies on: state machine, edge zone bounded to the monitor, hysteresis, magnification without overlap, reveal spring.
import test from 'node:test';
import assert from 'node:assert/strict';
import {
    nextDockState, DOCK_TABLE, isDockActive, edgeDistance, pointerOnMonitor, edgeThresholds, springTimeScale, riseAbove, pointerNearDock, fittingIconSize, magnifiedGrowth, besideIcon, previewGrid,
} from '../../shell/dock/src/lib/dockLogic.ts';
import {Spring, gaussianScale, edgeHysteresis, springFor} from '../../shell/shared/motionEngine.js';

const walk = (start, events, ctx) => events.reduce((s, e) => nextDockState(s, e, ctx), start);

test('the dock walks hidden -> revealing -> visible -> magnifying -> visible -> dismissing -> hidden', () => {
    assert.equal(walk('hidden', ['reveal']), 'revealing');
    assert.equal(walk('hidden', ['reveal', 'settled']), 'visible');
    assert.equal(walk('hidden', ['reveal', 'settled', 'magnify']), 'magnifying');
    assert.equal(walk('hidden', ['reveal', 'settled', 'magnify', 'relax']), 'visible');
    assert.equal(walk('hidden', ['reveal', 'settled', 'dismiss']), 'dismissing');
    assert.equal(walk('hidden', ['reveal', 'settled', 'dismiss', 'settled']), 'hidden');
});

test('a dismissal can be cancelled: reveal while dismissing goes back to revealing', () => {
    assert.equal(walk('visible', ['dismiss', 'reveal']), 'revealing');
    assert.equal(walk('visible', ['dismiss', 'reveal', 'settled']), 'visible');
});

test('launching returns to magnifying only if the pointer is still over the icons', () => {
    assert.equal(walk('magnifying', ['launch', 'launched'], {magnifying: true}), 'magnifying');
    assert.equal(walk('magnifying', ['launch', 'launched'], {magnifying: false}), 'visible');
    assert.equal(walk('visible', ['launch', 'magnify']), 'launching');
});

test('stray events never wedge or skip a state', () => {
    assert.equal(nextDockState('hidden', 'dismiss'), 'hidden');
    assert.equal(nextDockState('hidden', 'settled'), 'hidden');
    assert.equal(nextDockState('dismissing', 'magnify'), 'dismissing');
    assert.equal(nextDockState('dismissing', 'launch'), 'dismissing');
    // Every state is reachable and has a way out.
    for (const [s, row] of Object.entries(DOCK_TABLE)) assert.ok(Object.keys(row).length > 0, s);
});

test('rapid event storms always end in a defined state and hidden is the only inactive one', () => {
    const events = ['reveal', 'dismiss', 'magnify', 'launch', 'settled', 'relax', 'launched'];
    let seed = 7;
    let s = 'hidden';
    for (let i = 0; i < 2000; i++) {
        seed = (seed * 1103515245 + 12345) & 0x7fffffff;
        s = nextDockState(s, events[seed % events.length], {magnifying: seed % 2 === 0});
        assert.ok(s in DOCK_TABLE);
    }
    assert.equal(isDockActive('hidden'), false);
    for (const k of ['revealing', 'visible', 'magnifying', 'launching', 'dismissing']) assert.ok(isDockActive(k));
});

test('edge zone is bounded to the monitor on both axes', () => {
    const m = {x: 1920, y: 0, width: 1920, height: 1080};
    assert.equal(pointerOnMonitor(m, 2000, 1070), true);
    assert.equal(pointerOnMonitor(m, 1900, 1070), false);   // left monitor
    assert.equal(pointerOnMonitor(m, 3840, 1070), false);   // past the right end
    assert.equal(pointerOnMonitor(m, 2000, 1080), false);   // below
    assert.equal(edgeDistance(m, 0, 2000, 1070), 10);
    assert.equal(edgeDistance(m, 1, 1930, 500), 10);
    assert.equal(edgeDistance(m, 2, 3830, 500), 10);
    assert.equal(edgeDistance(m, 3, 2500, 4), 4);
});

test('hysteresis: enter inside the threshold, leave only past the larger one; no flicker on the boundary', () => {
    const {enter, leave} = edgeThresholds(25);
    assert.ok(leave > enter);
    let on = false;
    on = edgeHysteresis(on, enter + 1, enter, leave); assert.equal(on, false);
    on = edgeHysteresis(on, enter, enter, leave); assert.equal(on, true);
    // Jitter between enter and leave keeps it on.
    for (const d of [enter + 1, enter - 1, enter + 3, leave - 1, enter + 2]) on = edgeHysteresis(on, d, enter, leave), assert.equal(on, true);
    on = edgeHysteresis(on, leave + 1, enter, leave); assert.equal(on, false);
    // And it does not come straight back on at the same distance.
    on = edgeHysteresis(on, leave - 1, enter, leave); assert.equal(on, false);
    assert.ok(edgeThresholds(0).enter >= 1);
});

test('magnification: Gaussian, symmetric, peaks under the pointer', () => {
    assert.equal(gaussianScale(0, 0.6, 60), 1.6);
    assert.ok(Math.abs(gaussianScale(50, 0.6, 60) - gaussianScale(-50, 0.6, 60)) < 1e-12);
    assert.ok(gaussianScale(300, 0.6, 60) < 1.001);
});

test('baseline stays level: pivot at the icon bottom, the rise is zero at scale 1 and grows with scale', () => {
    // top at 8 px inside the dock, 48 tall, pivot at the bottom (fraction 1)
    assert.equal(riseAbove(8, 0, 48, 1, 1), -8);          // resting: below the bar's top, nothing pokes out
    assert.ok(riseAbove(8, 0, 48, 1, 1.5) > riseAbove(8, 0, 48, 1, 1.2));
    assert.equal(riseAbove(8, 0, 48, 1, 1.5), 16);        // 24 px of growth minus the 8 px padding
    assert.equal(riseAbove(0, -28, 48, 1, 1), 28);        // a bounce counts
});

test('reveal spring: settles on both targets, a cancelled dismissal keeps its velocity, calm spring never overshoots', () => {
    const slide = new Spring(0, springFor('dock'), {restDistance: 0.002, restSpeed: 0.02});
    slide.setTarget(1);
    for (let i = 0; i < 6; i++) slide.step(1 / 60);
    assert.ok(slide.value > 0 && slide.value < 1.2);
    const calm = springFor('dock', {reduced: true});
    const out = new Spring(1, calm, {restDistance: 0.002, restSpeed: 0.02}).setTarget(0);
    let min = 1;
    for (let i = 0; i < 300 && !out.step(1 / 60); i++) min = Math.min(min, out.value);
    assert.ok(min >= -1e-9, 'dismissal must not bounce');
    assert.equal(out.value, 0);
    // Cancel halfway: velocity is not reset, so the turn-around is continuous.
    const s = new Spring(1, calm).setTarget(0);
    for (let i = 0; i < 5; i++) s.step(1 / 60);
    const v = s.velocity;
    s.setTarget(1, springFor('dock'));
    assert.equal(s.velocity, v);
    for (let i = 0; i < 600 && !s.step(1 / 60); i++);
    assert.equal(s.value, 1);
});

test('animations off yields no spring (the dock jumps); the duration setting scales time without changing damping ratio', () => {
    assert.equal(springFor('dock', {off: true}), null);
    assert.equal(springTimeScale(200), 1);
    assert.equal(springTimeScale(100), 2);
    assert.equal(springTimeScale(0), 1);
    const f = 2, base = springFor('dock');
    const scaled = {stiffness: base.stiffness * f * f, damping: base.damping * f, mass: base.mass};
    const ratio = c => c.damping / (2 * Math.sqrt(c.stiffness * c.mass));
    assert.ok(Math.abs(ratio(base) - ratio(scaled)) < 1e-12);
});

test('actor picks are only worth it near the dock', () => {
    const b = {x: 400, y: 1000, width: 800, height: 80};
    assert.equal(pointerNearDock(b, 20, 800, 990), true);
    assert.equal(pointerNearDock(b, 20, 800, 500), false);
    assert.equal(pointerNearDock(b, 20, 100, 1040), false);
});

test('a full dock takes smaller icons, one with room keeps the chosen size', () => {
    const length = apps => size => apps * (size + 18) + 20;
    assert.equal(fittingIconSize(38, 1264, length(10)), 38);
    assert.equal(fittingIconSize(38, 1264, length(24)), 33);
    assert.ok(length(24)(33) <= 1264 && length(24)(34) > 1264);
    assert.equal(fittingIconSize(38, 1264, length(200)), 16);      // never smaller than the settings allow
    assert.equal(fittingIconSize(24, 1264, length(1)), 24);
});

test('the growth kept free for a pointed dock is what the bell adds up to', () => {
    const [cell, pitch, max, falloff] = [50, 56, 1.4, 100], sigma = falloff * 0.62;
    let sum = 0;
    for (let i = -20; i <= 20; i++) sum += (max - 1) * cell * Math.exp(-((i * pitch) ** 2) / (2 * sigma * sigma));
    assert.ok(Math.abs(magnifiedGrowth(cell, pitch, max, falloff) - sum) < 1);
    assert.equal(magnifiedGrowth(cell, pitch, 1, falloff), 0);
});

test('what is shown beside an icon stands away from the dock on every side, and never runs off the screen', () => {
    const screen = {x: 1920, y: 0, width: 1280, height: 720}, at = (x, y, edge, w = 200) => besideIcon({x, y, width: 48, height: 48}, w, 30, 8, edge, screen);
    assert.deepEqual(at(2500, 650, 0), [2424, 612]);    // below: over the icon, centred
    assert.deepEqual(at(2500, 44, 3), [2424, 100]);     // above: under it
    assert.deepEqual(at(1932, 300, 1), [1988, 309]);    // left: to the right of it
    assert.deepEqual(at(3140, 300, 2), [2932, 309]);    // right: to the left of it
    assert.deepEqual(at(1932, 650, 0), [1924, 612]);    // the first and the last icon: on the screen, not on the one beside it
    assert.deepEqual(at(3140, 650, 0), [2996, 612]);
    assert.deepEqual(at(1932, 690, 1), [1988, 686]);
});

test('the previews of all windows fit on the screen: four in a row, more and smaller ones only when they have to', () => {
    assert.deepEqual(previewGrid(1, 200, 1344, 756), {columns: 4, width: 200});
    assert.deepEqual(previewGrid(16, 200, 1344, 756), {columns: 4, width: 200});
    for (const [count, w, h] of [[20, 896, 504], [40, 896, 504], [12, 756, 1344], [70, 896, 504], [9, 717, 538]]) {
        const {columns, width} = previewGrid(count, 200, w, h);
        assert.ok(columns * (width + 14) <= w && Math.ceil(count / columns) * (width * 0.625 + 38) <= h, `${count} windows on ${w} × ${h}: ${columns} of ${width}`);
    }
    assert.ok(previewGrid(500, 200, 896, 504).columns >= 1);
});
