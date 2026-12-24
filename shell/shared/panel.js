// Opens the control panel on a page, from GNOME Shell (the Island and Search).
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';

const call = (name, path, iface, method, args, flags) => new Promise(resolve => {
    Gio.DBus.session.call(name, path, iface, method, args, null, flags, 2000, null, (bus, result) => {
        try { resolve(bus.call_finish(result).deepUnpack()); } catch { resolve(null); }
    });
});

/** Shows `page` (a name of control/src/pageMap.ts), with `query` typed in the search. A panel that is open is asked to go there; only when none
 * is, one is started (a second process would just raise the first). False when the panel is not installed or could not be started. */
export async function openPanel(page, query = '') {
    const [open] = await call('org.freedesktop.DBus', '/org/freedesktop/DBus', 'org.freedesktop.DBus', 'NameHasOwner',
        new GLib.Variant('(s)', ['org.niro.Control']), Gio.DBusCallFlags.NONE) ?? [false];
    if (open && await call('org.niro.Control', '/org/niro/Control', 'org.freedesktop.Application', 'ActivateAction',
        new GLib.Variant('(sava{sv})', ['open-page', [new GLib.Variant('s', JSON.stringify({page, query}))], {}]), Gio.DBusCallFlags.NO_AUTO_START))
        return true;
    try {
        const launcher = new Gio.SubprocessLauncher({flags: Gio.SubprocessFlags.NONE});
        launcher.setenv('NIRO_PAGE', page, true);
        if (query)
            launcher.setenv('NIRO_SEARCH', query, true);
        launcher.spawnv(['niro-control']);
        return true;
    } catch (e) {
        console.warn(`Niro: could not open the control panel: ${e.message}`);
        return false;
    }
}
