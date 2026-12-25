// A banner GNOME is showing as Island takes over (they waited behind the lock screen) becomes Island's, silently. GNOME is faked.
import {test} from 'node:test';
import assert from 'node:assert/strict';
import {registerHooks} from 'node:module';

class Emitter {
    on = {};
    connect(signal, run) { this.on[signal] = run; return 1; }
    disconnect() {}
    emit(signal, ...args) { this.on[signal]?.(this, ...args); }
}
globalThis.__fake = {
    Gio: {Settings: class extends Emitter { get_boolean() { return true; } }},
    Emitter, tray: Object.assign(new Emitter(), {_updateState() {}}),
};
const fake = src => ({url: `data:text/javascript,${encodeURIComponent(src)}`, shortCircuit: true});
registerHooks({resolve(spec, ctx, next) {
    if (spec === 'gi://Gio') return fake('export default globalThis.__fake.Gio;');
    if (spec.endsWith('/ui/main.js')) return fake('export const messageTray = globalThis.__fake.tray;');
    if (spec.endsWith('/ui/messageTray.js')) return fake('export const Urgency = {LOW: 0, NORMAL: 1, CRITICAL: 3}, NotificationDestroyedReason = {};');
    if (spec.endsWith('/misc/signals.js')) return fake('export const EventEmitter = globalThis.__fake.Emitter;');
    return next(spec, ctx);
}});
const {NotificationCenter} = await import('../../shell/island/build/src/notifications.js');

// GNOME's tray with a banner in `state` (messageTray.js: 2 SHOWN, 3 HIDING) as Island starts: what comes of it.
async function takeOver(state) {
    const did = [];
    const source = Object.assign(new Emitter(), {policy: {showBanners: true}});
    let seen = true;                                    // GNOME marks one as it shows it, and asks for a banner again for one no longer seen
    const shown = {__proto__: {playSound: () => did.push('sound')}, source, urgency: 1, isTransient: true, get acknowledged() { return seen; },
        set acknowledged(on) { seen = on; if (!on) { source.emit('notification-request-banner', shown); shown.playSound(); } }};
    source.notifications = [shown];
    Object.assign(globalThis.__fake.tray, {getSources: () => [source], _bannerBlocked: false, _notification: shown, _notificationState: state,
        _hideNotification() { did.push('put away'); if (shown.isTransient) source.notifications = []; }});
    const center = new NotificationCenter({connect: () => 1, get_boolean: () => false});
    await new Promise(setImmediate);                    // the island is built in steps, and listens only at the last one
    center.connect('banner', (_center, notification) => did.push(notification === shown ? 'banner' : '?'));
    center.showCut();
    await new Promise(setImmediate);
    if (did.length) shown.playSound();                  // its sound is its own again
    return did;
}

test('a banner cut off by Island shows again as Island\'s, without a second sound; one already going is left', async () => {
    assert.deepEqual(await takeOver(2), ['put away', 'banner', 'sound']);   // also a transient one, which GNOME deletes as it puts it away
    assert.deepEqual(await takeOver(3), []);
});
