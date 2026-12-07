// @ts-nocheck: GTK / libadwaita are untyped here
// Niro Control. Runs under `gjs -m`.
import Adw from 'gi://Adw?version=1';
import Gtk from 'gi://Gtk?version=4.0';
import System from 'system';

import Gio from 'gi://Gio';
import GLib from 'gi://GLib';

import {runCli} from './cli.js';
import {parseOpen} from './openPage.js';
import {buildWindow, PAGE_IDS} from './window.js';

const code = runCli(ARGV);
if (code !== null) {
    System.exit(code);
} else {
    const app = new Adw.Application({application_id: 'org.niro.Control'});
    // The application's icon (hicolor, from the package): the window's and the About page's.
    app.connect('startup', () => Gtk.Window.set_default_icon_name('org.niro.Control'));
    let ui = null;
    const show = () => { ui ??= buildWindow(app); return ui; };
    app.connect('activate', () => (app.get_active_window() ?? show().window).present());
    // Search asks a panel that is already open to go to a page (org.freedesktop.Application.ActivateAction): a second process would only raise it.
    const open = new Gio.SimpleAction({name: 'open-page', parameter_type: GLib.VariantType.new('s')});
    open.connect('activate', (_a, value) => {
        const request = parseOpen(value.get_string()[0], PAGE_IDS);
        if (!request) return;
        const panel = show();
        panel.select(request.page);
        panel.search.set_text(request.query);
        panel.window.present();
    });
    app.add_action(open);
    app.run([System.programInvocationName, ...ARGV]);
}
