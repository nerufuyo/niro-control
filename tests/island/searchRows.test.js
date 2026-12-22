// What Search's list looks like and what a setting's own row may write.
import assert from 'node:assert/strict';
import {test} from 'node:test';

import {nextMeeting, startsText} from '../../shell/search/build/agenda.js';
import {plainNeedle} from '../../shell/search/build/files.js';
import {agoText, askText, brief, distance, heading, HEAD, lines, listCap, nearest, panelWidth, ROW, sumText, topOf} from '../../shell/search/build/listRules.js';
import {allowed, controlOf, fit, nextValue, PRESET_KEYS, valueText} from '../../shell/search/build/settingRules.js';
import {INDEX} from '../../shell/search/build/settings-index.js';
import * as appearance from '../../control/build/appearance.js';

test('the panel: 460 wide, 560 on an ultrawide; 7, 9 or 10 rows, never over the dock', () => {
    const cap = (w, h) => listCap(w, h, topOf(h));
    assert.deepEqual([[1366, 768], [1920, 1080], [3840, 2160], [2560, 1080], [5120, 2160]].map(([w, h]) => panelWidth(w, h)), [460, 460, 460, 560, 560]);
    assert.deepEqual([topOf(768), topOf(1080)], [92, 194]);
    assert.equal(cap(1366, 768), 7 * ROW + HEAD);
    assert.equal(cap(1920, 1080), 9 * ROW + HEAD);
    assert.equal(cap(3440, 1440), 10 * ROW + HEAD);
    for (const h of [480, 600, 720, 768, 1080]) assert.ok(topOf(h) + 60 + cap(1280, h) + 72 <= h, `${h}`);
});

test('tiles and buttons share a line, everything else has its own; one kind is named, several are not', () => {
    const r = (section, more = {}) => ({section, title: 'x', ...more});
    assert.deepEqual(lines([...Array(6).fill(r('', {per: 6})), r(''), r('')]), [[0, 1, 2, 3, 4, 5], [6], [7]]);
    assert.deepEqual(lines(Array(20).fill(r('Emoji', {per: 9}))).map(l => l.length), [9, 9, 2]);
    assert.deepEqual(lines([r('', {per: 2}), r('', {per: 2})]), [[0, 1]]);
    assert.deepEqual(lines([]), []);
    assert.equal(heading([r('Applications'), r('Applications')]), 'Apps');
    assert.equal(heading([r('Applications'), r('Files')]), null);
    assert.equal(heading([r('Calculator', {answer: true})]), null);
    assert.equal(heading([r('Web', {extra: true})]), null);
    assert.equal(heading([]), null);
});

test('words round a result', () => {
    assert.equal(brief('A saved note  ·  Enter copies it'), 'A saved note');
    assert.equal(brief(undefined), '');
    assert.equal(sumText('2*pi+17'), '2 × π + 17');
    assert.equal(sumText('-3 / (2-1)'), '-3 ÷ (2 − 1)');
    assert.deepEqual([NaN, -5, 0, 60000, 5 * 60000, 7200000, 2 * 86400000].map(agoText), ['', '', 'just now', '1 minute ago', '5 minutes ago', '2 hours ago', '']);
    assert.deepEqual(askText('Restart now? Unsaved work is lost.'), ['Restart now?', 'Unsaved work is lost.']);
    assert.deepEqual(askText('Really'), ['Really', '']);
});

test('a word written wrong finds what it was meant to be, and nonsense finds nothing', () => {
    const names = [['Toggle Wi-Fi', 'wifi', 'wireless'], ['Toggle Bluetooth', 'bluetooth', 'bt'], ['Calculator'], ['Lock screen']];
    assert.deepEqual(['blutut', 'bluetoth', 'calcualtor', 'wfii', 'lokc'].map(q => nearest(q, names)), [1, 1, 2, 0, 3]);
    assert.deepEqual(['qwxz', 'ab', '', '2+2'].map(q => nearest(q, names)), [-1, -1, -1, -1]);
    assert.equal(distance('abcd', 'abdc'), 1);
    assert.equal(distance('', 'abc'), 3);
});

test('an ordinary query is looked for among file names; a letter or a sum is not', () => {
    assert.deepEqual(['notes', ' no ', 'laporan akhir', 'a', '2024', '2*3', ':smile'].map(plainNeedle), ['notes', 'no', 'laporan akhir', null, null, null, null]);
});

test('the next meeting: the first within half a day, or one that has just begun', () => {
    const now = 1e12, at = min => ({title: `${min}`, at: now + min * 60000});
    assert.equal(nextMeeting([at(90), at(4), at(-30), at(2000)], now).title, '4');
    assert.equal(nextMeeting([at(-3), at(4)], now).title, '-3');
    assert.equal(nextMeeting([at(-30), at(2000)], now), null);
    assert.deepEqual([4, 1, 0, 65, 120, -3].map(m => startsText(now + m * 60000, now)), ['Starts in 4 minutes', 'Starts in 1 minute', 'Starts now', 'Starts in 1 h 5 min', 'Starts in 2 h', 'Started 3 minutes ago']);
});

test('a number stays on its steps and in its range; an arrow on a long range moves further', () => {
    const size = {kind: 'slider', source: 'dock', min: 16, max: 64, step: 2, digits: 0, unit: 'px'}, wide = {...size, min: 0, max: 2000, step: 1}, fine = {...size, min: 0, max: 1, step: 0.05, digits: 2, unit: ''};
    assert.equal(nextValue(size, 34, 1), 36);
    assert.equal(nextValue(size, 64, 1), 64);
    assert.equal(nextValue(size, 16, -1), 16);
    assert.equal(nextValue(wide, 100, 1), 110);
    assert.equal(nextValue(fine, 0.1, 1), 0.15);
    assert.equal(fit(size, 1e9), 64);
    assert.deepEqual([15, 65, '34', NaN, 34].map(v => allowed(size, v)), [false, false, false, false, true]);
    assert.equal(valueText(size, 34), '34 px');
    assert.equal(valueText({...size, unit: '%'}, 34), '34%');
});

test('switches and choices take only what they are', () => {
    const on = {kind: 'switch', source: 'dock'}, place = {kind: 'select', source: 'dock', options: [{value: 'l', label: 'Left'}, {value: 'b', label: 'Bottom'}, {value: 'r', label: 'Right'}]};
    assert.deepEqual([nextValue(on, false, 1), nextValue(on, true, 1), nextValue(on, true, -1)], [true, true, false]);
    assert.deepEqual([nextValue(place, 'l', -1), nextValue(place, 'l', 1), nextValue(place, 'r', 1)], ['l', 'b', 'r']);
    assert.deepEqual([allowed(on, 1), allowed(place, 'x'), allowed(place, 'b')], [false, false, true]);
    assert.equal(controlOf(place), 'segments');
    assert.equal(controlOf({...place, options: place.options.map(o => ({...o, label: `${o.label} of the whole screen`}))}), 'cycle');
    assert.equal(controlOf({kind: 'switch'}), null);           // no source: Niro Control only
    assert.equal(controlOf({kind: 'color', source: 'niro'}), null);
});

test('every setting of the index that has a control starts from a value it may write', () => {
    const own = INDEX.filter(i => controlOf(i));
    assert.ok(own.length > 100, `${own.length}`);
    for (const i of own) {
        if (controlOf(i) === 'number') assert.ok(allowed(i, i.min) && allowed(i, i.max) && allowed(i, nextValue(i, i.min, 1)), i.id);
        else if (controlOf(i) !== 'switch') assert.ok(i.options.every(o => allowed(i, o.value)), i.id);
    }
});

test('the settings a look preset is made of are the panel\'s', () => {
    assert.deepEqual(PRESET_KEYS, appearance.PRESET_KEYS);
});
