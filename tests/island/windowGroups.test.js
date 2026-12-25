// Window groups core (vNext 7.4): plans only, vanished windows and monitors handled.
import assert from 'node:assert/strict';
import {test} from 'node:test';

import * as g from '../../shell/shared/windowGroups.js';

const EMPTY = {version: 1, groups: []};
const live = [
    {id: 1, appId: 'Firefox', title: 'Docs - Mozilla', workspace: 0, monitor: 'A'},
    {id: 2, appId: 'code', title: 'main.rs', workspace: 0, monitor: 'A'},
    {id: 3, appId: 'code', title: 'lib.rs', workspace: 1, monitor: 'B'},
    {id: 4, appId: 'term', title: 'bash', workspace: 1, monitor: 'B'},
];

test('create, rename, add, remove and delete groups; names are unique and bounded', () => {
    let {store, group} = g.createGroup(EMPTY, 'Work', [live[0], live[1]]);
    assert.equal(group.id, 'work'); assert.equal(group.members.length, 2);
    assert.throws(() => g.createGroup(store, 'work'), /exists/);
    assert.throws(() => g.createGroup(store, '  '), /name/);
    store = g.renameGroup(store, 'work', 'Office');
    assert.equal(store.groups[0].name, 'Office');
    assert.throws(() => g.renameGroup(store, 'nope', 'x'), /no group/);
    store = g.addWindow(store, 'work', live[3]);
    store = g.addWindow(store, 'work', live[3]);
    assert.equal(store.groups[0].members.length, 3, 'no duplicate');
    store = g.removeWindow(store, 'work', {id: 2});
    store = g.removeWindow(store, 'work', {appId: 'FIREFOX', title: 'Docs - Mozilla'});
    assert.deepEqual(store.groups[0].members.map(m => m.appId), ['term']);
    assert.equal(g.deleteGroup(store, 'work').groups.length, 0);
    assert.equal(store.groups.length, 1, 'input is not mutated');
    let big = EMPTY;
    for (let i = 0; i < g.MAX_GROUPS; i++) big = g.createGroup(big, `g${i}`).store;
    assert.throws(() => g.createGroup(big, 'one more'), /too many/);
});

test('matching: id, exact title, partial title, sole window of the app, and safe refusals', () => {
    const m = a => g.matchWindow(a, live);
    assert.equal(m({appId: 'firefox', title: '', windowId: 1}).id, 1);
    assert.equal(m({appId: 'code', title: 'lib.rs', windowId: 99}).id, 3);
    assert.equal(m({appId: 'code', title: 'lib', windowId: null}).id, 3);
    assert.equal(m({appId: 'firefox', title: 'renamed', windowId: null}).id, 1, 'only firefox window');
    assert.equal(m({appId: 'code', title: 'other', windowId: null}), null, 'ambiguous');
    assert.equal(m({appId: 'term', title: '', windowId: 2}).id, 4, 'a reused id of another app is not trusted');
    assert.equal(m({appId: 'gone', title: 'x', windowId: 1}), null);
    assert.equal(g.matchWindow({appId: 'code', title: 'main.rs', windowId: null}, live, new Set([2])), null, 'taken windows are skipped');
});

test('planMove moves only what is not there yet and reports missing windows', () => {
    const {group} = g.createGroup(EMPTY, 'W', [live[0], live[1], live[2], {id: 77, appId: 'closed', title: 'x'}]);
    const p = g.planMove(group, {workspace: 0, monitor: 'A'}, live, ['A', 'B']);
    assert.deepEqual(p.moves.map(x => x.windowId), [3]);
    assert.equal(p.missing.length, 1);
    assert.equal(p.redirected, false);
});

test('planMove to a vanished monitor keeps the monitor and says so', () => {
    const {group} = g.createGroup(EMPTY, 'W', [live[0]]);
    const p = g.planMove(group, {workspace: 2, monitor: 'GONE'}, live, ['A']);
    assert.deepEqual(p.moves, [{windowId: 1, workspace: 2, monitor: null}]);
    assert.equal(p.redirected, true); assert.match(p.notes[0], /not connected/);
});

test('restorePlan uses the stored target and is empty without one', () => {
    let {store, group} = g.createGroup(EMPTY, 'W', [live[2]]);
    assert.match(g.restorePlan(group, live).notes[0], /no target/);
    store = g.setTarget(store, 'w', {workspace: 0, monitor: 'A'});
    assert.equal(g.restorePlan(store.groups[0], live, ['A']).moves.length, 1);
});
