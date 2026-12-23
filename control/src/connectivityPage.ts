// @ts-nocheck: GTK / libadwaita are untyped here
// Connections: a switch for Wi-Fi, for Bluetooth and for each VPN. It shows what is on now and one press changes it.
import Adw from 'gi://Adw?version=1';
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import Gtk from 'gi://Gtk?version=4.0';

import {SystemConnections} from './connectivityBackend.js';
import {page} from './pages.js';

export function connectivityPage(ctx, backend = new SystemConnections()) {
    const group = new Adw.PreferencesGroup();
    const rows = new Map();
    let syncing = false, busy = false;

    const row = ({id, title, icon}) => {
        const r = new Adw.SwitchRow({title: GLib.markup_escape_text(title, -1), icon_name: icon, title_lines: 0, subtitle_lines: 0, name: `conn-${id}`});
        const more = new Gtk.Button({icon_name: 'emblem-system-symbolic', valign: Gtk.Align.CENTER, css_classes: ['niro-round', 'niro-quiet'], tooltip_text: `${title} in GNOME Settings`});
        more.connect('clicked', () => {
            try { Gio.Subprocess.new(['gnome-control-center', {wifi: 'wifi', bluetooth: 'bluetooth'}[id] ?? 'network'], Gio.SubprocessFlags.NONE); } catch (e) { ctx.toast(`Could not open GNOME Settings: ${e.message}`); }
        });
        r.add_suffix(more);
        r.connect('notify::active', async () => {
            if (syncing) return;
            busy = true; r.set_sensitive(false); r.set_subtitle(r.active ? 'Turning on…' : 'Turning off…');
            try { await backend.set(id, r.active); } catch (e) { ctx.toast(`${title}: ${e.message}`); }
            busy = false;
            await refresh();
        });
        group.add(r);
        return r;
    };
    async function refresh() {
        const list = await backend.read();
        if (busy) return;   // (switched while this was read: it is read again after)
        syncing = true;
        for (const [id, r] of rows) if (!list.some(c => c.id === id)) { group.remove(r); rows.delete(id); }
        for (const c of list) {
            if (!rows.has(c.id)) rows.set(c.id, row(c));
            const r = rows.get(c.id);
            r.set_active(c.on); r.set_sensitive(c.reason === null); r.set_subtitle(c.reason ?? (c.on ? 'On' : 'Off'));
        }
        syncing = false;
    }

    const widget = page(group);
    let timer = 0;
    widget.connect('map', () => { refresh(); timer ||= GLib.timeout_add_seconds(GLib.PRIORITY_DEFAULT, 3, () => { refresh(); return GLib.SOURCE_CONTINUE; }); });
    widget.connect('unmap', () => { if (timer) GLib.source_remove(timer); timer = 0; });
    return {widget, refresh};
}
