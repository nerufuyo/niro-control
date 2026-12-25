// "Hide over full-screen apps": the dock goes for as long as one has the display, or waits at the edge, as the setting says. GNOME is faked.
import {test} from 'node:test';
import assert from 'node:assert/strict';
import {registerHooks} from 'node:module';

const monitor = {inFullscreen: false};
globalThis.__layoutManager = {primaryMonitor: monitor, panelBox: {visible: false}};   // no trackChrome: the dock hides itself, GNOME's rule for chrome is not asked
globalThis.global = {window_group: {visible: true}};
const fake = src => ({url: `data:text/javascript,${encodeURIComponent(src)}`, shortCircuit: true});
registerHooks({resolve(spec, ctx, next) {
    if (spec.startsWith('gi://')) return fake('export default {};');
    if (spec.endsWith('/ui/main.js')) return fake('export const layoutManager = globalThis.__layoutManager;');
    if (spec === './compat.js') return fake('export const box = () => {}, inhibitScanout = box, isWayland = () => true, px = n => n, setVertical = box;');
    const part = ctx.parentURL?.endsWith('/dockManager.js') && {dockVisibility: ['DockVisibility'], genie: ['genie', 'stopGenies'], iconManager: ['IconManager', 'barRoom'],
        intellihide: ['Intellihide'], magnification: ['Magnification'], mediaManager: ['MediaManager'], signalManager: ['SignalManager'], windowPreview: ['WindowPreviewPopup']}[spec.slice(2, -3)];
    if (part) return fake(part.map(name => /^[A-Z]/.test(name) ? `export class ${name} {}` : `export const ${name} = () => 0`).join(';'));
    return next(spec, ctx);
}});
const {DockManager} = await import('../../shell/dock/dist/lib/dockManager.js');

// An app goes full screen, the Overview opens over it and closes, the app leaves.
function run(reveal, visibility) {
    const did = [];
    const dock = Object.assign(Object.create(DockManager.prototype), {
        _settings: {get_boolean: () => reveal}, _container: {}, _fsForced: false, _overviewHidden: false, _updatePosition() {}, _hidingWanted: () => false,
        _visibility: visibility && {setOverviewHidden: hidden => did.push(hidden ? 'gone' : 'back')},
        _startAutoHide: () => did.push('waits at the edge'), _stopAutoHide: () => did.push('stands again'),
    });
    for (const [inFullscreen, windows] of [[true, true], [true, false], [true, true], [false, true]]) {
        monitor.inFullscreen = inFullscreen;
        global.window_group.visible = windows;
        dock._syncFullscreen();
    }
    return did;
}

test('a dock at the top goes while the open island reaches down to it, one elsewhere stays', () => {
    const run = position => {
        const did = [], dock = Object.assign(Object.create(DockManager.prototype), {_settings: {get_boolean: () => true, get_int: () => 0}, _container: {}, _fsForced: false, _overviewHidden: false, _dockPosition: position,
            _hidingWanted: () => false, _visibility: {setOverviewHidden: hidden => did.push(hidden ? 'gone' : 'back')}});
        monitor.inFullscreen = false;
        global.window_group.visible = true;
        [8, 268, 300, 8].forEach(tall => dock.leaveRoom(tall));
        return did;
    };
    assert.deepEqual([3, 0].map(run), [['gone', 'back'], []]);
});

test('off: the dock is gone while the full-screen app lasts; on: it waits at the edge, but not in the Overview', () => {
    assert.deepEqual(run(false, true), ['gone', 'back']);
    assert.deepEqual(run(true, false), ['waits at the edge', 'stands again', 'waits at the edge', 'stands again']);
});
