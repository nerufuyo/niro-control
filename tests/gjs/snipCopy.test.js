// Niro Snip: Copy puts the picture on the clipboard as a PNG, which every program reads; Save says "copied" only when it was, and a full disk
// does not cost the picture that was there; Copy & close closes only after a copy that worked (else the edited picture would be lost), and
// stays unseen until the desktop has had the time to read it. What is hidden is one flat colour, and its capture leaves the history.
import Gdk from 'gi://Gdk?version=4.0';
import GdkPixbuf from 'gi://GdkPixbuf';
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import Gtk from 'gi://Gtk?version=4.0';

import {full} from './fullDisk.js';

const fail = m => { throw new Error(m); };
if (!Gtk.init_check()) { print('snipCopy: no display, skipped'); imports.system.exit(0); }
const {Editor} = await import('../../control/build/niro-snip.js');

const path = `${GLib.dir_make_tmp('niro-snip-XXXXXX')}/shot.png`;
const noise = GLib.Bytes.new(Uint8Array.from({length: 64 * 48 * 3}, () => Math.random() * 256));
GdkPixbuf.Pixbuf.new_from_bytes(noise, GdkPixbuf.Colorspace.RGB, false, 8, 64, 48, 64 * 3).savev(path, 'png', [], []);
const app = new Gtk.Application({application_id: 'org.niro.SnipTest', flags: Gio.ApplicationFlags.NON_UNIQUE});
app.register(null);
const spin = ms => { const loop = GLib.MainLoop.new(null, false); GLib.timeout_add(GLib.PRIORITY_DEFAULT, ms, () => { loop.quit(); return GLib.SOURCE_REMOVE; }); loop.run(); };

const ed = new Editor(app, path);
const controllers = ed.win.observe_controllers();
const keys = [...Array(controllers.get_n_items()).keys()].map(i => controllers.get_item(i)).find(c => c instanceof Gtk.EventControllerKey);
const press = key => keys.emit('key-pressed', key, 0, Gdk.ModifierType.CONTROL_MASK);

press(Gdk.KEY_c);
if (ed.toast.label !== 'Copied') fail(`Ctrl+C: ${ed.toast.label}`);
if (!ed.win.get_clipboard().get_formats().contain_mime_type('image/png')) fail('other programs are not offered the picture');
let texture = null;
ed.win.get_clipboard().read_texture_async(null, (c, res) => { texture = c.read_texture_finish(res); });
for (let i = 0; i < 20 && !texture; i++) spin(100);
if (texture?.get_width() !== 64 || texture.get_height() !== 48) fail(`the clipboard holds no picture of 64x48 (${texture?.get_width()}x${texture?.get_height()})`);

// a disk that is full: Save says so, and the picture that was there is whole
const file = () => GLib.compute_checksum_for_bytes(GLib.ChecksumType.SHA256, GLib.Bytes.new(GLib.file_get_contents(path)[1]));
const was = file();
full(100);
press(Gdk.KEY_s);
full('unlimited');
if (!/^Could not save/.test(ed.toast.label) || file() !== was) fail(`Save on a full disk: ${ed.toast.label}`);

// a clipboard that refuses: Save keeps the file but does not claim a copy, and Copy & close keeps the editor open
ed.win.get_clipboard = () => ({set_content: () => { throw new Error('refused'); }});
press(Gdk.KEY_s);
if (ed.toast.label !== 'Saved over the original, but not copied') fail(`Save with a failed copy: ${ed.toast.label}`);
press(Gdk.KEY_Return);
spin(400);
if (!/^Could not copy/.test(ed.toast.label) || !ed.win.get_visible()) fail(`a failed copy closed the editor (${ed.toast.label})`);
delete ed.win.get_clipboard;
press(Gdk.KEY_Return);
if (ed.win.get_visible()) fail('Copy & close did not close after a copy that worked');
spin(1500);
if (!app.get_windows().includes(ed.win)) fail('the program ended before the desktop could read the picture');
spin(2000);
if (app.get_windows().length) fail('the program did not end');

// hidden: every pixel of the box is the same, whole pixels at its edges, nothing beside it; the untouched copy in the history is gone
const kept = `${path}.kept`;
Gio.File.new_for_path(path).copy(Gio.File.new_for_path(kept), 0, null, null);
const hidden = new Editor(app, path, kept);
hidden.marks.push({tool: 'hide', color: '#111111', size: 4, points: [[10.5, 8.5]], box: [40.2, 30.7, 10.5, 8.5]});
const out = GdkPixbuf.Pixbuf.new_from_stream(Gio.MemoryInputStream.new_from_bytes(hidden.encode()), null);
const at = (p, x, y) => p.get_pixels().slice(y * p.get_rowstride() + x * p.get_n_channels(), y * p.get_rowstride() + x * p.get_n_channels() + 3).join();
const inBox = new Set(), beside = [];
for (let y = 0; y < 48; y++) for (let x = 0; x < 64; x++) {
    if (x >= 10 && x < 41 && y >= 8 && y < 31) inBox.add(at(out, x, y));
    else if (at(out, x, y) !== at(hidden.pixbuf, x, y)) beside.push([x, y]);
}
if (inBox.size !== 1 || beside.length) fail(`hidden: ${inBox.size} colours in the box, ${beside.length} pixels changed beside it`);
if (GLib.file_test(kept, GLib.FileTest.EXISTS)) fail('the history still shows what was hidden');
print('snipCopy: ok');
