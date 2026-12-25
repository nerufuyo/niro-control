// Opens the control panel on the page named by NIRO_PAGE and stays open: used by scripts/screenshots.sh.
import Adw from 'gi://Adw?version=1';
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';

import {buildWindow} from '../control/build/window.js';

const app = new Adw.Application({application_id: 'org.niro.Screenshot'});
app.connect('activate', () => {
    // NIRO_SET_OPACITY: the Look opacity to show (a throw-away settings backend is expected, see scripts/glass-matrix.sh)
    if (GLib.getenv('NIRO_SET_OPACITY')) { new Gio.Settings({schema_id: 'org.niro.control'}).set_int('opacity', Number(GLib.getenv('NIRO_SET_OPACITY'))); }
    // (this process has its own settings in memory: the wallpaper and the dark style that screenshots.sh gives the shell)
    for (const k of ['picture-uri', 'picture-uri-dark']) new Gio.Settings({schema_id: 'org.gnome.desktop.background'}).set_string(k, Gio.File.new_for_uri(import.meta.url).get_parent().get_parent().resolve_relative_path('docs/images/src/wallpaper.svg').get_uri());
    new Gio.Settings({schema_id: 'org.gnome.desktop.interface'}).set_string('color-scheme', 'prefer-dark');
    Adw.StyleManager.get_default().color_scheme = Adw.ColorScheme.FORCE_DARK;
    buildWindow(app).window.present();   // (NIRO_PAGE: any name in control/src/pageMap.ts)
});
app.run([]);
