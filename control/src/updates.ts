// @ts-nocheck: GTK / libadwaita are untyped here
// Updates, on the About page: whether a newer Niro Control is out (as island-daemon last found, in its updates.json), the button that installs
// it, and the switches for asking and for installing by itself. Where the package repository is missing, how to add it.
import Adw from 'gi://Adw?version=1';
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import Gtk from 'gi://Gtk?version=4.0';

import {canUpdate, installedVersion, isNewer, REPO_FILE, repoSigned, succeeds, update} from './shared/update.js';

const HELP = 'https://github.com/nerufuyo/niro-control#updating';
const RELEASES = 'https://github.com/nerufuyo/niro-control/releases/latest';
const REPO_URL = 'https://nerufuyo.github.io/niro-control/niro-control.repo';
const ADD_REPO = `sudo curl -o ${REPO_FILE} ${REPO_URL} && sudo dnf install niro-control`;
/** Turns the daily update on or off (a systemd timer; polkit action org.niro.control.auto-update). Only the rpm has it. */
const AUTO_SWITCH = '/usr/libexec/niro-control/auto-update-switch';

function when(ms) {
    const then = GLib.DateTime.new_from_unix_local(Math.floor(ms / 1000)), now = GLib.DateTime.new_now_local();
    const days = now.get_day_of_year() - then.get_day_of_year() + 365 * (now.get_year() - then.get_year());
    return days <= 0 ? 'today' : days === 1 ? 'yesterday' : then.format('%-d %b');
}

/** `stale`: the parts installed but not loaded yet. {widget, waiting(): the version there is to install or '', install(), subscribe(fn), monitor} */
export function updates(model, ctx, stale = []) {
    const settings = model.stores.by.island, file = Gio.File.new_for_path(`${GLib.get_user_data_dir()}/island/updates.json`);
    const fedora = GLib.file_test('/etc/redhat-release', GLib.FileTest.EXISTS), watchers = [];
    const group = new Adw.PreferencesGroup({title: 'Updates'});
    const status = new Adw.ActionRow({use_markup: false});   // (its words come from GitHub too)
    group.add(status);
    const button = (label, act, css = []) => {
        const b = new Gtk.Button({label, valign: Gtk.Align.CENTER, css_classes: css, visible: false});
        b.connect('clicked', act);
        status.add_suffix(b);
        return b;
    };
    const open = uri => new Gtk.UriLauncher({uri}).launch(ctx.window, null, null);
    let installed = stale.length ? installedVersion() : '', busy = false, looking = false, problem = '';

    const checked = () => { try { return JSON.parse(new TextDecoder().decode(file.load_contents(null)[1])); } catch { return null; } };
    const waiting = () => {
        const latest = checked()?.latest, mine = installedVersion();
        return !installed && !busy && mine && latest && settings?.get_boolean('check-updates') && isNewer(latest, mine) ? latest : '';
    };
    const install = async () => {
        if (busy) return;
        if (!canUpdate()) { ctx.go('about'); return; }
        busy = true; problem = ''; sync();
        const got = await update();
        busy = false;
        if (got) installed = got;
        else if (got === false) problem = 'Not now: a system update waits for the next restart, and this would cancel it. Restart first';
        else problem = got === null ? 'It was not updated: cancelled, not allowed, or the repository could not be reached' : 'The repository does not have it yet. Try again in a while';
        sync();
        ctx.toast(got ? `Niro Control ${got} is installed` : problem, got ? () => ctx.logout() : undefined, 'Log out');
    };
    const look = () => {
        looking = true; sync();
        Gio.DBus.session.call('org.niro.island.Daemon', '/org/niro/island/Daemon', 'org.niro.island.Updates1', 'Check', null, null, Gio.DBusCallFlags.NO_AUTO_START, 3000, null,
            (bus, result) => { try { bus.call_finish(result); } catch { /* not running: nothing to look with */ } });
        // the file changes when the look is done; the button comes back by itself if nothing did
        GLib.timeout_add_seconds(GLib.PRIORITY_DEFAULT, 8, () => { looking = false; sync(); return GLib.SOURCE_REMOVE; });
    };
    const how = button('How', () => open(HELP), ['flat']), download = button('Download', () => open(RELEASES));
    const copy = button('Copy command', () => { ctx.window.get_clipboard().set(ADD_REPO); ctx.toast('Copied: paste it in a terminal'); });
    const now = button('Check now', look), go = button('Update now', install, ['suggested-action']), leave = button('Log out', () => ctx.logout(), ['suggested-action']);

    const show = (title, subtitle, ...buttons) => {
        status.set_title(title); status.set_subtitle(subtitle);
        for (const b of [how, download, copy, now, go, leave]) b.set_visible(buttons.includes(b));
    };
    const sync = () => {
        const last = checked(), latest = busy ? last?.latest : waiting();
        go.set_label(busy ? 'Updating…' : 'Update now'); go.set_sensitive(!busy);
        now.set_label(looking ? 'Checking…' : 'Check now'); now.set_sensitive(!looking);
        if (installed) show(`Niro Control ${installed} is installed`, 'Log out and back in to finish', leave);
        else if (!installedVersion()) show('This is a development build', 'It is updated where it was built');
        else if (!settings?.get_boolean('check-updates')) show('Not looking for new versions', 'Turn it on below to hear when one is out');
        else if (latest && canUpdate()) show(`Niro Control ${latest} is out`, problem || 'It asks for your password, and finishes at your next login', go);
        else if (latest && fedora) show(`Niro Control ${latest} is out`, repoSigned() === false ? 'Your copy of the repository file is from before the packages were signed: fetch it again' : 'Add the package repository once, and it updates from here', how, copy);
        else if (latest) show(`Niro Control ${latest} is out`, 'Download its package and open it, then log out and back in', how, download);
        else if (last?.at_ms && last.latest) show('You are up to date', `Checked ${when(last.at_ms)}`, now);
        else show('Not checked yet', 'It asks GitHub every six hours', now);   // (a look that failed stamps the time too, with no version)
        watchers.forEach(fn => fn());
    };

    if (settings) {
        const check = new Adw.SwitchRow({title: 'Look for new versions', subtitle: 'Asks GitHub every six hours; nothing else is sent'});
        settings.bind('check-updates', check, 'active', Gio.SettingsBindFlags.DEFAULT);
        settings.connect('changed::check-updates', sync);
        group.add(check);
    }
    if (GLib.file_test(AUTO_SWITCH, GLib.FileTest.EXISTS)) {
        const note = 'Once a day, only packages signed by the project. A new version loads at your next login', ready = repoSigned() === true;
        const auto = new Adw.SwitchRow({title: 'Install updates by itself', subtitle: ready ? note : 'Needs the package repository first', sensitive: ready});
        // set from the timer's own state, never from a setting: only systemd knows whether it runs
        let setting = true;
        const read = async () => { setting = true; auto.set_active(await succeeds(['systemctl', 'is-enabled', '--quiet', 'niro-control-update.timer'])); setting = false; };
        auto.connect('notify::active', async () => {
            if (setting) return;
            setting = true; auto.set_sensitive(false);
            const done = await succeeds(['pkexec', AUTO_SWITCH, auto.get_active() ? 'on' : 'off']);
            await read();
            auto.set_sensitive(true); auto.set_subtitle(done ? note : 'It was not changed (cancelled, or not allowed)');
        });
        read();
        group.add(auto);
    }
    const monitor = file.monitor_file(Gio.FileMonitorFlags.NONE, null);
    monitor.connect('changed', () => { looking = false; sync(); });
    sync();
    return {widget: group, waiting, install, monitor, subscribe: fn => watchers.push(fn)};
}
