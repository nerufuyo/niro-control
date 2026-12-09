// The emulator extension with GNOME faked: a Wayland window has no class yet when it is created, and is handled once it has one.
import {test} from 'node:test';
import assert from 'node:assert/strict';
import {registerHooks} from 'node:module';

registerHooks({resolve(spec, ctx, next) {
    if (spec.endsWith('/extensions/extension.js'))
        return {url: `data:text/javascript,${encodeURIComponent('export class Extension {}')}`, shortCircuit: true};
    return next(spec, ctx);
}});

let created = null;
globalThis.global = {display: {connect: (_s, f) => { created = f; return 1; }, disconnect() {}}, get_window_actors: () => []};
const {default: Emulator} = await import('../../shell/emulator/build/extension.js');

function window(title) {
    const handlers = new Map();
    let id = 0;
    const w = {cls: null, title, above: false, minimized: false,
        get_wm_class: () => w.cls, get_title: () => w.title, get_transient_for: () => null, make_above: () => { w.above = true; },
        connect: (s, f) => { handlers.set(++id, [s, f]); return id; }, disconnect: i => assert.ok(handlers.delete(i)),
        emit: s => [...handlers.values()].filter(([n]) => n === s).forEach(([, f]) => f()), handlers};
    return w;
}

test('a window named Emulator only after it is created is still kept on top, and disable lets go of it', () => {
    const ext = new Emulator();
    ext.enable();
    const w = window('Android Emulator - Pixel_8:5554');
    created(null, w);
    assert.equal(w.above, false);
    w.cls = 'Emulator';
    w.emit('notify::wm-class');
    assert.equal(w.above, true);
    ext.disable();
    assert.equal(w.handlers.size, 0);
});
