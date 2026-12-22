// Opens the control panel on the page named by NIRO_PAGE and stays open: used by scripts/screenshots.sh.
import Adw from 'gi://Adw?version=1';
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';

import {buildWindow} from '../control/build/window.js';

const app = new Adw.Application({application_id: 'org.niro.Screenshot'});
app.connect('activate', () => {
    // NIRO_SET_OPACITY: the Look opacity to show (a throw-away settings backend is expected, see scripts/glass-matrix.sh)
    if (GLib.getenv('NIRO_SET_OPACITY')) { new Gio.Settings({schema_id: 'org.niro.control'}).set_int('opacity', Number(GLib.getenv('NIRO_SET_OPACITY'))); }
    buildWindow(app).window.present();   // (NIRO_PAGE: any name in control/src/pageMap.ts)
});
app.run([]);
