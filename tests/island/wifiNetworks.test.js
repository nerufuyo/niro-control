// A wrong Wi-Fi password must delete the connection that try made, and nothing else. The real class against a stand-in nmcli.
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {test} from 'node:test';
import {batteryState, nmcliFields, orderedProfiles, parseWifiList, wifiFailure} from '../../shell/island/build/src/powerRules.js';

const js = readFileSync(new URL('../../shell/island/src/systemControls.ts', import.meta.url), 'utf8')
    .replace(/^import[\s\S]*?;$/gm, '').replace(/^export /gm, '');

/** `saved` is what nmcli knows ({name, uuid, type, ssid}); a join with a password always fails, leaving its connection behind. */
async function networks(saved) {
    const escape = text => text.replace(/[\\:]/g, '\\$&');
    const nmcli = argv => {
        const has = (...words) => words.every(word => argv.includes(word));
        if (has('DEVICE,TYPE'))
            return 'wlan0:wifi\n';
        if (has('radio'))
            return 'enabled\n';
        if (has('NAME,UUID,TYPE'))
            return saved.map(c => `${escape(c.name)}:${c.uuid}:${c.type}\n`).join('');
        if (has('802-11-wireless.ssid'))
            return `${escape(saved.find(c => c.uuid === argv.at(-1)).ssid)}\n`;
        if (has('delete')) {
            const [by, what] = argv.slice(-2);
            saved = saved.filter(c => c[by === 'uuid' ? 'uuid' : 'name'] !== what);
        }
        if (has('connect')) {
            const ssid = argv[argv.indexOf('connect') + 1];
            saved.push({name: saved.some(c => c.name === ssid) ? `${ssid} 1` : ssid, uuid: 'new', type: '802-11-wireless', ssid});
            return null;
        }
        return '';
    };
    const Signals = {EventEmitter: class { emit() {} disconnectAll() {} }};
    const WifiNetworks = new Function('Signals', 'nmcliFields', 'parseWifiList', 'wifiFailure', 'batteryState', 'orderedProfiles', 'Gio', 'GLib', 'GObject',
        `${js}\nreturn WifiNetworks;`)(Signals, nmcliFields, parseWifiList, wifiFailure, batteryState, orderedProfiles, {}, {}, {});
    class Fake extends WifiNetworks {
        async _exec(argv) {
            const out = nmcli(argv);
            return {ok: out !== null, out: out ?? '', err: out === null ? 'Error: Secrets were required, but not provided.' : ''};
        }
    }
    const wifi = new Fake();
    await wifi.refresh();
    return {wifi, left: () => saved.map(c => c.uuid)};
}

test('a wrong password deletes only the connection it made, not a VPN with the network\'s name', async () => {
    const {wifi, left} = await networks([{name: 'Office', uuid: 'vpn', type: 'vpn', ssid: ''}]);
    assert.equal(await wifi.join({ssid: 'Office', secure: true}, 'wrong'), 'failed');
    assert.equal(wifi.error.wrongPassword, true);
    assert.deepEqual(left(), ['vpn']);
});

test('a saved network with a colon in its name is known, and a wrong password leaves it saved', async () => {
    const {wifi, left} = await networks([{name: 'Home: 5G', uuid: 'home', type: '802-11-wireless', ssid: 'Home: 5G'}]);
    assert.equal(wifi.known.get('Home: 5G'), 'home');
    await wifi.join({ssid: 'Home: 5G', secure: true}, 'wrong');
    await wifi.join({ssid: 'Cafe', secure: true}, 'wrong');
    assert.deepEqual(left(), ['home']);
    await wifi.forget('Home: 5G');
    assert.deepEqual(left(), []);
});
