// @ts-nocheck: GLib / Gio are untyped here
// Connections' backend: Wi-Fi and the VPNs through NetworkManager's `nmcli`, Bluetooth through BlueZ. It reads what is on now and switches it.
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';

import {parseVpns, parseWifi} from './connectivityLogic.js';

Gio._promisify(Gio.DBusConnection.prototype, 'call', 'call_finish');
Gio._promisify(Gio.Subprocess.prototype, 'communicate_utf8_async', 'communicate_utf8_finish');

const ADAPTER = 'org.bluez.Adapter1';

async function nmcli(...args) {
    const launcher = new Gio.SubprocessLauncher({flags: Gio.SubprocessFlags.STDOUT_PIPE | Gio.SubprocessFlags.STDERR_PIPE});
    launcher.setenv('LC_ALL', 'C.UTF-8', true);   // (its words are translated, and "yes" is read here)
    const process = launcher.spawnv(['nmcli', ...args]);
    const [out, err] = await process.communicate_utf8_async(null, null);
    if (!process.get_successful()) throw new Error(err.trim().replace(/^Error: /, '') || 'NetworkManager refused');
    return out;
}

const call = async (bus, name, path, iface, method, params) => (await bus.call(name, path, iface, method, params, null, Gio.DBusCallFlags.NO_AUTO_START, 5000, null)).recursiveUnpack();
const setProperty = (bus, name, path, iface, key, value) => call(bus, name, path, 'org.freedesktop.DBus.Properties', 'Set', new GLib.Variant('(ssv)', [iface, key, new GLib.Variant('b', value)]));

export class SystemConnections {
    /** The adapters BlueZ knows: [[path, powered]]. */
    async _adapters() {
        const [objects] = await call(Gio.DBus.system, 'org.bluez', '/', 'org.freedesktop.DBus.ObjectManager', 'GetManagedObjects', null);
        return Object.entries(objects).filter(([, o]) => o[ADAPTER]).map(([path, o]) => [path, o[ADAPTER].Powered]);
    }

    async read() {
        const adapters = await this._adapters().catch(() => []);
        const bluetooth = {id: 'bluetooth', title: 'Bluetooth', icon: 'bluetooth-active-symbolic', on: adapters.some(([, on]) => on), reason: adapters.length ? null : 'This computer has no Bluetooth adapter'};
        const [wifi, vpns] = await Promise.all([nmcli('-t', '-f', 'WIFI-HW,WIFI', 'radio').catch(() => ''), nmcli('-t', '-f', 'UUID,TYPE,ACTIVE,NAME', 'connection', 'show').catch(() => '')]);
        return [parseWifi(wifi), bluetooth, ...parseVpns(vpns)];
    }

    async set(id, on) {
        if (id === 'wifi') return nmcli('radio', 'wifi', on ? 'on' : 'off');
        if (id !== 'bluetooth') return nmcli('connection', on ? 'up' : 'down', 'uuid', id.slice('vpn:'.length));
        // airplane mode blocks the radio: BlueZ refuses to power it until that is lifted
        if (on) await setProperty(Gio.DBus.session, 'org.gnome.SettingsDaemon.Rfkill', '/org/gnome/SettingsDaemon/Rfkill', 'org.gnome.SettingsDaemon.Rfkill', 'BluetoothAirplaneMode', false).catch(() => {});
        for (const [path] of await this._adapters()) await setProperty(Gio.DBus.system, 'org.bluez', path, ADAPTER, 'Powered', on);
    }
}
