// @ts-nocheck: GTK / libadwaita are untyped here
// The Profiles page: whether the active profile was changed by hand, and a card for each profile: a press applies it (Undo takes it back), its
// menu renames, duplicates, updates, exports and deletes. Also the list of backups, which the Backup page shows.
import Adw from 'gi://Adw?version=1';
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import Gtk from 'gi://Gtk?version=4.0';

import {askFirst} from './components.js';
import {CATALOG} from './catalog.js';
import {describeValue, diff, stalePartsAffected, summarize, validateProfile} from './profileLogic.js';
import type {Change, Summary} from './profileLogic.js';
import {MANUAL} from './profiles.js';
import type {ProfileEngine} from './profiles.js';

const MENUS = ['Look', 'Island', 'Dock', 'Windows', 'Search'];
const when = (iso: string) => GLib.DateTime.new_from_iso8601(iso, null)?.to_local().format('%d %b %Y, %H:%M') ?? iso;
const plural = (n: number, word: string) => `${n} ${word}${n === 1 ? '' : 's'}`;

export function profilesPage(engine: ProfileEngine, ctx) {
    const byId = new Map(CATALOG.map(i => [i.id, i]));
    const root = new Gtk.Box({orientation: Gtk.Orientation.VERTICAL, spacing: 18, margin_top: 4, margin_bottom: 16, margin_start: 16, margin_end: 16});
    const scroller = new Gtk.ScrolledWindow({hscrollbar_policy: Gtk.PolicyType.NEVER, vexpand: true,
        child: new Adw.Clamp({child: root, maximum_size: 760, tightening_threshold: 760})});

    // ---- Dialogs
    const failure = (title: string, message: string) => {
        const d = Adw.AlertDialog.new(title, message);
        d.add_response('ok', 'OK');
        d.present(ctx.window);
    };
    const attempt = (title: string, fn: () => void) => {
        try { fn(); } catch (e) { failure(title, e.message); }
    };

    const changeList = (changes: Change[]) => {
        const list = new Gtk.ListBox({selection_mode: Gtk.SelectionMode.NONE, css_classes: ['boxed-list']});
        for (const c of changes) {
            const item = byId.get(c.id);
            const row = new Adw.ActionRow({title: GLib.markup_escape_text(item?.title ?? c.id, -1), subtitle: GLib.markup_escape_text(`${c.menu} › ${c.group}`, -1)});
            row.add_suffix(new Gtk.Label({label: `${describeValue(item, c.from)}  →  ${describeValue(item, c.to)}`, css_classes: ['numeric'], wrap: false, xalign: 1}));
            list.append(row);
        }
        return new Gtk.ScrolledWindow({child: list, min_content_height: Math.min(300, 56 * changes.length + 4), max_content_height: 320,
            hscrollbar_policy: Gtk.PolicyType.NEVER, propagate_natural_height: true});
    };

    /** Shows what would change: a headline and the areas first, the old and new values on request; `go` runs when the person agrees. */
    const confirm = (title: string, changes: Change[], verb: string, go: () => void, sum?: Summary) => {
        sum ??= summarize(changes, {...engine.capture(), ...Object.fromEntries(changes.map(c => [c.id, c.to]))}, engine.items, ctx.stale ?? []);
        const empty = !changes.length;
        const d = Adw.AlertDialog.new(title, sum.headline);
        if (!empty) {
            const box = new Gtk.Box({orientation: Gtk.Orientation.VERTICAL, spacing: 8});
            box.append(new Gtk.Label({label: sum.categories.map(c => `${c.menu} ${c.count}`).join('   ·   '), xalign: 0, css_classes: ['heading']}));
            const more = new Gtk.Expander({label: 'Show old and new values', child: changeList(changes)});
            more.update_property([Gtk.AccessibleProperty.DESCRIPTION], [sum.headline]);
            box.append(more);
            for (const [text, css] of [...sum.conflicts.map(c => [`Note: ${c}.`, 'warning']), ...(sum.login ? [[sum.login, 'warning']] : []), [sum.undo, 'dim-label']])
                box.append(new Gtk.Label({label: text, wrap: true, xalign: 0, css_classes: ['caption', css]}));
            d.set_extra_child(box);
        }
        d.add_response('cancel', 'Cancel');
        if (!empty) { d.add_response('go', verb); d.set_response_appearance('go', Adw.ResponseAppearance.SUGGESTED); d.set_default_response('go'); }
        d.connect('response', (_d, response) => response === 'go' && go());
        d.present(ctx.window);
    };

    const report = (name: string, result) => {
        if (result.ok) {
            const t = result.changed.length ? `Applied "${name}": ${plural(result.changed.length, 'setting')} changed` : `"${name}" already matches`;
            // the backup made just before is the way back, for the toast's Undo and the header's
            const undo = result.changed.length && result.backup && ctx.undoable(name, () => { const r = engine.restore(result.backup, ''); if (!r.ok) throw new Error(`"${r.failed.title}" could not be written: ${r.failed.error}`); refresh(); });
            ctx.toast(t, undo || undefined, 'Undo');
            const pending = stalePartsAffected(result.changed, ctx.stale ?? [], CATALOG);
            const lines = [...(result.skipped ?? []).map(s => `Left out, not a valid value: ${s}`), ...(result.notes ?? []).map(n => n.text), ...(pending.length ? [`${pending.join(', ')} ${pending.length === 1 ? 'has' : 'have'} an update that loads at your next login: until then these settings are read by the older version.`] : [])];
            if (lines.length) failure('Applied, with notes', lines.join('\n\n'));
        } else {
            failure(`Couldn't apply "${name}"`,
                `"${result.failed.title}" could not be written: ${result.failed.error}.\n` +
                (result.rolledBack ? 'Everything written before it was put back, so nothing changed.' :
                    `Some settings could not be put back: ${result.rollbackErrors.join('; ')}. Restore the backup "Before applying ${name}" in Backup.`));
        }
        refresh();
    };

    /** `run` changes the settings to `target`. One press when there is nothing to warn about: Undo takes it back. */
    const change = (question: string, verb: string, target, run: () => void) => {
        const changes = engine.preview(target);
        const sum = summarize(changes, {...engine.capture(), ...target}, engine.items, ctx.stale ?? []);
        if (!sum.conflicts.length && !sum.login) run(); else confirm(question, changes, verb, run, sum);
    };
    const apply = profile => change(`Apply "${profile.name}"?`, 'Apply', engine.settingsOf(profile), () => attempt('Apply failed', () => report(profile.name, engine.apply(profile.id))));

    const ask = (title: string, body: string, initial: string, verb: string, go: (text: string, menus: string[]) => void, scopes = false) => {
        const box = new Gtk.Box({orientation: Gtk.Orientation.VERTICAL, spacing: 12});
        const entry = new Gtk.Entry({text: initial, activates_default: true, hexpand: true});
        entry.update_property([Gtk.AccessibleProperty.LABEL], ['Profile name']);
        box.append(entry);
        const checks = [];
        if (scopes) {
            box.append(new Gtk.Label({label: 'Include (leave some out for a partial profile)', xalign: 0, css_classes: ['dim-label', 'caption']}));
            const flow = new Gtk.FlowBox({selection_mode: Gtk.SelectionMode.NONE, max_children_per_line: 5, column_spacing: 6, row_spacing: 4});
            for (const m of MENUS) {
                const c = new Gtk.CheckButton({label: m, active: true});
                flow.append(c); checks.push([m, c]);
            }
            box.append(flow);
        }
        const d = Adw.AlertDialog.new(title, body);
        d.set_extra_child(box);
        d.add_response('cancel', 'Cancel'); d.add_response('go', verb);
        d.set_response_appearance('go', Adw.ResponseAppearance.SUGGESTED); d.set_default_response('go');
        d.connect('response', (_d, response) => {
            if (response !== 'go') return;
            const menus = checks.filter(([, c]) => c.get_active()).map(([m]) => m);
            if (scopes && !menus.length) { failure('Nothing selected', 'Choose at least one area to include.'); return; }
            go(entry.get_text(), scopes && menus.length < MENUS.length ? menus : []);
        });
        d.present(ctx.window);
        entry.grab_focus();
    };

    const fileDialog = (title: string, save: boolean, name: string, done: (path: string) => void) => {
        const dialog = new Gtk.FileDialog({title, initial_name: name});
        const filter = new Gtk.FileFilter({name: 'Niro profiles (JSON)'}); filter.add_pattern('*.json');
        const filters = new Gio.ListStore({item_type: Gtk.FileFilter}); filters.append(filter);
        dialog.set_filters(filters);
        const finish = (_d, res) => {
            try {
                const file = save ? dialog.save_finish(res) : dialog.open_finish(res);
                if (file) done(file.get_path());
            } catch (e) {
                if (!e.matches?.(Gtk.DialogError, Gtk.DialogError.DISMISSED)) ctx.toast(e.message);
            }
        };
        if (save) dialog.save(ctx.window, null, finish); else dialog.open(ctx.window, null, finish);
    };

    // ---- The pieces of the page
    const status = new Adw.PreferencesGroup();
    const actions = new Gtk.Box({spacing: 8, halign: Gtk.Align.START});   // (in the group, under its rows)
    const cards = new Gtk.FlowBox({selection_mode: Gtk.SelectionMode.NONE, max_children_per_line: 2, min_children_per_line: 1, column_spacing: 12, row_spacing: 12, homogeneous: true, valign: Gtk.Align.START});
    const backups = new Adw.PreferencesGroup({title: 'Backups', description: 'One is made before a profile, a backup or a file is put to use, and the last 10 are kept. Your own stay until you delete them'});
    let backupRows = [];

    const newBtn = new Gtk.Button({label: 'Save current as profile…', css_classes: ['suggested-action']});
    newBtn.connect('clicked', () => ask('New profile', 'Saves the settings in force now.', '', 'Save', (name, menus) =>
        attempt('Not saved', () => { const p = engine.create(name, {menus}); engine.setActive(p.id); refresh(); ctx.toast(`Saved "${p.name}"`); }), true));
    const importBtn = new Gtk.Button({label: 'Import…'});
    importBtn.connect('clicked', () => fileDialog('Import a profile', false, '', path => attempt('Not imported', () => {
        const {profile, warnings} = engine.importFrom(path);
        refresh();
        ctx.toast(`Imported "${profile.name}"${warnings.length ? ` with ${plural(warnings.length, 'note')}` : ''}`);
        if (warnings.length) failure(`Imported "${profile.name}", with notes`, warnings.map(w => `• ${w}`).join('\n'));
    })));
    const backupBtn = new Gtk.Button({label: 'Back up now', valign: Gtk.Align.CENTER, css_classes: ['suggested-action']});
    backupBtn.connect('clicked', () => attempt('Backup failed', () => { const b = engine.backup(MANUAL); refresh(); ctx.toast(`Backed up ${plural(b.count, 'setting')}`); }));
    backups.set_header_suffix(backupBtn);
    [newBtn, importBtn].forEach(b => actions.append(b));

    const card = (p, active: boolean, modified: boolean) => {
        const box = new Gtk.Box({orientation: Gtk.Orientation.VERTICAL, spacing: 8});
        box.append(new Gtk.Label({label: p.name, xalign: 0, css_classes: ['title-4'], ellipsize: 3, max_width_chars: 20, margin_end: 40}));   // (room for the menu)
        box.append(new Gtk.Label({label: p.description || 'No description', xalign: 0, wrap: true, css_classes: ['dim-label'], lines: 4, ellipsize: 3, vexpand: true, valign: Gtk.Align.START, max_width_chars: 26, width_chars: 22}));
        const own = Object.keys(p.settings).length;
        const tags = [...(active ? [modified ? 'In use · changed by hand' : 'In use'] : []), p.builtin ? 'Built-in' : 'Yours', p.extends ? `Based on ${(engine.get(p.extends)?.name ?? p.extends)}` : (own >= engine.items.length * 0.9 ? 'Complete' : `Partial · ${plural(own, 'setting')}`)];
        box.append(new Gtk.Label({label: tags.join('  ·  '), xalign: 0, css_classes: ['caption', 'dim-label'], ellipsize: 3}));
        const button = new Gtk.ToggleButton({child: box, active, css_classes: ['niro-layout'], name: `profile-${p.id}`});
        button.update_property([Gtk.AccessibleProperty.LABEL, Gtk.AccessibleProperty.DESCRIPTION], [`Apply ${p.name}`, tags.join(', ')]);
        button.connect('clicked', () => { button.set_active(active); if (!active || modified) apply(p); });
        const menu = new Gio.Menu();
        menu.append('Rename…', `p.rename::${p.id}`); menu.append('Duplicate', `p.duplicate::${p.id}`);
        menu.append('Update from current settings', `p.update::${p.id}`); menu.append('Export…', `p.export::${p.id}`);
        menu.append('Delete', `p.delete::${p.id}`);
        const more = new Gtk.MenuButton({icon_name: 'view-more-symbolic', css_classes: ['niro-round', 'niro-quiet'], menu_model: menu, tooltip_text: 'More', halign: Gtk.Align.END, valign: Gtk.Align.START, margin_top: 4, margin_end: 4});
        more.update_property([Gtk.AccessibleProperty.LABEL], [`More actions for ${p.name}`]);
        const both = new Gtk.Overlay({child: button});
        both.add_overlay(more);
        return both;
    };

    // actions of the card menus
    const group = new Gio.SimpleActionGroup();
    const act = (name, fn) => {
        const a = new Gio.SimpleAction({name, parameter_type: new GLib.VariantType('s')});
        a.connect('activate', (_a, param) => fn(engine.get(param.unpack())));
        group.add_action(a);
    };
    const protectedMsg = (p) => p.builtin && failure('Built-in profile', `"${p.name}" is built in and can't be changed or deleted. Duplicate it to make your own copy.`);
    act('rename', p => protectedMsg(p) ?? ask('Rename profile', '', p.name, 'Rename', name => attempt('Not renamed', () => { engine.rename(p.id, name); refresh(); })));
    act('duplicate', p => attempt('Not duplicated', () => { const c = engine.duplicate(p.id); refresh(); ctx.toast(`Created "${c.name}"`); }));
    act('update', p => {
        if (protectedMsg(p)) return;
        const ids = Object.keys(p.settings);
        const changes = diff(p.settings, engine.capture(ids), engine.items);
        confirm(`Update "${p.name}" from the current settings?`, changes, 'Update', () =>
            attempt('Not updated', () => { engine.updateFromCurrent(p.id); refresh(); ctx.toast(`Updated "${p.name}"`); }),
            summarize(changes, {}, [], [], 'The profile is rewritten from the settings in force now. The settings themselves stay as they are.'));
    });
    act('export', p => fileDialog('Export profile', true, `${p.id}.json`, path => attempt('Not exported', () => { engine.exportTo(p.id, path); ctx.toast(`Exported to ${path}`); })));
    act('delete', p => {
        if (protectedMsg(p)) return;
        askFirst(ctx, `Delete "${p.name}"?`, 'The profile file is removed. Your current settings are not changed.', 'Delete', () => attempt('Not deleted', () => { engine.remove(p.id); refresh(); }));
    });
    scroller.insert_action_group('p', group);

    // ---- Refresh
    function refresh() {
        const activeId = engine.active();
        const mods = engine.modifications();
        const profiles = engine.list();
        const active = profiles.find(p => p.id === activeId);

        status.set_title(active ? GLib.markup_escape_text(`Active profile: ${active.name}`, -1) : 'No active profile');
        status.set_description(!active ? 'Press one to put it to use.' : mods.length ? `${plural(mods.length, 'setting')} changed by hand since it was applied.` : 'The settings match this profile.');
        if (status._extra) status.remove(status._extra);
        status._extra = null;
        if (status._broken) status.remove(status._broken);
        status._broken = null;
        const broken = engine.interrupted();
        if (broken) {
            const r = new Adw.ActionRow({title: 'A change did not finish', subtitle: GLib.markup_escape_text(`"${broken.label}" was interrupted. ${broken.backup ? 'Restore the backup made before it to be sure of what is set.' : ''}`, -1), icon_name: 'dialog-warning-symbolic'});
            const undo = new Gtk.Button({label: 'Restore backup', valign: Gtk.Align.CENTER, css_classes: ['suggested-action']});
            undo.connect('clicked', () => attempt('Recovery failed', () => { report('the backup', engine.recover()); }));
            const keep = new Gtk.Button({label: 'Keep as is', valign: Gtk.Align.CENTER});
            keep.connect('clicked', () => { engine.dismissInterrupted(); refresh(); });
            r.add_suffix(undo); r.add_suffix(keep);
            status.add(r); status._broken = r;
        }
        if (active && mods.length) {
            const row = new Adw.ActionRow({title: 'Settings differ from the profile', subtitle: mods.slice(0, 3).map(c => byId.get(c.id)?.title ?? c.id).join(', ') + (mods.length > 3 ? `, and ${mods.length - 3} more` : '')});
            const review = new Gtk.Button({label: 'Review', valign: Gtk.Align.CENTER});
            review.connect('clicked', () => confirm(`Changed since "${active.name}" was applied`, mods, 'Revert to profile', () => attempt('Revert failed', () => report(active.name, engine.apply(active.id)))));
            row.add_suffix(review);
            if (!active.builtin) {
                const save = new Gtk.Button({label: 'Save into profile', valign: Gtk.Align.CENTER});
                save.connect('clicked', () => attempt('Not saved', () => { engine.updateFromCurrent(active.id); refresh(); ctx.toast(`Updated "${active.name}"`); }));
                row.add_suffix(save);
            }
            status.add(row); status._extra = row;
        }
        let child;
        while ((child = cards.get_first_child())) cards.remove(child);
        for (const p of profiles) cards.append(card(p, p.id === activeId, p.id === activeId && mods.length > 0));

        backupRows.forEach(r => backups.remove(r)); backupRows = [];
        const made = engine.backups();
        if (!made.length) { const none = new Adw.ActionRow({title: 'No backup yet', css_classes: ['dim-label']}); backups.add(none); backupRows.push(none); }
        for (const b of made) {
            const row = new Adw.ActionRow({title: GLib.markup_escape_text(b.label, -1), subtitle: `${when(b.createdAt)} · ${plural(b.count, 'setting')}`});
            const restore = new Gtk.Button({label: 'Restore', valign: Gtk.Align.CENTER});
            restore.connect('clicked', () => attempt('Restore failed', () => {
                const stored = JSON.parse(new TextDecoder().decode(GLib.file_get_contents(b.file)[1])).settings;
                // only what a restore will write
                const target = validateProfile({format: 'niro-profile', version: 1, name: 'backup', settings: stored}, CATALOG, true).profile.settings;
                change(`Restore "${b.label}"?`, 'Restore', target, () => attempt('Restore failed', () => report('the backup', engine.restore(b.file))));
            }));
            const del = new Gtk.Button({icon_name: 'user-trash-symbolic', css_classes: ['niro-round', 'niro-quiet'], valign: Gtk.Align.CENTER, tooltip_text: 'Delete this backup'});
            del.update_property([Gtk.AccessibleProperty.LABEL], [`Delete backup ${b.label}`]);
            del.connect('clicked', () => askFirst(ctx, `Delete the backup "${b.label}"?`, 'The file is removed for good. Your current settings are not changed.', 'Delete', () => attempt('Not deleted', () => { engine.deleteBackup(b.file); refresh(); })));
            row.add_suffix(restore); row.add_suffix(del);
            backups.add(row); backupRows.push(row);
        }
    }

    status.add(actions); root.append(status); root.append(cards);

    // the settings can change from anywhere (the other pages, gsettings): look again a moment after the last change
    let timer = 0;
    const later = () => { if (timer) GLib.source_remove(timer); timer = GLib.timeout_add(GLib.PRIORITY_DEFAULT, 350, () => { timer = 0; refresh(); return GLib.SOURCE_REMOVE; }); };
    for (const s of Object.values(engine.stores.by)) s?.connect('changed', later);
    refresh();
    return {widget: scroller, backups, refresh, apply, recover: () => attempt('Recovery failed', () => { report('the backup', engine.recover()); })};
}
