// A stand-in for a full disk: from here on no file of this process grows past `bytes` ('unlimited' ends it). The signal that comes with it
// must be ignored (run.sh does), or it ends the test.
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';

export const full = bytes => {
    const [, , , status] = GLib.spawn_sync(null, ['prlimit', '--pid', String(new Gio.Credentials().get_unix_pid()), `--fsize=${bytes}:`], null, GLib.SpawnFlags.SEARCH_PATH, null);
    if (status !== 0) throw new Error('prlimit (util-linux) could not set the limit');
};
