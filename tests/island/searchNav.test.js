// The palette's keyboard behaviour: which key means what, how the selection moves, one execution at a time.
import assert from 'node:assert/strict';
import {test} from 'node:test';

import {keyIntent, Once, verb} from '../../shell/search/build/nav.js';

test('keys: Esc closes, arrows/Tab/Ctrl+N/P move, Enter activates, Ctrl+1-9 pick, letters pass through', () => {
    assert.deepEqual(keyIntent(0xff1b, false), {type: 'close'});
    assert.deepEqual(keyIntent(0xff54, false), {type: 'down'});
    assert.deepEqual(keyIntent(0xff09, false), {type: 'next'});
    assert.deepEqual(keyIntent(0x6e, true), {type: 'next'});
    assert.deepEqual(keyIntent(0xff52, false), {type: 'up'});
    assert.deepEqual(keyIntent(0xfe20, false), {type: 'prev'});
    assert.deepEqual(keyIntent(0xff0d, false), {type: 'activate'});
    assert.deepEqual(keyIntent(0xff8d, false), {type: 'activate'});
    assert.deepEqual(keyIntent(0x33, true), {type: 'quick', index: 2});
    assert.equal(keyIntent(0x33, false), null);   // a plain 3 is text
    assert.equal(keyIntent(0x6e, false), null);   // so is a plain n
    assert.deepEqual(keyIntent(0xff51, false), {type: 'left'});
    assert.equal(keyIntent(0xff51, true), null);  // Ctrl+Left goes a word back in the text
    assert.deepEqual(keyIntent(0x7a, true), {type: 'undo'});
});

test('a row says what Enter does, and that a protected action asks first', () => {
    assert.equal(verb({action: 'system.restart', permission: 'confirm'}), 'Asks first');
    assert.equal(verb({action: 'window.activate', permission: 'none'}), 'Go there');
    assert.equal(verb({action: 'system.mute.toggle', permission: 'none'}), 'Switch');
    assert.equal(verb({action: 'system.snip', permission: 'none'}), 'Run');
    assert.equal(verb({}), '');
});

test('Once refuses a second activation until the first ends', () => {
    const once = new Once();
    assert.equal(once.begin(), true);
    assert.equal(once.begin(), false);
    once.end();
    assert.equal(once.begin(), true);
});
