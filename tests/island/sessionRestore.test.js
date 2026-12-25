// The screen locking mid-restore (it turns Island off) must lose nothing. The class runs with GNOME stubbed out.
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {test} from 'node:test';

test('a restore cut short carries on after the unlock, saving nothing and starting nothing twice', () => {
    const files = new Map([['state/niro/session.json', JSON.stringify({apps: [{id: 'a', windows: [{workspace: -1}]}, {id: 'b', windows: [{}]}]})]]);
    const saved = files.get('state/niro/session.json');
    const timers = new Map();
    let next = 0;
    const started = [];
    let windowCreated;
    let stuck = 0;
    const file = path => ({
        load_contents: () => {
            if (path === '/proc/self/stat')
                return [true, new TextEncoder().encode('1 (gnome-shell) S')];
            if (!files.has(path))
                throw new Error('none');
            return [true, new TextEncoder().encode(files.get(path))];
        },
        replace_contents: bytes => files.set(path, new TextDecoder().decode(bytes)),
    });
    const deps = {
        Gio: {File: {new_for_path: file}, FileCreateFlags: {}},
        GLib: {
            build_filenamev: parts => parts.join('/'), get_user_state_dir: () => 'state', getenv: () => 'marker',
            path_get_dirname: p => p, mkdir_with_parents: () => {}, get_monotonic_time: () => 0,
            timeout_add: (_priority, _ms, run) => (timers.set(++next, run), next),
            Source: {remove: id => timers.delete(id)},
        },
        Meta: {WindowType: {NORMAL: 0}},
        // Both stay "stopped", as an app does until its window shows.
        Shell: {
            AppState: {STOPPED: 0},
            AppSystem: {get_default: () => ({connect: () => 1, disconnect: () => {},
                lookup_app: id => ({state: 0, get_windows: () => [], activate: () => started.push(id)})})},
            WindowTracker: {get_default: () => ({get_window_app: win => ({get_id: () => win.id})})},
        },
        maximize: () => {},
        global: {window_manager: {connect: () => 1, disconnect: () => {}}, display: {connect: (_signal, run) => (windowCreated = run, 1), disconnect: () => {}},
            get_window_actors: () => []},
    };
    const js = readFileSync(new URL('../../shell/island/src/sessionRestore.ts', import.meta.url), 'utf8')
        .replace(/^import[\s\S]*?;$/gm, '').replace('export class', 'class');
    const SessionRestore = new Function(...Object.keys(deps), `${js}\nreturn SessionRestore;`)(...Object.values(deps));
    const settings = {connect: () => 1, disconnect: () => {}, get_boolean: () => true, get_int: () => 1, get_strv: () => []};
    const tick = () => {
        const [id, run] = timers.entries().next().value;
        timers.delete(id);
        run();
    };

    const first = new SessionRestore(settings);
    tick(); // the delay: "a" starts
    first.destroy(); // locked

    const second = new SessionRestore(settings);
    second.save();
    // "a" was started before the lock and shows its window only now: it is still put in its place.
    windowCreated(null, {id: 'a', window_type: 0, stick: () => stuck++, get_compositor_private: () => null});
    assert.equal(stuck, 1);
    assert.equal(files.get('state/niro/session.json'), saved);
    tick(); // the delay: "b" starts
    second.destroy(); // locked again, before it settled

    new SessionRestore(settings);
    assert.equal(files.has('marker'), false);
    tick(); // the delay: nothing left
    tick(); // settled
    assert.deepEqual(started, ['a', 'b']);
    assert.equal(files.has('marker'), true);
});

test('the session is written when the windows change, not again for the same ones, and a damaged line does not stop the restore', () => {
    const files = new Map([['state/niro/session.json', JSON.stringify({apps: [null, 5, {id: 'x'}, {id: 'a', windows: [{}]}]})]]);
    const timers = new Map();
    let next = 0;
    let writes = 0;
    const started = [];
    let place = {x: 0, y: 0, width: 800, height: 600};
    const win = {skip_taskbar: false, window_type: 0, get_frame_rect: () => place, is_on_all_workspaces: () => false, get_workspace: () => ({index: () => 0}),
        get_monitor: () => 0, is_maximized: () => false, is_fullscreen: () => false, minimized: false};
    const file = path => ({
        load_contents: () => {
            if (path === '/proc/self/stat')
                return [true, new TextEncoder().encode('1 (gnome-shell) S')];
            if (!files.has(path))
                throw new Error('none');
            return [true, new TextEncoder().encode(files.get(path))];
        },
        replace_contents_bytes_async: (bytes, _etag, _backup, _flags, _cancel, done) => {
            writes++;
            files.set(path, new TextDecoder().decode(bytes.data));
            done({replace_contents_finish: () => true}, null);
        },
    });
    const deps = {
        Gio: {File: {new_for_path: file}, FileCreateFlags: {}},
        GLib: {
            build_filenamev: parts => parts.join('/'), get_user_state_dir: () => 'state', getenv: () => 'marker',
            path_get_dirname: p => p, mkdir_with_parents: () => {}, get_monotonic_time: () => 0,
            timeout_add: (_priority, _ms, run) => (timers.set(++next, run), next),
            Source: {remove: id => timers.delete(id)},
            Bytes: class { constructor(data) { this.data = data; } },
        },
        Meta: {WindowType: {NORMAL: 0}},
        Shell: {
            AppState: {STOPPED: 0},
            AppSystem: {get_default: () => ({connect: () => 1, disconnect: () => {},
                lookup_app: id => ({state: 0, get_windows: () => [], activate: () => started.push(id)})})},
            WindowTracker: {get_default: () => ({get_window_app: () => ({get_id: () => 'w', get_app_info: () => ({})})})},
        },
        maximize: () => {},
        global: {window_manager: {connect: () => 1, disconnect: () => {}}, display: {connect: () => 1, disconnect: () => {}},
            get_window_actors: () => [{meta_window: win}]},
    };
    const js = readFileSync(new URL('../../shell/island/src/sessionRestore.ts', import.meta.url), 'utf8')
        .replace(/^import[\s\S]*?;$/gm, '').replace('export class', 'class');
    const SessionRestore = new Function(...Object.keys(deps), `${js}\nreturn SessionRestore;`)(...Object.values(deps));
    const settings = {connect: () => 1, disconnect: () => {}, get_boolean: () => true, get_int: () => 1, get_strv: () => []};

    const restore = new SessionRestore(settings); // the damaged lines are skipped; "a" is still to start
    timers.values().next().value(); // the delay
    assert.deepEqual(started, ['a']);
    restore._restoring = false;
    restore.save();
    restore.save(); // the same windows: nothing more is written
    assert.equal(writes, 1);
    place = {x: 10, y: 0, width: 800, height: 600}; // one is moved
    restore.save();
    assert.equal(writes, 2);

    // At a logout the windows close one after another: each starts the wait again, so what is left half way is never saved.
    timers.clear();
    restore._scheduleSave();
    const [first] = timers.keys();
    restore._scheduleSave();
    assert.equal(timers.size, 1);
    assert.ok(!timers.has(first));
});

test('a window that says whose it is only with its first frame (Wayland) is put in its place', () => {
    let id = null;
    let firstFrame;
    const js = readFileSync(new URL('../../shell/island/src/sessionRestore.ts', import.meta.url), 'utf8')
        .replace(/^import[\s\S]*?;$/gm, '').replace('export class', 'class');
    const SessionRestore = new Function('Shell', 'Meta', 'GLib', 'global', `${js}\nreturn SessionRestore;`)(
        {WindowTracker: {get_default: () => ({get_window_app: () => id && {get_id: () => id}})}}, {WindowType: {NORMAL: 0}},
        {timeout_add: (_priority, _ms, run) => run(), build_filenamev: parts => parts.join('/'), get_user_state_dir: () => '', getenv: () => 'x'}, {});
    const placed = [];
    const restore = Object.assign(Object.create(SessionRestore.prototype), {_settings: {get_boolean: () => true}, _pending: new Map([['a', {entry: {windows: [{workspace: -1}]}}]])});
    restore._place({window_type: 0, stick: () => placed.push('stick'), get_compositor_private: () => ({connect_after: (_signal, run) => (firstFrame = run)})});
    assert.deepEqual(placed, []);
    id = 'a';
    firstFrame();
    assert.deepEqual(placed, ['stick']);
});
