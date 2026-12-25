// Moving the mouse takes the screen back from the assistant, also while a picture of it is taken. GNOME is faked.
import {test} from 'node:test';
import assert from 'node:assert/strict';
import {registerHooks} from 'node:module';

let pointer = [500, 500];
let whileTaken = null;                                  // what the user does as the picture is taken
const pressed = [];
const app = {};
globalThis.__fake = {
    Clutter: {ScrollDirection: {}, InputDeviceType: {}, PickMode: {}, ButtonState: {PRESSED: 1, RELEASED: 0}},
    GdkPixbuf: {Pixbuf: {get_file_info: () => [null, 1280, 720]}},
    Gio: {File: {new_for_path: () => ({replace: () => ({close() {}})})}, FileCreateFlags: {}},
    GLib: {build_filenamev: p => p.join('/'), get_user_runtime_dir: () => '/run', uuid_string_random: () => 'id', get_monotonic_time: () => 0,
        timeout_add: (_p, _ms, run) => setImmediate(run), source_remove: clearImmediate},
    Shell: {Screenshot: class { screenshot(_cursor, _stream, done) { whileTaken?.(); done(this, null); } screenshot_finish() {} }},
    seat: {create_virtual_device: () => ({notify_absolute_motion: (_t, ...at) => { pointer = at; }, notify_button: (_t, _b, down) => down && pressed.push([...pointer]), run_dispose() {}})},
};
globalThis.global = {
    stage: {width: 1280, height: 720, get_actor_at_pos: () => app}, get_pointer: () => [...pointer, 0],
    window_group: {contains: actor => actor === app}, top_window_group: {contains: () => false},
};
const fake = src => ({url: `data:text/javascript,${encodeURIComponent(src)}`, shortCircuit: true});
registerHooks({resolve(spec, ctx, next) {
    if (spec.startsWith('gi://')) return fake(`export default globalThis.__fake['${spec.slice(5)}'];`);
    if (spec.endsWith('/ui/main.js')) return fake('export const sessionMode = {isLocked: false}, modalCount = 0;');
    if (spec === './clipboard.js') return fake('export const isTerminal = () => false;');
    if (spec === './compat.js') return fake('export const clutterBackend = () => ({get_default_seat: () => globalThis.__fake.seat});');
    return next(spec, ctx);
}});
const {ScreenControl} = await import('../../shell/island/build/src/screen.js');

test('the user takes the mouse as a picture is taken: that look is refused, and every press after it', async () => {
    const screen = new ScreenControl({}, {});
    const look = () => screen.look(async () => true, () => {});
    assert.match(await look(), /^screenshot 1280×720/);
    assert.equal(await screen.click({x: 800, y: 400}), undefined);
    assert.match(await look(), /^screenshot/);           // the pointer is where the assistant left it
    whileTaken = () => { pointer = [100, 100]; };
    assert.match((await look()).detail, /took over/);
    whileTaken = null;
    assert.match((await screen.click({x: 900, y: 600})).detail, /took over/);
    assert.deepEqual(pressed, [[800, 400]]);
    screen.end();                                        // the next request asks again, and starts anew
    assert.match(await look(), /^screenshot/);
    screen.destroy();
});
