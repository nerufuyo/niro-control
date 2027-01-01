import assert from 'node:assert/strict';
import {test} from 'node:test';

import {GROUPS, TILES, agentsCount, circlesFor, commandEnd, commandsProgress, groupOf, pageToOpen} from '../../shell/island/build/src/pageRules.js';

test('the circles hold what runs besides the one on show, one a side', () => {
    assert.deepEqual(circlesFor(['music'], 'music', 2), {left: null, right: null, more: 0});
    assert.deepEqual(circlesFor(['focus', 'music'], 'music', 2), {left: null, right: 'focus', more: 0});
    assert.deepEqual(circlesFor(['usage', 'focus', 'music'], 'music', 2), {left: 'usage', right: 'focus', more: 0});
    assert.deepEqual(circlesFor(['usage', 'focus', 'music', 'call'], 'call', 2), {left: 'focus', right: 'music', more: 1});
    assert.deepEqual(circlesFor(['usage', 'focus', 'music'], 'music', 1), {left: null, right: 'focus', more: 0});
    assert.deepEqual(circlesFor(['usage', 'focus', 'music'], 'music', 0), {left: null, right: null, more: 0});
});

test("the agents' circle counts them, in amber once one waits", () => {
    const working = {waiting: false}, waiting = {waiting: true};
    assert.deepEqual(agentsCount([working]), {text: '1', label: '1 agent working', tint: TILES.agents.tint});
    assert.deepEqual(agentsCount([waiting, working, working]), {text: '3', label: '2 agents working, 1 agent needs you', tint: '#ff9f0a'});
    assert.equal(agentsCount(Array(12).fill(working)).text, '9+');
});

test('a command ends well, by hand or badly, and its ring fills as it says', () => {
    assert.deepEqual([0, 130, 1, 143].map(code => commandEnd(code).status), ['Finished', 'Stopped', 'Failed', 'Failed']);
    const run = (percent, ended_ms = null) => ({percent, ended_ms});
    assert.equal(commandsProgress([run(null), run(40), run(70)]), 0.4);
    assert.equal(commandsProgress([run(null), run(70, 5)]), 1);
});

test('every page is in one group, once', () => {
    assert.deepEqual(GROUPS.flatMap(({pages}) => pages).sort(), Object.keys(TILES).sort());
    assert.equal(groupOf('power').label, 'Controls');
});

test('a group opens what runs, else the page shown last, else its first', () => {
    const page = (name, relevant = false, available = true) => ({name, relevant, available});
    const opens = (pages, last) => pageToOpen(pages, last)?.name ?? null;
    assert.equal(opens([page('music'), page('focus')]), 'music');
    assert.equal(opens([page('music'), page('focus')], 'focus'), 'focus');
    assert.equal(opens([page('music'), page('focus', true)], 'music'), 'focus');
    assert.equal(opens([page('music', true), page('focus', true)], 'focus'), 'focus');
    assert.equal(opens([page('music'), page('call', true, false)], 'call'), 'music');
    assert.equal(opens([page('music', false, false)]), null);
});
