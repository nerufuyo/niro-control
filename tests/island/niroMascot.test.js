// What mood Niro the slime is in on the Niro Devices page, from what island-daemon says of the phones.
import assert from 'node:assert/strict';
import {test} from 'node:test';

import {GREETING_MS, LOW_BATTERY, baseMood, greetingFor, summarize} from '../../shell/island/build/src/niroMascotRules.js';

const phone = (connected, battery, charging = false) =>
    ({id: 'a', name: 'Redmi', connected, status: battery === undefined ? null : {battery, charging}});
const mood = state => baseMood(summarize(state));

test('no phone yet: curious; a code is open: listening', () => {
    assert.equal(mood({phones: [], pairing: false}), 'curious');
    assert.equal(mood({}), 'curious');
    assert.equal(mood({phones: [], pairing: true}), 'listening');
    assert.equal(mood({phones: [phone(true, 80)], pairing: true}), 'listening');
});

test('a phone here is calm; phones but none here is sad', () => {
    assert.equal(mood({phones: [phone(true, 80)]}), 'idle');
    assert.equal(mood({phones: [phone(false, 80)]}), 'sad');
    assert.equal(mood({phones: [phone(false), phone(true)]}), 'idle');
});

test('a low battery tires it, unless it charges, is unknown or is away', () => {
    assert.equal(mood({phones: [phone(true, 80), phone(true, LOW_BATTERY)]}), 'sleepy');
    assert.equal(mood({phones: [phone(true, LOW_BATTERY + 1)]}), 'idle');
    assert.equal(mood({phones: [phone(true, LOW_BATTERY, true)]}), 'idle');
    assert.equal(mood({phones: [phone(true, null)]}), 'idle');
    assert.equal(mood({phones: [phone(false, 5)]}), 'sad');
});

test('a phone coming online is greeted with a smile, a newly paired one with love', () => {
    const away = summarize({phones: [phone(false)]});
    const here = summarize({phones: [phone(true)]});
    assert.equal(greetingFor(away, here), 'happy');
    assert.equal(greetingFor(here, here), null);
    assert.equal(greetingFor(here, away), null);
    assert.equal(greetingFor(summarize({phones: []}), away), 'love');
    // The second of two is greeted as the first was.
    assert.equal(greetingFor(summarize({phones: [phone(true), phone(false)]}), summarize({phones: [phone(true), phone(true)]})), 'happy');
    assert.equal(greetingFor(here, summarize({phones: [phone(true), phone(false)]})), 'love');
});

test('the first look at the state greets nobody', () => {
    assert.equal(greetingFor(null, summarize({phones: [phone(true)]})), null);
});

test('a greeting is short', () => {
    assert.ok(GREETING_MS >= 2000 && GREETING_MS <= 6000);
});

test('malformed state is read as nothing, not as a crash', () => {
    for (const bad of [{phones: 'x'}, {phones: [null]}, {phones: [{}]}, {pairing: null}])
        assert.doesNotThrow(() => mood(bad));
});
