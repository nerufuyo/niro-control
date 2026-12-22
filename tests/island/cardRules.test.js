import assert from 'node:assert/strict';
import {test} from 'node:test';

import {TILES, circlesFor, shapeOf, shares, tileRows, weekOf} from '../../shell/island/build/src/cardRules.js';

test('every page has a tile, five to a row, those left out leaving no hole', () => {
    assert.deepEqual(tileRows(Object.keys(TILES)).map(row => row.length), [5, 5, 5]);
    assert.deepEqual(tileRows(['controls', 'music', 'power']), [['music', 'power', 'controls']]);
    assert.deepEqual(tileRows([]), []);
});

test('the circles hold what runs besides the one on show, one a side', () => {
    assert.deepEqual(circlesFor(['music'], 'music', 2), {left: null, right: null, more: 0});
    assert.deepEqual(circlesFor(['focus', 'music'], 'music', 2), {left: null, right: 'focus', more: 0});
    assert.deepEqual(circlesFor(['usage', 'focus', 'music'], 'music', 2), {left: 'usage', right: 'focus', more: 0});
    assert.deepEqual(circlesFor(['usage', 'focus', 'music', 'call'], 'call', 2), {left: 'focus', right: 'music', more: 1});
    assert.deepEqual(circlesFor(['usage', 'focus', 'music'], 'music', 1), {left: null, right: 'focus', more: 0});
    assert.deepEqual(circlesFor(['usage', 'focus', 'music'], 'music', 0), {left: null, right: null, more: 0});
});

test('a week starts on its first day, across a month', () => {
    const days = weekOf(new Date(2026, 11, 2), 1).map(day => day.getDate());
    assert.deepEqual(days, [30, 1, 2, 3, 4, 5, 6]);
    assert.equal(weekOf(new Date(2026, 11, 6), 0)[0].getDate(), 6);
});

test('shares add up to one, the small ones together', () => {
    assert.deepEqual(shares([]), []);
    assert.deepEqual(shares([0, 0]), []);
    assert.deepEqual(shares([50, 25, 15, 5, 5]), [0.5, 0.25, 0.15, 0.1]);
});

test('a time moving on keeps the card, another button or a part gone does not', () => {
    const card = {title: 'Focus', value: '18:42', line: 0.2, buttons: [{text: 'Pause', run() {}}]};
    assert.equal(shapeOf(card), shapeOf({...card, value: '18:41', line: 0.3, buttons: [{text: 'Pause', run: () => 1}]}));
    assert.notEqual(shapeOf(card), shapeOf({...card, buttons: [{text: 'Resume', run() {}}]}));
    assert.notEqual(shapeOf(card), shapeOf({...card, line: undefined}));
    assert.notEqual(shapeOf({...card, line: [[1, 'a']]}), shapeOf({...card, line: [[1, 'a'], [1, 'b']]}));
});
