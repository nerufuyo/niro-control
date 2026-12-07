import assert from 'node:assert/strict';
import {test} from 'node:test';

import {isGameId, parseNvidia, shouldWarn, HOT_REPEAT_MS} from '../../shell/island/build/src/gameRules.js';

test('games: Steam/Proton, Gamescope, Lutris, Heroic and .exe windows; ordinary apps are not', () => {
    for (const id of ['steam_app_730', 'steam_app_730.desktop', 'gamescope', 'net.lutris.Lutris', 'com.heroicgameslauncher.hgl.game.x', 'game.exe'])
        assert.equal(isGameId(id), true, id);
    for (const id of ['steam', 'firefox.desktop', 'org.gnome.Nautilus', '', null, undefined])
        assert.equal(isGameId(id), false, String(id));
});

test('hot: says the hottest at 90 C or more, then not again for five minutes', () => {
    assert.equal(shouldWarn([70, NaN], 0, null), null);
    assert.equal(shouldWarn([70, 91.4], 0, null), 91);
    assert.equal(shouldWarn([95], 1000, 0), null);
    assert.equal(shouldWarn([95], HOT_REPEAT_MS, 0), 95);
    assert.equal(shouldWarn([NaN], 0, null), null);
});

test('nvidia-smi: "12, 45" is 12% busy at 45 C; anything else is no reading', () => {
    assert.deepEqual(parseNvidia('12, 45\n'), {busy: 0.12, temp: 45});
    assert.equal(parseNvidia(''), null);
    assert.equal(parseNvidia('[N/A], 45'), null);
});
