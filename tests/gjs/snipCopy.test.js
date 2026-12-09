// Niro Snip: Copy puts the picture on the clipboard as a texture; Save says "copied" only when it was; Copy & close closes only after a
// copy that worked (else the edited picture would be lost).
import Gdk from 'gi://Gdk?version=4.0';
import GdkPixbuf from 'gi://GdkPixbuf';
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import Gtk from 'gi://Gtk?version=4.0';

const fail = m => { throw new Error(m); };
if (!Gtk.init_check()) { print('snipCopy: no display, skipped'); imports.system.exit(0); }
const {Editor} = await import('../../control/build/niro-snip.js');

const path = `${GLib.dir_make_tmp('niro-snip-XXXXXX')}/shot.png`;
const pixbuf = GdkPixbuf.Pixbuf.new(GdkPixbuf.Colorspace.RGB, false, 8, 64, 48);
pixbuf.fill(0x2d8cffff);
pixbuf.savev(path, 'png', [], []);
const app = new Gtk.Application({application_id: 'org.niro.SnipTest', flags: Gio.ApplicationFlags.NON_UNIQUE});
app.register(null);
const spin = ms => { const loop = GLib.MainLoop.new(null, false); GLib.timeout_add(GLib.PRIORITY_DEFAULT, ms, () => { loop.quit(); return GLib.SOURCE_REMOVE; }); loop.run(); };

const ed = new Editor(app, path);
const controllers = ed.win.observe_controllers();
const keys = [...Array(controllers.get_n_items()).keys()].map(i => controllers.get_item(i)).find(c => c instanceof Gtk.EventControllerKey);
const press = key => keys.emit('key-pressed', key, 0, Gdk.ModifierType.CONTROL_MASK);

press(Gdk.KEY_c);
if (ed.toast.label !== 'Copied') fail(`Ctrl+C: ${ed.toast.label}`);
let texture = null;
ed.win.get_clipboard().read_texture_async(null, (c, res) => { texture = c.read_texture_finish(res); });
for (let i = 0; i < 20 && !texture; i++) spin(100);
if (texture?.get_width() !== 64 || texture.get_height() !== 48) fail(`the clipboard holds no picture of 64x48 (${texture?.get_width()}x${texture?.get_height()})`);

// a clipboard that refuses: Save keeps the file but does not claim a copy, and Copy & close keeps the editor open
ed.win.get_clipboard = () => ({set: () => { throw new Error('refused'); }});
press(Gdk.KEY_s);
if (ed.toast.label !== 'Saved over the original, but not copied') fail(`Save with a failed copy: ${ed.toast.label}`);
press(Gdk.KEY_Return);
spin(400);
if (!/^Could not copy/.test(ed.toast.label) || !ed.win.get_visible()) fail(`a failed copy closed the editor (${ed.toast.label})`);
delete ed.win.get_clipboard;
press(Gdk.KEY_Return);
spin(400);
if (ed.win.get_visible()) fail('Copy & close did not close after a copy that worked');
print('snipCopy: ok');
