// The profile engine against real schemas (a throw-away settings backend) and a throw-away config folder.
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';

import {CATALOG} from '../../control/build/catalog.js';
import {LEFT_OUT} from '../../control/build/profileLogic.js';
import {MANUAL, ProfileEngine} from '../../control/build/profiles.js';
import {Stores} from '../../control/build/store.js';

const fail = m => { throw new Error(m); };
const eq = (a, b, what) => JSON.stringify(a) === JSON.stringify(b) || fail(`${what}: expected ${JSON.stringify(b)}, got ${JSON.stringify(a)}`);
const tmp = GLib.dir_make_tmp('niro-profiles-XXXXXX');
const builtinDir = GLib.path_get_dirname(import.meta.url.replace('file://', '')) + '/../../control/profiles';
const stores = new Stores();
const engine = new ProfileEngine(stores, {root: tmp, builtinDir});
const value = id => engine.readItem(CATALOG.find(i => i.id === id));

// capture covers every registered setting that has an owner, less those no file may hold, and the ones Look owns are covered by Look
const captured = engine.capture();
eq(Object.keys(captured).length, CATALOG.filter(i => !i.managed && !LEFT_OUT.has(i.id)).length, 'captured settings');
for (const m of CATALOG.filter(i => i.managed)) if (!(m.managed in captured)) fail(`${m.id} is not covered by ${m.managed}`);
eq(CATALOG.length, 257, 'registered settings');

// built-in profiles are listed first, protected, and resolve through extends
const names = engine.list().map(p => p.name);
eq(names.slice(0, 4), ['Everyday', 'Deep Work', 'Creative', 'Gaming'], 'built-ins');
for (const verb of [() => engine.rename('gaming', 'x'), () => engine.remove('gaming'), () => engine.updateFromCurrent('gaming')])
    try { verb(); fail('a built-in profile was changed'); } catch (e) { if (!/built-in/.test(e.message)) throw e; }
const dw = engine.get('deep-work');
eq(engine.settingsOf(dw)['niro.accent'], '#E8472B', 'inherited from Everyday');
eq(engine.settingsOf(dw)['niro.opacity'], 92, 'own value wins');

// preview, apply, active, modifications
const before = engine.capture();
const planned = engine.preview(engine.settingsOf(dw));
if (!planned.length || planned.some(c => c.from === undefined)) fail('preview should list real changes');
const r = engine.apply('deep-work');
if (!r.ok) fail(`apply failed: ${JSON.stringify(r)}`);
eq(value('niro.opacity'), 92, 'applied opacity');
eq(value('dock.auto-hide'), true, 'applied dock auto-hide');
eq(value('island.auto-hide'), 'windows', 'applied island auto-hide');
eq(engine.active(), 'deep-work', 'active profile');
eq(engine.modifications().length, 0, 'nothing modified right after applying');
eq(engine.apply('deep-work').changed.length, 0, 'applying twice changes nothing');
stores.by.niro.set_int('opacity', 50);
eq(engine.modifications().map(c => c.id), ['niro.opacity'], 'a manual change is seen');

// unrelated settings are untouched
const after = engine.capture();
const touched = Object.keys(after).filter(k => JSON.stringify(after[k]) !== JSON.stringify(before[k]));
for (const id of touched) if (!(id in engine.settingsOf(dw)) && id !== 'niro.opacity') fail(`${id} changed but the profile does not name it`);
const gnome = new Gio.Settings({schema_id: 'org.gnome.desktop.interface'});
void gnome;

// automatic backup before applying, and restore (undo)
const backups = engine.backups();
if (!backups.length || !/Before applying Deep Work/.test(backups[0].label)) fail('no backup was made before applying');
eq(backups[0].count, Object.keys(before).length, 'backup holds every setting');
const restored = engine.restore(backups[0].file);
if (!restored.ok) fail('restore failed');
eq(engine.capture(), before, 'restoring the backup brings back every setting');
eq(engine.active(), null, 'a restore brings back which profile was in use (none)');

// create (all, partial), rename, duplicate, delete
stores.by.niro.set_int('opacity', 61);
const mine = engine.create('My look');
eq(mine.id, 'my-look', 'new id');
eq(Object.keys(mine.settings).length, Object.keys(before).length, 'a full profile holds every setting');
const partial = engine.create('Only dock', {menus: ['Dock']});
if (!Object.keys(partial.settings).every(id => id.startsWith('dock.'))) fail('a partial profile holds only its menu');
eq(engine.create('My look').id, 'my-look-2', 'ids stay unique');
engine.rename('my-look', 'Renamed');
eq(engine.get('my-look').name, 'Renamed', 'rename');
const copy = engine.duplicate('my-look');
eq(copy.name, 'Renamed copy', 'duplicate');
stores.by.niro.set_int('opacity', 33);
engine.updateFromCurrent('my-look');
eq(engine.get('my-look').settings['niro.opacity'], 33, 'update from current');
engine.apply('only-dock');
eq(engine.active(), 'only-dock', 'a partial profile can be applied');
engine.remove('only-dock');
eq(engine.active(), null, 'deleting the active profile clears it');
if (engine.get('only-dock')) fail('profile was not deleted');

// export and import, round trip, and refusals
const out = `${tmp}/export.json`;
engine.exportTo('deep-work', out);
const imported = engine.importFrom(out);
eq(imported.profile.id, 'deep-work-2', 'import never replaces a built-in');
eq(imported.profile.builtin, undefined, 'an imported profile is not built-in');
eq(engine.settingsOf(engine.get(imported.profile.id)), engine.settingsOf(dw), 'a round trip keeps every setting');
GLib.file_set_contents(`${tmp}/bad.json`, JSON.stringify({format: 'niro-profile', version: 1, name: 'Bad', settings: {'niro.opacity': 999}}));
try { engine.importFrom(`${tmp}/bad.json`); fail('an invalid profile was imported'); } catch (e) { if (!/at most 100/.test(e.message)) throw e; }
GLib.file_set_contents(`${tmp}/junk.json`, 'not json');
try { engine.importFrom(`${tmp}/junk.json`); fail('junk was imported'); } catch (e) { if (!/Can't read/.test(e.message)) throw e; }
GLib.file_set_contents(`${tmp}/future.json`, JSON.stringify({format: 'niro-profile', version: 99, name: 'F', settings: {}}));
try { engine.importFrom(`${tmp}/future.json`); fail('a newer profile was imported'); } catch (e) { if (!/newer/.test(e.message)) throw e; }

// a failed write rolls everything back
const start = engine.capture();
const target = {'niro.opacity': 10, 'dock.icon-size': 100, 'island.auto-hide': 'always', 'dock.auto-hide': false};
const real = engine.writeItem.bind(engine);
let writes = 0;
engine.writeItem = (item, v) => { if (++writes === 3) throw new Error('disk full'); real(item, v); };
const bad = engine.applySettings(target);
engine.writeItem = real;
eq(bad.ok, false, 'a failed write is reported');
eq(bad.failed.error, 'disk full', 'the failure is named');
eq(bad.rolledBack, true, 'the earlier writes were put back');
eq(engine.capture(), start, 'nothing changed after the rollback');

// a file from somebody else cannot change where the Home Assistant token or the snips go, and none of yours says where that is
{
    const own = {'ha-url': 'http://203.0.113.5:8123', 'snip-upload-url': 'https://203.0.113.5/up'}, theirs = 'https://203.0.113.9';
    for (const [key, url] of Object.entries(own)) stores.by.niro.set_string(key, url);
    if (JSON.stringify([engine.create('Shared'), engine.settingsOf(engine.get('shared'))]).includes('203.0.113')) fail('a profile holds an address');
    const file = `${tmp}/theirs.json`, settings = {'niro.accent': '#112233', 'niro.ha-url': theirs, 'niro.snip-upload-url': theirs, 'niro.preset': 'balanced'};
    GLib.file_set_contents(file, JSON.stringify({format: 'niro-profile', version: 1, name: 'Theirs', settings}));
    const {profile, warnings} = engine.importFrom(file);
    eq([Object.keys(profile.settings), warnings.length], [['niro.accent'], 3], 'an import leaves the addresses and the preset out, and says so');
    GLib.file_set_contents(file, JSON.stringify({format: 'niro-backup', version: 1, createdAt: '', label: 'x', settings, unset: [...LEFT_OUT]}));
    if (!engine.apply(profile.id).ok || !engine.restore(file).ok) fail('the rest was not applied');
    for (const [key, url] of Object.entries(own)) eq(stores.by.niro.get_string(key), url, key);
    for (const key of Object.keys(own)) stores.by.niro.reset(key);
}

// backups are capped
for (let i = 0; i < 14; i++) { GLib.usleep(2000); engine.backup(`n${i}`); }
eq(engine.backups().length, 10, 'only the last ten backups are kept');
// a backup file without a label is skipped, not a page that cannot be drawn
const sample = engine.backups()[0].file;
const odd = sample.replace(/[^/]+$/, '9999-odd.json');
GLib.file_set_contents(odd, new TextDecoder().decode(GLib.file_get_contents(sample)[1]).replace(/"label":\s*"[^"]*",?/, ''));
eq(engine.backups().length, 10, 'a backup with no label is not listed');
Gio.File.new_for_path(odd).delete(null);
print('profiles: ok');

// ---- Reliability: explicit values versus defaults, an interrupted change, a rollback that cannot finish, import limits
const userSet = (source, key) => stores.by[source].get_user_value(key) !== null;
for (const [source, key] of [['island', 'alert-power'], ['island', 'chimes'], ['dock', 'bounce-on-launch'], ['niro', 'opacity']]) stores.by[source].reset(key);
if (userSet('island', 'alert-power') || userSet('niro', 'opacity')) fail('the starting point should have unset keys');
engine.backup('start');
const startBackup = engine.backups()[0];
if (!startBackup) fail('no backup to restore');
const tgt = {'island.alert-power': false, 'island.chimes': false, 'niro.opacity': 40, 'dock.bounce-on-launch': false};
if (!engine.applySettings(tgt).ok) fail('apply failed');
if (!userSet('island', 'alert-power') || !userSet('niro', 'opacity')) fail('applying should store values');
const back = engine.restore(startBackup.file);
if (!back.ok) fail('restore failed');
for (const [source, key] of [['island', 'alert-power'], ['island', 'chimes'], ['dock', 'bounce-on-launch'], ['niro', 'opacity']])
    if (userSet(source, key)) fail(`${source}.${key} was written back as a chosen value instead of being unset`);
if (!(back.reset >= 4)) fail(`restore reported ${back.reset} unset keys`);
eq(value('niro.opacity'), 58, 'unset opacity is its default again');

// a key that was explicitly set before stays explicit after a round trip (even when it equals the default)
stores.by.niro.set_int('opacity', 80);
engine.backup('explicit');
const explicit = engine.backups()[0];
engine.applySettings({'niro.opacity': 30});
engine.restore(explicit.file);
if (!userSet('niro', 'opacity')) fail('an explicitly stored value should stay stored');
stores.by.niro.reset('opacity');

// a rollback restores unset keys as unset too
const w0 = engine.writeItem.bind(engine);
let n0 = 0;
engine.writeItem = (item, v) => { if (++n0 === 3) throw new Error('boom'); w0(item, v); };
const failed = engine.applySettings({'island.alert-power': false, 'island.chimes': false, 'dock.bounce-on-launch': false, 'niro.opacity': 10});
engine.writeItem = w0;
eq(failed.rolledBack, true, 'rolled back');
if (userSet('island', 'alert-power') || userSet('island', 'chimes') || userSet('niro', 'opacity')) fail('a rollback left stored values where there were none');
eq(engine.interrupted(), null, 'a clean rollback leaves no journal');

// a rollback that cannot finish keeps the journal, and the backup it names puts things right
let n1 = 0, undoing = false;
engine.writeItem = (item, v) => {
    n1++;
    if (n1 === 3) { undoing = true; throw new Error('first failure'); }
    if (undoing) throw new Error('cannot put it back');
    w0(item, v);
};
const stuck = engine.applySettings({'island.alert-power': false, 'island.chimes': false, 'dock.bounce-on-launch': false}, 'Before the stuck change');
engine.writeItem = w0;
eq(stuck.ok, false, 'failed');
eq(stuck.rolledBack, false, 'the rollback could not finish');
if (!stuck.rollbackErrors.length) fail('the errors of the rollback are reported');
const pending = new ProfileEngine(stores, {root: tmp, builtinDir}).interrupted();
if (!pending || !pending.backup) fail('an unfinished change is remembered, with its backup');
const fixed = new ProfileEngine(stores, {root: tmp, builtinDir}).recover();
if (!fixed.ok) fail('recovery failed');
eq(engine.interrupted(), null, 'recovery clears the note');
if (userSet('island', 'alert-power') || userSet('island', 'chimes')) fail('recovery should have put the keys back as they were');

// import limits and messages
GLib.file_set_contents(`${tmp}/huge.json`, JSON.stringify({format: 'niro-profile', version: 1, name: 'Huge', settings: {}, pad: 'x'.repeat(300 * 1024)}));
try { engine.importFrom(`${tmp}/huge.json`); fail('a huge file was imported'); } catch (e) { if (!/too big/.test(e.message)) throw e; }
GLib.file_set_contents(`${tmp}/broken.json`, '{\n  "format": "niro-profile",\n  "name": \n}');
try { engine.importFrom(`${tmp}/broken.json`); fail('broken JSON was imported'); } catch (e) { if (!/line \d+,? column \d+/.test(e.message)) throw new Error(`no position in: ${e.message}`); }
GLib.file_set_contents(`${tmp}/many.json`, JSON.stringify({format: 'niro-profile', version: 1, name: 'Many', settings: {'niro.opacity': 500, 'dock.icon-size': 5, 'island.auto-hide': 'x'}}));
try { engine.importFrom(`${tmp}/many.json`); fail('invalid values were imported'); } catch (e) {
    if (!/at most 100/.test(e.message) || !/at least 16/.test(e.message) || !/one of/.test(e.message)) throw new Error(`not every error is listed: ${e.message}`);
}
// the notes of an apply name what has no effect
const noted = engine.applySettings({'island.hover-delay': 300, 'island.open-on': 'click'});
if (!noted.notes.length || !/no effect/.test(noted.notes[0].text)) fail('an inactive setting should be noted');
print('profiles reliability: ok');

// per-application rules travel with profiles: applied, listed in the preview, and put back by Undo (a restore of the backup)
{
    const rulesItem = CATALOG.find(i => i.id === 'niro.app-rules');
    const mine = JSON.stringify({'org.gnome.Nautilus': {mode: 'exclude'}});
    engine.writeItem(rulesItem, mine);
    const target = {...engine.capture(), 'niro.app-rules': '{}'};
    const planned = engine.preview(target).find(c => c.id === 'niro.app-rules');
    if (!planned) fail('the rules change is missing from the preview');
    const r = engine.applySettings(target, 'rules test');
    if (!r.ok) fail(`applying rules failed: ${JSON.stringify(r)}`);
    eq(value('niro.app-rules'), '{}', 'rules applied');
    const undo = engine.restore(engine.backups()[0].file);
    if (!undo.ok) fail('undo failed');
    eq(value('niro.app-rules'), mine, 'rules restored by Undo');
    print('profiles: per-application rules ok');
}

// a file that is not a valid profile still holds its id: nothing new is written over it
{
    const junk = `${engine.profilesDir}/kept.json`;
    GLib.file_set_contents(junk, 'not json');
    GLib.file_set_contents(`${tmp}/kept-import.json`, JSON.stringify({format: 'niro-profile', version: 1, name: 'Kept', settings: {}}));
    eq([engine.create('Kept').id, engine.importFrom(`${tmp}/kept-import.json`).profile.id], ['kept-2', 'kept-3'], 'ids of files are taken');
    eq(new TextDecoder().decode(GLib.file_get_contents(junk)[1]), 'not json', 'the file is untouched');
}

// one value out of range: left out and said, the rest is read and applied, and the file keeps it
{
    const settings = {'niro.opacity': 500, 'island.hover-delay': 300};
    const file = `${engine.profilesDir}/partly.json`;
    GLib.file_set_contents(file, JSON.stringify({format: 'niro-profile', version: 1, id: 'partly', name: 'Partly', settings}));
    eq(Object.keys(engine.get('partly').settings), ['island.hover-delay'], 'listed without the bad value');
    if (!/at most 100/.test(engine.apply('partly').skipped.join())) fail('apply should say what it left out');
    engine.rename('partly', 'Partly renamed');
    eq(JSON.parse(new TextDecoder().decode(GLib.file_get_contents(file)[1])).settings, settings, 'a rename keeps what the file held');
    const backup = `${tmp}/partly-backup.json`;
    GLib.file_set_contents(backup, JSON.stringify({format: 'niro-backup', version: 1, createdAt: '', label: 'x', settings}));
    const restored = engine.restore(backup);
    eq([restored.ok, restored.skipped.length], [true, 1], 'the backup restores, less the bad value');
    if (value('niro.opacity') === 500) fail('an invalid value was written');
    print('profiles: invalid values and taken files ok');
}

// a game, as Island's Game Mode asks for it on the command line: what was changed by hand and the profile in use come back after it, and
// however many games there were, a backup made by hand is still there
{
    GLib.setenv('NIRO_CONFIG_DIR', tmp, true); GLib.setenv('NIRO_BUILTIN_DIR', builtinDir, true);
    const {runCli} = await import('../../control/build/cli.js');
    const niro = (...args) => { let out = ''; const say = globalThis.print; globalThis.print = t => { out += t; }; try { eq(runCli(args), 0, args.join(' ')); } finally { globalThis.print = say; } return out; };
    engine.apply('everyday');
    stores.by.niro.set_int('opacity', 47);
    const was = engine.capture(), manual = engine.backup(MANUAL).file;
    for (let i = 0; i < 7; i++) {
        const backup = niro('--apply-profile', 'gaming', '--backup-file');
        eq(niro('--current-profile'), 'gaming', 'the game has its profile');
        niro('--restore-backup', backup);
        eq([engine.capture(), niro('--current-profile')], [was, 'everyday modified'], 'after the game');
    }
    if (!engine.backups().some(b => b.file === manual)) fail('the backup made by hand was pushed out');
    // an Undo is no new state to come back to: it makes no backup
    const {backup} = engine.apply('gaming');
    engine.restore(backup, '');
    eq(engine.backups()[0].file, backup, 'the newest backup after an Undo');
    print('profiles: games and backups by hand ok');
}
