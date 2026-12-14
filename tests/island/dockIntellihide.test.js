// What counts as covering the dock. With a row of its own (Auto-hide off) a maximized window never does: its size follows the
// reserved room a moment late, and judged by it the dock stayed hidden behind an empty strip. GNOME is faked.
import {test} from 'node:test';
import assert from 'node:assert/strict';
import {registerHooks} from 'node:module';

const fake = src => ({url: `data:text/javascript,${encodeURIComponent(src)}`, shortCircuit: true});
registerHooks({resolve(spec, ctx, next) {
    if (spec.startsWith('gi://')) return fake('export default {WindowTracker: {get_default: () => ({})}};');
    if (spec === './signalManager.js') return fake('export class SignalManager { connect() {} disconnectAll() {} }');
    return next(spec, ctx);
}});

const workspace = {};
const window = flags => ({maximized_vertically: false, fullscreen: false, ...flags, showing_on_its_workspace: () => true,
    get_workspace: () => workspace, get_frame_rect: () => ({x: 0, y: 0, width: 1920, height: 1080})});
let windows = [];
globalThis.global = {workspace_manager: {get_active_workspace: () => workspace}, display: {}, window_manager: {},
    get_window_actors: () => windows.map(w => ({get_meta_window: () => w}))};

test('a maximized window covers a dock without its own row, only a full-screen one covers a dock with it', async () => {
    const {Intellihide} = await import('../../shell/dock/dist/lib/intellihide.js');
    const covered = (ownRoom, flags) => {
        windows = [window(flags)];
        const hide = new Intellihide();
        hide.ownRoom = ownRoom;
        hide.start(() => {});
        hide.setDockRect(800, 1000, 300, 60);
        return hide.isOverlapping();
    };
    assert.equal(covered(false, {maximized_vertically: true}), true);
    assert.equal(covered(true, {maximized_vertically: true}), false);
    assert.equal(covered(true, {fullscreen: true}), true);
});
