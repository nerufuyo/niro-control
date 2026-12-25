// Updating Niro Control: what is newer, whether this computer can install it, and the one script that does. Used by the control panel and by the
// Island's notice. Nothing is downloaded here: the package manager installs the signed package, and polkit asks the user first.
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';

/** `dnf upgrade niro-control` and nothing else, as root (polkit action org.niro.control.update-now). */
export const UPDATE_SCRIPT = '/usr/libexec/niro-control/auto-update';
export const REPO_FILE = '/etc/yum.repos.d/niro-control.repo';
const VERSION_FILE = '/usr/share/niro-control/VERSION';

const text = path => {
    try { return new TextDecoder().decode(GLib.file_get_contents(path)[1]); } catch { return null; }
};

/** Whether version `a` ("1.3.0") is newer than `b`, number by number (as island-daemon's updates.rs). */
export function isNewer(a, b) {
    const [x, y] = [a, b].map(v => v.split('.').map(part => parseInt(part, 10) || 0));
    for (let i = 0; i < Math.max(x.length, y.length); i++) {
        if ((x[i] ?? 0) !== (y[i] ?? 0))
            return (x[i] ?? 0) > (y[i] ?? 0);
    }
    return false;
}

/** The version of the package that is installed; '' when Niro runs from anywhere else. */
export const installedVersion = () => text(VERSION_FILE)?.trim() ?? '';

/** Whether dnf checks the packages' signatures (false: the repository was added before they were signed); null without the repository. */
export function repoSigned() {
    const repo = text(REPO_FILE);
    return repo === null ? null : /^\s*gpgcheck\s*=\s*1\s*$/m.test(repo);
}

export const canUpdate = () => repoSigned() === true && GLib.file_test(UPDATE_SCRIPT, GLib.FileTest.EXISTS);

/** Runs `argv`: its exit status, -1 when it could not run or was killed. Never throws. */
const exitStatus = argv => new Promise(resolve => {
    try {
        const process = Gio.Subprocess.new(argv, Gio.SubprocessFlags.STDOUT_SILENCE | Gio.SubprocessFlags.STDERR_SILENCE);
        process.wait_async(null, (_process, result) => {
            try {
                process.wait_finish(result);
                resolve(process.get_if_exited() ? process.get_exit_status() : -1);
            } catch {
                resolve(-1);
            }
        });
    } catch {
        resolve(-1);
    }
});

/** Runs `argv`; whether it exited well. Never throws. */
export const succeeds = async argv => await exitStatus(argv) === 0;

/** Installs the newer package: its version, '' when the repository has none yet, null when it was cancelled, refused or failed, false when
 * a system update waits for the next restart (the script's 75), which this one would cancel. */
export async function update() {
    const before = installedVersion();
    const status = await exitStatus(['pkexec', UPDATE_SCRIPT]);
    if (status !== 0)
        return status === 75 ? false : null;
    const now = installedVersion();
    return isNewer(now, before) ? now : '';
}
