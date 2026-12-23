// The panel's map: every setting stands in exactly one place, and every page the panel ever had still opens somewhere right.
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {test} from 'node:test';

import {CATALOG} from '../../control/build/catalog.js';
import {brief, defaultText, History, searchItems, suggestQuery} from '../../control/build/logic.js';
import {deskLayout, dotPlace, namePlace} from '../../control/build/deskMap.js';
import {parseOpen} from '../../control/build/openPage.js';
import {groupsOf, MOST_USED, PAGE_IDS, PARTS, placeOf, searchTools, TOOLS} from '../../control/build/pageMap.js';

const read = f => readFileSync(new URL(`../../${f}`, import.meta.url), 'utf8');

test('every setting has exactly one home: one part, one group, once', () => {
    assert.equal(new Set(CATALOG.map(i => i.id)).size, CATALOG.length);
    const groups = groupsOf(CATALOG);
    assert.equal(new Set(groups.map(g => `${g.menu}/${g.group}`)).size, groups.length, 'a group is split, or two share a name');
    assert.equal(groups.reduce((n, g) => n + g.items.length, 0), CATALOG.length);
    for (const i of CATALOG) assert.ok(PARTS.some(p => p.menu === i.menu), i.id);
});

test('no setting was lost: every key of the Island, the Dock and Niro itself stands in the panel, but for their own bookkeeping', () => {
    const own = new Set(['system-alerts', 'update-shown', 'prefs-page', 'focus-dnd-owned', 'focus-dnd-declined', 'agents-announced', 'app-usage-clear', 'event-calendar', 'clipboard-ignored-apps',
        'check-updates', 'disabled-system-docks', 'legacy-window-opacity', 'shell-surfaces-backup']);
    const shown = new Set(CATALOG.map(i => `${i.source}.${i.key}`));
    for (const [source, file] of [['niro', 'control/org.niro.control.gschema.xml'], ['island', 'shell/island/schemas/org.gnome.shell.extensions.island.gschema.xml'], ['dock', 'shell/dock/schemas/org.gnome.shell.extensions.dock.gschema.xml']]) {
        const keys = [...read(file).matchAll(/<key name="([^"]+)"[\s\S]*?<\/key>/g)].filter(m => !own.has(m[1]) && !/<summary>\s*(Internal|Deprecated)/.test(m[0])).map(m => m[1].replace(/^focus-app-\d+$/, 'focus-app'));
        assert.ok(keys.length > 20, source);
        assert.deepEqual(keys.filter(k => !shown.has(`${source}.${k}`)), [], source);
    }
});

test('each part shows four settings first, with short names of their own', () => {
    for (const {menu} of PARTS) {
        const first = groupsOf(CATALOG).find(g => g.menu === menu);
        assert.equal(first.group, MOST_USED);
        assert.equal(first.items.length, 4, menu);
        const names = first.items.map(i => i.label ?? i.title);
        assert.equal(new Set(names).size, 4);
        for (const n of names) assert.ok(n.length <= 28, n);
    }
});

test('the sixteen pages of before open where their content is now', () => {
    const now = {home: {part: 'Dock'}, look: {part: 'Look'}, island: {part: 'Island'}, dock: {part: 'Dock'}, windows: {part: 'Windows'}, search: {part: 'Search'},
        ...Object.fromEntries(['studio', 'tiling', 'flow', 'profiles', 'notifications', 'backup', 'permissions', 'connectivity', 'about', 'compat'].map(t => [t, {tool: t}]))};
    assert.equal(Object.keys(now).length, 16);
    for (const [old, want] of Object.entries(now)) {
        assert.deepEqual(placeOf(old), want, old);
        assert.deepEqual(parseOpen(JSON.stringify({page: old}), PAGE_IDS), {page: old, query: ''});
    }
    assert.equal(placeOf('nothing'), null);
    for (const id of PAGE_IDS) assert.ok(placeOf(id), id);
});

test('a tool with a group stands in one the part has', () => {
    for (const t of TOOLS.filter(t => t.group)) assert.ok(CATALOG.some(i => i.menu === t.menu && i.group === t.group), `${t.id} in ${t.group}`);
});

test('the links of Search: every page it may ask for is one the panel has, and every menu of its index has a page', () => {
    const pages = JSON.parse(/export const PAGES = (\[[^\]]*\])/.exec(read('shell/search/actions.ts'))[1].replaceAll("'", '"'));
    for (const p of pages) assert.ok(placeOf(p), p);
    const of = Object.fromEntries([.../const PAGE_OF[^=]*= \{([^}]*)\}/.exec(read('shell/search/extension.ts'))[1].matchAll(/(\w+): '(\w+)'/g)].map(m => [m[1], m[2]]));
    for (const i of CATALOG) assert.equal(placeOf(of[i.menu])?.part, i.menu, i.menu);
    for (const p of Object.values(of)) assert.ok(pages.includes(p), `settings.open refuses ${p}`);
});

test('a link to a setting by the title it had still finds it, first', () => {
    const renamed = CATALOG.filter(i => i.was);
    assert.ok(renamed.length >= 10);
    for (const i of renamed) {
        const found = searchItems(CATALOG, i.was);
        assert.ok(found[0].id === i.id || (found[0].label === i.was && found.includes(i)), i.was);   // first, unless another carries that very name now
    }
    for (const i of CATALOG) assert.ok(searchItems(CATALOG, i.title).some(f => f.id === i.id), i.title);
});

test('the names of the pages of before are found by the search', () => {
    for (const [word, id] of [['Appearance Studio', 'studio'], ['Compatibility', 'compat'], ['Notifications', 'notifications'], ['Tiling', 'tiling'], ['Niro Flow', 'flow'], ['Profiles', 'profiles'],
        ['Backup', 'backup'], ['Permissions', 'permissions'], ['Connectivity', 'connectivity'], ['About', 'about']])
        assert.ok(searchTools(word).some(t => t.id === id), word);
    assert.deepEqual(searchTools(''), []);
});

test('a typing error is put right; a word that is nothing like a setting is not', () => {
    assert.equal(suggestQuery(CATALOG, 'conrer'), 'corner');
    assert.equal(suggestQuery(CATALOG, 'corner'), null);
    assert.equal(suggestQuery(CATALOG, 'zzzzqqq'), null);
});

test('a word only the long text has finds the setting, but adds nothing to a search that has results', () => {
    assert.ok(searchItems(CATALOG, 'whatsapp').some(i => i.id === 'island.call-activity'));
    const plain = searchItems(CATALOG, 'corner');
    assert.ok(plain.every(i => `${i.title} ${i.label ?? ''} ${i.was ?? ''} ${i.help} ${i.group} ${i.key} ${(i.options ?? []).map(o => o.label)}`.toLowerCase().includes('corner')));
});

test('a help text is cut where it can stop, and a default is said as the row says a value', () => {
    assert.equal(brief('Short.'), 'Short');
    const say = id => defaultText(CATALOG.find(i => i.id === id));
    assert.equal(say('dock.icon-size'), '40 px');
    assert.equal(say('dock.dock-position'), 'Bottom');
    assert.equal(say('island.game-mode'), 'Off');
    assert.equal(say('island.open-on'), 'Point at it');
    assert.equal(say('niro.ha-url'), 'empty');
});

test('on the desk every part has a place of its own, whatever the dock, the window and the size are', () => {
    const inside = (s, w, h) => s.x >= 0 && s.y >= 0 && s.x + s.w <= w + 0.01 && s.y + s.h <= h + 0.01;
    const apart = (a, b) => a.x + a.w <= b.x || b.x + b.w <= a.x || a.y + a.h <= b.y || b.y + b.h <= a.y;
    for (const [w, h] of [[588, 184], [588, 153], [728, 189], [560, 146]])
        for (const position of [0, 1, 2, 3])
            for (const iconSize of [16, 40, 128])
                for (const extra of [{}, {bar: true}, {pill: true}, {tiled: true, gap: 40}, {radius: 40}]) {
                    const at = JSON.stringify({w, h, position, iconSize, ...extra}), {spots, windows} = deskLayout(w, h, {position, iconSize, ...extra});
                    for (const [name, s] of Object.entries(spots)) {
                        assert.ok(s.w > 0 && s.h > 0 && inside(s, w, h), `${name} ${at}`);
                        const p = namePlace(name, spots, w, h, 70, 24);
                        assert.ok(inside({...p, w: 70, h: 24}, w, h), `name of ${name} ${at}`);
                    }
                    const dot = dotPlace('Look', spots), look = {...namePlace('Look', spots, w, h, 70, 24), w: 70, h: 24};
                    assert.ok(apart({x: dot.x - 12, y: dot.y - 12, w: 24, h: 24}, spots.Dock) && apart(look, spots.Dock), `Look over the dock ${at}`);
                    assert.ok(apart(spots.Island, spots.Dock) && apart(spots.Island, spots.Windows) && apart(spots.Dock, spots.Windows), at);
                    for (const s of windows) assert.ok(s.w > 0 && s.x >= spots.Windows.x - 0.01, at);
                    // symmetric: what is in the middle has the same room left and right
                    for (const s of [spots.Island, spots.Windows, spots.Search]) assert.ok(Math.abs(2 * s.x + s.w - w) < 0.01, at);
                }
});

test('undo: one entry for a slider dragged, one for several at once, and what it puts back', () => {
    const cell = (v, d) => ({v, read() { return this.v; }, write(x) { this.v = x; }, reset() { this.v = d; }, isDefault() { return this.v === d; }});
    const h = new History(), size = cell(40, 40), on = cell(true, false);
    for (const [v, at] of [[41, 0], [45, 100], [50, 200]]) h.record(size, 'Icon size', () => size.write(v), at);
    assert.equal(h.entries.length, 1);
    h.record(size, 'Icon size', () => size.write(60), 5000);
    h.record(on, 'Hide', () => on.write(false), 5001);
    h.record(on, 'Hide', () => on.write(true), 5002);
    assert.equal(h.entries.length, 4, 'a switch flipped twice is two');
    h.undo(); h.undo();
    assert.equal(on.v, true);
    h.undo(); assert.equal(size.v, 50);
    h.undo(); assert.equal(size.v, 40);
    assert.equal(h.entries.length, 0);
    h.together('Everything', () => { h.record(size, 'a', () => size.write(70)); h.record(on, 'b', () => on.write(false)); });
    assert.equal(h.entries.length, 1);
    h.undo();
    assert.deepEqual([size.v, on.v], [40, true]);
    h.record(size, 'nothing', () => size.write(40));
    assert.equal(h.entries.length, 0, 'a write that changes nothing is no step');
});
