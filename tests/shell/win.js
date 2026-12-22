// Opens N plain windows titled "Window 1"… for the shell checks that need some. usage: gjs -m tests/shell/win.js [N]
import GLib from 'gi://GLib';
import Gtk from 'gi://Gtk?version=4.0';
Gtk.init();
for (let i = 1; i <= Number(ARGV[0] ?? 1); i++) new Gtk.Window({title: `Window ${i}`, default_width: 480, default_height: 320}).present();
new GLib.MainLoop(null, false).run();
