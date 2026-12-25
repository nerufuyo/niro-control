// The dock reads Downloads off the main loop: one read at a time, and none that finishes after the stacks are gone; and the Trash is
// emptied only on purpose. GNOME is faked.
import {test} from 'node:test';
import assert from 'node:assert/strict';
import {registerHooks} from 'node:module';

const reads = [];                                       // folder reads, finished by the test
let timer = null;
let now = 0;                                            // ms
const ran = [], items = [];
class Item {
    label = {add_style_class_name() {}, clutter_text: {set_ellipsize() {}}};
    constructor() { items.push(this); }
    connect(_signal, run) { this.activate = run; }
}
class Menu { box = {add_style_class_name() {}}; addMenuItem() {} connect() {} open() {} }
const folder = {                                        // no enumerate_children: nothing may block
    enumerate_children_async: (...a) => reads.push(() => a[4](null, null)),
    enumerate_children_finish() {
        let batches = [[{get_name: () => 'a.part', get_attribute_uint64: () => Math.floor(Date.now() / 1000)}], []];
        return {next_files_async: (...a) => a[3](null, null), next_files_finish: () => batches.shift(), close_async() {}};
    },
};
globalThis.__fake = {
    Gio: {File: {new_for_path: () => folder}, FileQueryInfoFlags: {}, Cancellable: class { cancel() { this.done = true; } is_cancelled() { return !!this.done; } },
        SubprocessFlags: {}, Subprocess: {new: argv => ran.push(argv.join(' '))}},
    GLib: {timeout_add: (_p, _ms, fn) => { timer = fn; return 1; }, source_remove() {}, get_monotonic_time: () => now * 1000},
    GObject: {signal_stop_emission_by_name() {}}, St: {Side: {}}, Item, Menu,
};
const fake = src => ({url: `data:text/javascript,${encodeURIComponent(src)}`, shortCircuit: true});
registerHooks({resolve(spec, ctx, next) {
    if (spec.startsWith('gi://')) return fake(`export default globalThis.__fake['${spec.slice(5)}'] ?? {};`);
    if (spec.endsWith('/ui/popupMenu.js')) return fake('const {Item, Menu} = globalThis.__fake; export {Menu as PopupMenu, Item as PopupMenuItem, Item as PopupImageMenuItem, Item as PopupSeparatorMenuItem};');
    if (spec.endsWith('/ui/main.js')) return fake('export const uiGroup = {add_child() {}};');
    if (spec.endsWith('/ui/boxpointer.js')) return fake('export const PopupAnimation = {};');
    if (spec.startsWith('resource://')) return fake('export default {};');
    if (spec === './motion.js') return fake('export const animationsEnabled = () => true;');
    if (spec === './compat.js') return fake('export const box = () => ({}), px = n => n;');
    if (spec === './iconTheme.js') return fake('export class ThemeResolver {}');
    return next(spec, ctx);
}});
const settle = () => new Promise(setImmediate);

test('dock download scans do not overlap and do not outlive the stacks', async () => {
    const {IconManager} = await import('../../shell/dock/dist/lib/iconManager.js');
    const m = Object.assign(Object.create(IconManager.prototype), {_downloadTimer: 0, _downloadScan: null, _downloadActiveSeconds: 90, _downloading: 0});

    m._scheduleDownloadScan('/d'); timer();
    m._scheduleDownloadScan('/d');                      // changes while reading
    assert.equal(reads.length, 1);
    assert.equal(m._downloadTimer, 0);
    reads.shift()(); await settle();
    assert.equal(m._downloading, 1);
    assert.equal(m._downloadTimer, 1);                  // one more look afterwards

    timer();
    m._unwatchDownloads();                              // disabled while reading
    reads.shift()(); await settle();
    assert.equal(m._downloading, 0);
});

test('the Trash is emptied by a second click, never by a double click', async () => {
    const {IconManager} = await import('../../shell/dock/dist/lib/iconManager.js');
    const m = Object.assign(Object.create(IconManager.prototype), {_menuManager: {addMenu() {}}, _closeContextMenu() {}, _closeStackMenu() {}, _hideTooltip() {},
        _stackSpec: () => ({name: 'Trash', file: {}}), _stackFiles: async () => [{name: 'old.txt', file: {}}]});
    await m._openStack({}, 'trash');
    const emptied = [5000, 5200, 5700].map(at => { now = at; items.at(-1).activate(); return ran.length; });
    assert.deepEqual(emptied, [0, 0, 1]);
    assert.deepEqual(ran, ['gio trash --empty']);
});
