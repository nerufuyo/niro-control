// Tile's extension.js with GNOME faked: windows open at enable() are not "new" (the lock screen re-enables Tile), and only a missing file is empty.
import {test} from 'node:test';
import assert from 'node:assert/strict';
import {registerHooks} from 'node:module';

const NOT_FOUND = 1;
let loadError = null;
const timers = [];
const area = {x: 0, y: 32, width: 1536, height: 832};
const layoutManager = {_startingUp: false, connect: () => 1, getWorkAreaForMonitor: () => area};
globalThis.__fake = {
    Meta: {GrabOp: {}, WindowType: {NORMAL: 0}, KeyBindingFlags: {}},
    Shell: {ActionMode: {}},
    Mtk: {Rectangle: function (r) { Object.assign(this, r); }},
    GLib: {PRIORITY_DEFAULT: 0, timeout_add: (_p, _ms, run) => timers.push(run), build_filenamev: p => p.join('/'), get_user_config_dir: () => '/fake'},
    Gio: {IOErrorEnum: {NOT_FOUND}, File: {new_for_path: () => ({load_contents() { throw loadError; }})}},
    main: {layoutManager, wm: {addKeybinding() {}}},
};
const fake = src => ({url: `data:text/javascript,${encodeURIComponent(src)}`, shortCircuit: true});
registerHooks({resolve(spec, ctx, next) {
    if (spec.startsWith('gi://')) return fake(`export default globalThis.__fake['${spec.slice(5)}'] ?? {};`);
    if (spec.endsWith('/ui/main.js')) return fake('export const {layoutManager, wm} = globalThis.__fake.main;');
    if (spec.endsWith('/extensions/extension.js')) return fake('export class Extension {}');
    if (spec.endsWith('/misc/config.js')) return fake("export const PACKAGE_VERSION = '50';");
    if (spec === './switcher.js') return fake('export class LayoutSwitcher {}');
    return next(spec, ctx);
}});

const moved = [];
const win = name => ({window_type: 0, get_compositor_private: () => ({}), get_wm_class: () => 'app', get_wm_class_instance: () => name,
    change_workspace_by_index: () => moved.push(name), connect: () => 1});
let windows = [];
globalThis.global = Object.assign(globalThis, {
    get_window_actors: () => windows.map(meta_window => ({meta_window})),
    window_manager: {connect: () => 1}, display: {connect: () => 1}, workspace_manager: {get_n_workspaces: () => 4},
});
const settings = {get_string: k => (k === 'window-rules' ? 'rule' : ''), get_boolean: () => false, connect: () => 1};

const {default: Tile} = await import('../../shell/tile/extension.js');

function enabled() {
    const tile = new Tile();
    Object.assign(tile, {getSettings: () => settings, _exportDBus() {}, _loadEngine: () => []});
    tile.enable();
    tile._rules = [{match: 'app', workspace: 2}];
    return tile;
}

test('window rules skip the windows already open at enable, but not at login', () => {
    windows = [win('old')];
    const tile = enabled();
    windows.push(win('new'));
    tile._sync();
    assert.deepEqual(moved, ['new']);

    moved.length = 0;
    layoutManager._startingUp = true;
    enabled()._sync();
    assert.deepEqual(moved, ['old', 'new']);
});

test('loading a stored file: only "not found" is empty', () => {
    const {load} = Tile.prototype._workspaceHost.call({});
    loadError = {matches: (_domain, code) => code === NOT_FOUND};
    assert.equal(load('tile-groups.json'), null);
    loadError = Object.assign(new Error('permission denied'), {matches: () => false});
    assert.throws(() => load('tile-groups.json'), /permission denied/);
});

test('a window that gets no smaller than its minimum ends on the screen; one that is only slow keeps its tile', () => {
    const r = {x: 772, y: 40, width: 756, height: 816};  // the right half of a laptop's screen
    const app = least => ({frame: {...area}, get_monitor: () => 0, get_compositor_private: () => ({}), get_frame_rect() { return this.frame; },
        move_resize_frame(_user, x, y, width, height) { this.frame = {x, y, width: Math.max(width, least), height}; },
        move_frame(_user, x, y) { this.frame = {...this.frame, x, y}; }});
    const tile = Object.assign(new Tile(), {_settings: settings, _placed: new Map(), _from: new Map(), _glides: new Map(), _glide() {}});
    const look = () => timers.splice(0).forEach(run => run());

    const discord = app(940);
    tile._place(discord, r);
    look();
    look();
    assert.deepEqual([discord.frame.x, discord.frame.width], [area.width - 940, 940]);
    tile._place(discord, r);                            // the next time round it is asked there at once, not back to the corner first
    assert.equal(discord.frame.x, area.width - 940);

    const slow = app(940);
    tile._place(slow, r);
    look();                                             // still as big as before ...
    slow.frame = {...r};                                // ... and then it answers
    look();
    assert.deepEqual([slow.frame.x, tile._placed.get(slow).least], [r.x, undefined]);
});

test('a window the person snapped to half the screen afterwards stays there', () => {
    const half = {window_type: 0, maximized_horizontally: false, maximized_vertically: true, resizeable: true, get_transient_for: () => null, is_on_all_workspaces: () => false};
    const eligible = placed => Object.assign(new Tile(), {_settings: {get_strv: () => []}, _placed: new Map(placed), _floating: new Set(), _rules: [], _engineActions: () => ({}), _classes: () => []})._eligible(half);
    assert.deepEqual([eligible([]), eligible([[half, {}]])], [true, false]);
});

test('the layout is told the size each window insists on; a window or a GNOME that does not say is left out', () => {
    const tile = Object.assign(new Tile(), {_settings: {...settings, get_int: () => 8, get_double: () => 0.5}, _shape: new Map(), _layoutAt: () => 'dwindle'});
    const shadow = r => ({width: r.width - 28, height: r.height - 29});
    const windows = [{get_min_size: () => [true, 628, 429], client_rect_to_frame_rect: shadow}, {get_min_size: () => [false, 0, 0]}, {}];
    assert.deepEqual(tile._options(0, 0, 3, windows).least, [{width: 600, height: 400}, {width: 0, height: 0}, {width: 0, height: 0}]);
});
