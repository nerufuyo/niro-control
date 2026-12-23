// @ts-nocheck: GTK / libadwaita are untyped here
// Notifications: the hub's rules, quiet hours, snoozing and history, in the panel. The page draws the state of hubLogic's controller
// (loading, empty, ready, unavailable, permission, error, and "applying" while a call is out). It changes things only through
// Search's actions (via a backend it is given, so tests pass a fake); its switch writes two of the catalog's own settings. It shows application ids
// and counts, never a notification's title or text.
import Adw from 'gi://Adw?version=1';
import GLib from 'gi://GLib';
import GObject from 'gi://GObject';
import Gtk from 'gi://Gtk?version=4.0';

import {askFirst} from './components.js';
import {DBusHubBackend} from './hubBackend.js';
import {createHub, RULE_VERDICTS} from './hubLogic.js';

const esc = (s) => GLib.markup_escape_text(String(s ?? ''), -1);
const STATUS = {
    loading: ['content-loading-symbolic', 'Looking for the Notification Hub', 'Asking Search for the hub\'s state.'],
    unavailable: ['network-offline-symbolic', 'Search is not running', ''],
    permission: ['dialog-password-symbolic', 'The hub needs permission', ''],
    error: ['dialog-error-symbolic', 'The hub could not be read', ''],
};
const VERDICT_TEXT = {show: 'Show', silent: 'Silent (no banner)', hide: 'Hide'};
const CHOICES = ['', ...RULE_VERDICTS];   // ('' is no rule)

/** Settings through the panel's model (the catalog's niro.notification-hub and niro.notification-hub-apply). */
function modelSettings(model) {
    const item = id => model.item(`niro.${id}`);
    const on = id => model.read(`niro.${id}`) === true;
    const write = (id, v) => { const b = model.binding(item(id)); if (!b || Array.isArray(b)) throw new Error('the setting is not available'); b.write(v); };
    return {hubOn: () => on('notification-hub'), applyOn: () => on('notification-hub-apply'),
        setHub: v => write('notification-hub', v), setApply: v => write('notification-hub-apply', v)};
}

export function hubPage(model, ctx, backend = new DBusHubBackend(), settings = modelSettings(model)) {
    const hub = createHub(backend, settings);
    const S = hub.state;
    let disposed = false, loaded = false;

    const stack = new Gtk.Stack({vexpand: true, hexpand: true, transition_type: Gtk.StackTransitionType.CROSSFADE});
    const statusSpinner = new Gtk.Spinner({spinning: true, width_request: 32, height_request: 32, halign: Gtk.Align.CENTER});
    const retry = new Gtk.Button({label: 'Try again', halign: Gtk.Align.CENTER, css_classes: ['suggested-action', 'pill']});
    retry.set_name('hub-retry');
    const statusBox = new Gtk.Box({orientation: Gtk.Orientation.VERTICAL, spacing: 12, halign: Gtk.Align.CENTER});
    statusBox.append(statusSpinner); statusBox.append(retry);
    const status = new Adw.StatusPage({vexpand: true, child: statusBox});
    status.set_name('hub-status');
    retry.connect('clicked', () => hub.refresh());
    stack.add_named(status, 'status');

    const body = new Gtk.Box({orientation: Gtk.Orientation.VERTICAL, spacing: 18, margin_top: 4, margin_bottom: 16, margin_start: 16, margin_end: 16});
    stack.add_named(new Gtk.ScrolledWindow({hscrollbar_policy: Gtk.PolicyType.NEVER, vexpand: true, child: new Adw.Clamp({child: body, maximum_size: 760, tightening_threshold: 760})}), 'main');

    const banner = new Adw.Banner({revealed: false}); banner.bind_property('revealed', banner, 'visible', GObject.BindingFlags.SYNC_CREATE);   // (hidden it still takes the space between two parts) banner.set_name('hub-banner');
    banner.connect('button-clicked', () => hub.dismissNotice());
    // typed values survive a redraw (a rule added, a refresh) so a half-written form is not wiped
    const form = {app: '', verdict: 2, from: '22:00', to: '07:00', snoozeApp: '', minutes: '30'};
    const problems = {rule: '', quiet: '', snooze: ''};

    const button = (label, fn, css = [], name = null) => {
        const b = new Gtk.Button({label, valign: Gtk.Align.CENTER, css_classes: css}); if (name) b.set_name(name);
        b.connect('clicked', fn); return b;
    };
    const problemRow = (key, name) => {
        const row = new Adw.ActionRow({title: esc(problems[key]), css_classes: ['error'], title_lines: 0}); row.set_name(name);
        row.set_visible(problems[key] !== ''); return row;
    };
    const group = (title, description = '') => { const g = new Adw.PreferencesGroup({title: esc(title), description: esc(description)}); body.append(g); return g; };
    const entry = (name, key, placeholder, width = 22) => {
        const e = new Gtk.Entry({text: form[key], placeholder_text: placeholder, width_chars: width, valign: Gtk.Align.CENTER}); e.set_name(name);
        e.connect('changed', () => { form[key] = e.get_text(); });
        e.update_property([Gtk.AccessibleProperty.LABEL], [placeholder]);
        return e;
    };
    const busy = () => S.busy !== null;

    function render() {
        if (disposed) return;
        if (!['ready', 'empty'].includes(S.view)) {
            const [icon, title, text] = STATUS[S.view];
            status.set_icon_name(icon); status.set_title(title); status.set_description(esc(S.message || text));
            statusSpinner.set_visible(S.view === 'loading'); statusSpinner.set_spinning(S.view === 'loading');
            retry.set_visible(S.view !== 'loading');
            stack.set_visible_child_name('status');
            return;
        }
        for (let c = body.get_first_child(); c; c = body.get_first_child()) body.remove(c);
        banner.set_revealed(S.notice !== null);
        if (S.notice) { banner.set_title(esc(S.notice.text)); banner.set_button_label('Dismiss'); }
        body.append(banner);

        // ---- the switch, and a row with a choice for each application that sent something or has a rule
        const top = group('');
        const on = new Adw.SwitchRow({title: 'Notification rules', active: S.on, sensitive: !busy(), title_lines: 0, subtitle_lines: 0, name: 'hub-switch',
            subtitle: 'Choosing something below turns them on. Urgent notifications always show; only names and counts are kept, never a text'});
        on.connect('notify::active', () => { if (on.active !== S.on) hub.setOn(on.active); });
        top.add(on);

        const rules = group('Applications', S.seen ? `${S.seen} notification${S.seen === 1 ? '' : 's'} so far` : '');
        const clear = button('Clear…', () => askFirst(ctx, 'Clear what was seen?', 'The counts start again from nothing. The rules stay.', 'Clear', () => hub.clearHistory()), [], 'hub-clear');
        clear.set_visible(Boolean(S.seen)); rules.set_header_suffix(clear);
        if (!S.rulesKnown) rules.add(new Adw.ActionRow({title: 'The list of rules could not be read', subtitle: `Search reports ${S.ruleCount}. You can still add one: it replaces the rule of the same application.`, subtitle_lines: 0}));
        const count = app => S.apps.find(a => a.app === app)?.count ?? 0;
        for (const app of new Set([...S.rules.map(r => r.app), ...S.apps.map(a => a.app)])) {
            const rule = S.rules.find(r => r.app === app)?.verdict ?? '';
            const r = new Adw.ActionRow({title: app === '*' ? 'Every application' : esc(app), subtitle: count(app) ? `${count(app)} notification${count(app) === 1 ? '' : 's'}` : ''}); r.set_name(`hub-app:${app}`);
            const quiet = new Gtk.Button({icon_name: 'alarm-symbolic', valign: Gtk.Align.CENTER, css_classes: ['niro-round', 'niro-quiet'], tooltip_text: 'Snooze for 30 minutes', visible: app !== '*', sensitive: !busy(), name: `hub-snooze:${app}`});
            quiet.update_property([Gtk.AccessibleProperty.LABEL], [`Snooze ${app} for 30 minutes`]);
            quiet.connect('clicked', () => hub.snooze(app, 30));
            const pick = new Gtk.DropDown({model: Gtk.StringList.new(CHOICES.map(v => VERDICT_TEXT[v] ?? 'As usual')), selected: CHOICES.indexOf(rule), valign: Gtk.Align.CENTER, sensitive: !busy(), name: `hub-rule:${app}`});
            pick.update_property([Gtk.AccessibleProperty.LABEL], [`What happens to the notifications of ${app}`]);
            pick.connect('notify::selected', () => { const v = CHOICES[pick.get_selected()]; if (v) hub.addRule(app, v); else hub.removeRule(app); });
            r.add_suffix(quiet); r.add_suffix(pick); rules.add(r);
        }
        const addRow = new Adw.ActionRow({title: 'Another application', title_lines: 0}); addRow.set_name('hub-add-row');
        const appEntry = entry('hub-rule-app', 'app', 'Application id or *');
        const verdict = new Gtk.DropDown({model: Gtk.StringList.new(RULE_VERDICTS.map(v => VERDICT_TEXT[v])), selected: form.verdict, valign: Gtk.Align.CENTER}); verdict.set_name('hub-rule-verdict');
        verdict.update_property([Gtk.AccessibleProperty.LABEL], ['What happens']);
        verdict.connect('notify::selected', () => { form.verdict = verdict.get_selected(); });
        const add = button('Add', async () => { problems.rule = await hub.addRule(form.app, RULE_VERDICTS[form.verdict]) ?? ''; if (!problems.rule) form.app = ''; render(); }, ['suggested-action'], 'hub-rule-add');
        add.set_sensitive(!busy());
        appEntry.connect('activate', () => add.emit('clicked'));
        addRow.add_suffix(appEntry); addRow.add_suffix(verdict); addRow.add_suffix(add); rules.add(addRow);
        rules.add(problemRow('rule', 'hub-rule-problem'));

        // ---- quiet hours
        const quiet = group('Quiet hours', 'No banners between two times each day (24 hours, Enter to change)');
        const from = S.quiet?.from ?? form.from, to = S.quiet?.to ?? form.to;
        const qRow = new Adw.ActionRow({title: S.quiet ? `Quiet from ${from} to ${to}` : 'Quiet hours are off', title_lines: 0, name: 'hub-quiet-row'});
        const setQ = async () => { problems.quiet = await hub.setQuiet(form.from, form.to) ?? ''; render(); };
        for (const [key, value, label] of [['from', from, 'From (22:00)'], ['to', to, 'To (07:00)']]) {
            form[key] = value;
            const e = entry(`hub-quiet-${key}`, key, label, 5); e.set_max_width_chars(5);
            e.connect('activate', setQ);
            qRow.add_suffix(e);
        }
        const qOn = new Gtk.Switch({valign: Gtk.Align.CENTER, active: S.quiet !== null, sensitive: !busy(), name: 'hub-quiet-switch'});
        qOn.update_property([Gtk.AccessibleProperty.LABEL], ['Quiet hours']);
        qOn.connect('notify::active', () => { if (qOn.active) setQ(); else hub.clearQuiet(); });
        qRow.add_suffix(qOn);
        quiet.add(qRow); quiet.add(problemRow('quiet', 'hub-quiet-problem'));

        // ---- snooze
        const snooze = group('Snooze an application', 'No banners from one application for 1 to 1440 minutes, or until you log out');
        const sRow = new Adw.ActionRow({title: 'Snooze', title_lines: 0}); sRow.set_name('hub-snooze-row');
        const goS = button('Snooze', async () => { problems.snooze = await hub.snooze(form.snoozeApp, Number(form.minutes)) ?? ''; render(); }, ['suggested-action'], 'hub-snooze-go');
        goS.set_sensitive(!busy());
        sRow.add_suffix(entry('hub-snooze-app', 'snoozeApp', 'Application id')); sRow.add_suffix(entry('hub-snooze-minutes', 'minutes', 'Minutes', 5)); sRow.add_suffix(goS);
        snooze.add(sRow); snooze.add(problemRow('snooze', 'hub-snooze-problem'));

        if (S.busy) { const spin = new Gtk.Spinner({spinning: true, halign: Gtk.Align.CENTER}); spin.set_name('hub-applying'); body.append(spin); }
        stack.set_visible_child_name('main');
    }

    const unsubscribe = hub.subscribe(() => {
        if (S.notice?.kind === 'success') { ctx.toast(S.notice.text); S.notice = null; }   // (a banner stays for what went wrong)
        render();
    });
    const ensure = () => { if (loaded) return Promise.resolve(); loaded = true; render(); return hub.refresh(); };
    const holder = new Gtk.Box({vexpand: true}); holder.append(stack);
    holder.connect('map', () => { if (!loaded) ensure(); else hub.refresh(); });
    const dispose = () => { disposed = true; unsubscribe(); };
    render();
    return {widget: holder, ensure, hub, dispose, stack};
}
