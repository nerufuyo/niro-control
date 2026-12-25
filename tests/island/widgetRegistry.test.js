import assert from 'node:assert/strict';
import {test} from 'node:test';

import {createHub, validateWidgetManifest} from '../../shell/shared/widgetRegistry.js';

const mk = (id, provider = 'sys.cpu', intervalMs = 2000) => ({id, title: id, size: {min: {w: 1, h: 1}, max: {w: 4, h: 3}, default: {w: 2, h: 2}},
    refresh: {policy: 'interval', intervalMs}, provider, permissions: []});

test('manifest validation', () => {
    assert.equal(validateWidgetManifest(mk('cpu')).ok, true);
    const bad = fn => { const m = mk('cpu'); fn(m); return validateWidgetManifest(m); };
    assert.equal(bad(m => { m.id = 'Bad Id'; }).ok, false);
    assert.equal(bad(m => { m.refresh.intervalMs = 10; }).ok, false);
    assert.equal(bad(m => { m.refresh.policy = 'always'; }).ok, false);
    assert.equal(bad(m => { m.size.default = {w: 9, h: 1}; }).ok, false);
    assert.equal(bad(m => { m.size.min = {w: 5, h: 1}; }).ok, false);
    assert.equal(bad(m => { m.provider = ''; }).ok, false);
    assert.equal(bad(m => { m.permissions = ['root']; }).ok, false);
    assert.equal(validateWidgetManifest(null).ok, false);
});

test('hub shares one poll per provider and uses the shortest interval', () => {
    const hub = createHub();
    hub.subscribe('a', mk('a', 'sys.cpu', 5000));
    hub.subscribe('b', mk('b', 'sys.cpu', 2000));
    hub.subscribe('c', mk('c', 'sys.mem', 10000));
    assert.deepEqual(hub.due(0).sort(), ['sys.cpu', 'sys.mem']);
    hub.markRefreshed('sys.cpu', 0);
    hub.markRefreshed('sys.mem', 0);
    assert.deepEqual(hub.due(1999), []);
    assert.deepEqual(hub.due(2000), ['sys.cpu']);
    assert.equal(hub.nextDelay(1000), 1000);
    assert.equal(hub.nextDelay(2500), 0);
    assert.deepEqual(hub.subscribers('sys.cpu').sort(), ['a', 'b']);
});

test('nothing is due when every subscriber is hidden', () => {
    const hub = createHub();
    hub.subscribe('a', mk('a'));
    hub.subscribe('b', mk('b'));
    hub.setVisible('a', false);
    assert.deepEqual(hub.due(0), ['sys.cpu']);
    hub.setVisible('b', false);
    assert.deepEqual(hub.due(0), []);
    assert.equal(hub.nextDelay(0), null);
    hub.setVisible('b', true);
    assert.deepEqual(hub.due(0), ['sys.cpu']);
});

test('a failing widget is isolated and skipped', () => {
    const hub = createHub();
    hub.subscribe('a', mk('a', 'sys.cpu'));
    hub.subscribe('b', mk('b', 'sys.mem'));
    hub.reportError('a');
    assert.equal(hub.isErrored('a'), true);
    assert.deepEqual(hub.due(0), ['sys.mem']);
    assert.deepEqual(hub.subscribers('sys.cpu'), []);
    hub.clearError('a');
    assert.deepEqual(hub.due(0).sort(), ['sys.cpu', 'sys.mem']);
});

test('manual and event widgets never poll; bad manifests and overflow are refused', () => {
    const hub = createHub();
    const m = mk('a');
    m.refresh = {policy: 'manual'};
    assert.equal(hub.subscribe('a', m), true);
    assert.deepEqual(hub.due(0), []);
    assert.equal(hub.subscribe('x', {id: 'x'}), false);
    for (let i = 0; i < 60; i++) hub.subscribe(`w${i}`, mk(`w${i}`));
    assert.equal(hub.count(), 40);
    hub.unsubscribe('a');
    assert.equal(hub.count(), 39);
});
