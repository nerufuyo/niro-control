// What the Meeting page says and draws.
import assert from 'node:assert/strict';
import {test} from 'node:test';

import {duration, fitText, layoutDiagram, notesText} from '../../shell/island/build/src/meetingRules.js';

const box = (id, label = id) => ({id, label});

test('a meeting\'s length is told in minutes, and hours from one', () => {
    assert.equal(duration(0), '0:00');
    assert.equal(duration(247000), '4:07');
    assert.equal(duration(3729000), '1:02:09');
    assert.equal(duration(-5), '0:00');
});

test('notes paste as Markdown, leaving out what is empty', () => {
    assert.equal(notesText(null), '');
    assert.equal(notesText({summary: 'We agreed.', decisions: [], actions: ['Rina: send the plan'], email: 'x'}),
        '## Summary\nWe agreed.\n\n## Action items\n- Rina: send the plan');
});

test('a long label is cut to fit, with an ellipsis', () => {
    const measure = s => s.length * 6;
    assert.equal(fitText('API', 60, measure), 'API');
    assert.equal(fitText('Load balancer', 60, measure), 'Load bala…');
    assert.ok(measure(fitText('Load balancer', 60, measure)) <= 60);
});

test('arrows run left to right, one column per step', () => {
    const plan = layoutDiagram({nodes: [box('a'), box('b'), box('c')], edges: [{from: 'a', to: 'b'}, {from: 'b', to: 'c', label: 'x'}]}, 300, 100);
    const [a, b, c] = ['a', 'b', 'c'].map(id => plan.nodes.find(n => n.id === id));
    assert.ok(a.x < b.x && b.x < c.x);
    assert.equal(plan.arrows.length, 2);
    assert.equal(plan.arrows[1].label, 'x');
    // From a box's right edge to the next one's left.
    assert.equal(plan.arrows[0].x1, a.x + a.w);
    assert.equal(plan.arrows[0].x2, b.x);
});

test('every box stays inside, whatever the shape', () => {
    const many = Array.from({length: 12}, (_, i) => box(`n${i}`));
    const chain = many.slice(1).map((n, i) => ({from: `n${i}`, to: n.id}));
    for (const edges of [[], chain, [...chain, {from: 'n11', to: 'n0'}]]) {
        const plan = layoutDiagram({nodes: many, edges}, 280, 96);
        assert.equal(plan.nodes.length, 12);
        for (const n of plan.nodes) {
            assert.ok(n.x >= 0 && n.x + n.w <= 280 && n.y >= 0 && n.y + n.h <= 96, JSON.stringify(n));
            assert.ok(n.w > 20, 'wide enough for a label');
        }
    }
});

test('a cycle ends, and an arrow to nothing is dropped', () => {
    const plan = layoutDiagram({nodes: [box('a'), box('b')], edges: [{from: 'a', to: 'b'}, {from: 'b', to: 'a'}, {from: 'a', to: 'gone'}]}, 200, 60);
    assert.equal(plan.nodes.length, 2);
    assert.equal(plan.arrows.length, 2);
    assert.deepEqual(layoutDiagram({nodes: []}, 100, 50), {nodes: [], arrows: []});
});
