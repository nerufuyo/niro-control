// @ts-nocheck: GTK / libadwaita are untyped here
// Backup: the backups Niro keeps (`history`, the list the Profiles page makes), and the settings to and from a file. A press does it, and Undo
// takes an import back. The page draws the state of backupLogic's controller (loading, empty, ready, error, and while a call is out: exporting,
// applying; then success or rollback). The backend and the
// file pickers are injected, so tests pass fakes. Secrets are never exported (the page says what is left out).
import Adw from 'gi://Adw?version=1';
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import Gtk from 'gi://Gtk?version=4.0';

import {GioFiles, realEnv, appVersion} from './backupBackend.js';
import {createBackupFlow, shortValue, SOURCES} from './backupLogic.js';

const esc = s => GLib.markup_escape_text(String(s ?? ''), -1);
const STATUS = {
    loading: ['content-loading-symbolic', 'Looking at the settings', 'Finding which Niro settings are installed.'],
    empty: ['dialog-information-symbolic', 'Nothing to back up', 'No Niro settings schema is installed on this system.'],
    error: ['dialog-error-symbolic', 'The settings could not be read', ''],
};
const MAX_SHOWN = 200;

/** The file pickers (GTK's own dialogs). Each resolves a path, or null when cancelled. */
export function gtkDialogs(ctx) {
    const filters = () => { const f = new Gtk.FileFilter({name: 'Niro settings backup (JSON)'}); f.add_pattern('*.json'); const l = new Gio.ListStore({item_type: Gtk.FileFilter}); l.append(f); return l; };
    return {
        async save(name) {
            try { return (await new Gtk.FileDialog({title: 'Export Niro settings', initial_name: name, filters: filters()}).save(ctx.window, null))?.get_path() ?? null; } catch (_e) { return null; }
        },
        async open() {
            try { return (await new Gtk.FileDialog({title: 'Choose a Niro settings backup', filters: filters()}).open(ctx.window, null))?.get_path() ?? null; } catch (_e) { return null; }
        },
    };
}
Gio._promisify(Gtk.FileDialog.prototype, 'save', 'save_finish');
Gio._promisify(Gtk.FileDialog.prototype, 'open', 'open_finish');

/** `env` and `files` default to the real settings and files; `dialogs` to GTK's pickers. */
export function backupPage(model, ctx, env = realEnv(appVersion()), files = new GioFiles(), dialogs = gtkDialogs(ctx), history = null) {
    // shortcut: this backup holds the settings the panel lists, not those only an extension keeps (Tile's window rules, the dock's own CSS):
    // Undo puts those back too, but only while this window is open. Keep an export beside it when somebody needs them later.
    const flow = createBackupFlow(env, files, file => model.engine.backup(`Before importing ${file}`));
    const S = flow.state;
    let disposed = false, loaded = false;
    let takeBack = null;   // of the last import: the toast's Undo, the page's and the header's are one

    const stack = new Gtk.Stack({vexpand: true, hexpand: true, transition_type: Gtk.StackTransitionType.CROSSFADE});
    const statusSpinner = new Gtk.Spinner({spinning: true, width_request: 32, height_request: 32, halign: Gtk.Align.CENTER});
    const retry = new Gtk.Button({label: 'Try again', halign: Gtk.Align.CENTER, css_classes: ['suggested-action', 'pill']}); retry.set_name('backup-retry');
    const statusBox = new Gtk.Box({orientation: Gtk.Orientation.VERTICAL, spacing: 12, halign: Gtk.Align.CENTER});
    statusBox.append(statusSpinner); statusBox.append(retry);
    const status = new Adw.StatusPage({vexpand: true, child: statusBox}); status.set_name('backup-status');
    retry.connect('clicked', () => flow.refresh());
    stack.add_named(status, 'status');

    const body = new Gtk.Box({orientation: Gtk.Orientation.VERTICAL, spacing: 18, margin_top: 4, margin_bottom: 16, margin_start: 16, margin_end: 16});
    stack.add_named(new Gtk.ScrolledWindow({hscrollbar_policy: Gtk.PolicyType.NEVER, vexpand: true, child: new Adw.Clamp({child: body, maximum_size: 760, tightening_threshold: 760})}), 'main');

    const button = (label, fn, css = [], name = null) => {
        const b = new Gtk.Button({label, valign: Gtk.Align.CENTER, css_classes: css}); if (name) b.set_name(name);
        b.connect('clicked', fn); return b;
    };
    const group = (title, description = '') => { const g = new Adw.PreferencesGroup({title: esc(title), description: esc(description)}); body.append(g); return g; };
    const textRow = (title, subtitle = '', name = null, css = ['property']) => {
        const r = new Adw.ActionRow({title: esc(title), subtitle: esc(subtitle), title_lines: 0, subtitle_lines: 0, css_classes: css}); if (name) r.set_name(name); return r;
    };
    const busy = () => S.busy !== null;
    const stamp = () => { const d = new Date(); const p = n => String(n).padStart(2, '0'); return `${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}`; };

    async function doExport() { const path = await dialogs.save(`niro-settings-${stamp()}.json`); if (path) await flow.exportTo(path); }
    async function doChoose() { const path = await dialogs.open(); if (path) await flow.importFrom(path); }

    function render() {
        if (disposed) return;
        if (S.view !== 'ready') {
            const [icon, title, text] = STATUS[S.view];
            status.set_icon_name(icon); status.set_title(title); status.set_description(esc(S.message || text));
            statusSpinner.set_visible(S.view === 'loading'); statusSpinner.set_spinning(S.view === 'loading');
            retry.set_visible(S.view !== 'loading');
            stack.set_visible_child_name('status');
            return;
        }
        for (let c = body.get_first_child(); c; c = body.get_first_child()) body.remove(c);

        if (S.status && S.status.kind !== 'success') {   // (what worked is told by a toast)
            const banner = new Adw.Banner({title: esc(S.status.text), button_label: 'Dismiss', revealed: true}); banner.set_name(`backup-${S.status.kind}`);
            banner.connect('button-clicked', () => flow.dismiss());
            body.append(banner);
        }
        if (history) body.append(history);

        const file = group('File', 'To keep somewhere else, or for another computer');
        const row = (title, subtitle, b) => { const r = textRow(title, subtitle, null, []); b.set_sensitive(!busy()); r.add_suffix(b); r.set_activatable_widget(b); file.add(r); };
        row('Save all settings to a file', `${S.groups.map(g => g[1]).join(', ')}. Never keys or passwords`, button('Export…', () => doExport(), [], 'backup-export'));
        row('Put the settings of a file to use', 'Undo takes it back', button('Import…', () => doChoose(), [], 'backup-choose'));
        if (S.lastExport?.excluded.length) file.add(textRow('Left out of the last export', S.lastExport.excluded.join(', '), 'backup-last-excluded'));

        const plan = S.plan ?? S.applied;
        if (plan) {
            const left = plan.skipped.length ? `Left out, not on this computer or never taken from a file: ${plan.skipped.map(k => SOURCES.find(x => x[0] === k)?.[1] ?? k).join(', ')}` : '';
            const pv = group(plan.ok ? `Changed by ${plan.file}` : `Not used: ${plan.file}`, left); pv.set_name('backup-plan');
            if (plan.ok && plan.changes.length) { const ub = button('Undo', () => takeBack(), [], 'backup-undo'); ub.set_sensitive(!busy()); pv.set_header_suffix(ub); }
            for (const p of plan.problems.slice(0, MAX_SHOWN)) pv.add(textRow(p, '', 'backup-problem', ['error']));
            if (plan.ok && !plan.changes.length) pv.add(textRow('Nothing to change', 'Every setting in the file already has this value', 'backup-nochange'));
            for (const c of plan.changes.slice(0, MAX_SHOWN)) pv.add(textRow(c.id, `${shortValue(c.before)}  →  ${shortValue(c.after)}`, `backup-change:${c.id}`));
            if (plan.changes.length > MAX_SHOWN) pv.add(textRow(`and ${plan.changes.length - MAX_SHOWN} more`, '', 'backup-more'));
        }

        if (S.busy) {
            const box = new Gtk.Box({spacing: 8, halign: Gtk.Align.CENTER}); box.set_name('backup-applying');
            box.append(new Gtk.Spinner({spinning: true}));
            box.append(new Gtk.Label({label: S.busy === 'applying' ? 'Setting and checking each one…' : 'Exporting…'}));
            body.append(box);
        }
        stack.set_visible_child_name('main');
    }

    const unsubscribe = flow.subscribe(() => {
        if (S.status?.kind === 'success') {
            const {text, plan} = S.status;
            S.status = null;
            if (plan) takeBack = ctx.undoable(`Settings from ${plan.file}`, () => flow.undo(plan));
            ctx.toast(text, plan && takeBack, 'Undo');
        }
        render();
    });
    const ensure = () => { if (loaded) return Promise.resolve(); loaded = true; render(); return flow.refresh(); };
    const holder = new Gtk.Box({vexpand: true}); holder.append(stack);
    holder.connect('map', () => { if (!loaded) ensure(); });
    const dispose = () => { disposed = true; unsubscribe(); };
    render();
    return {widget: holder, ensure, flow, dispose, stack, doExport, doChoose};
}
