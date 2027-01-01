// A window to dictate into, for island-steps-dictation.sh: writes the text it holds to <file>, and a line to <file>.enter
// for each Enter. With "terminal" in its id it pastes with Ctrl+Shift+V alone, as terminals do.
//   gjs dictation-app.js <app id> <file>
imports.gi.versions.Gtk = '4.0';
const {Gdk, Gio, GLib, Gtk} = imports.gi;
const [id, file] = ARGV;
const app = new Gtk.Application({application_id: id, flags: Gio.ApplicationFlags.NON_UNIQUE});
app.connect('activate', () => {
    const view = new Gtk.TextView({wrap_mode: Gtk.WrapMode.WORD_CHAR, left_margin: 16, top_margin: 16});
    const write = (path, text) => GLib.file_set_contents(path, text);
    let enters = '';
    view.buffer.connect('changed', () => write(file, view.buffer.text));
    const keys = new Gtk.EventControllerKey({propagation_phase: Gtk.PropagationPhase.CAPTURE});
    keys.connect('key-pressed', (_keys, keyval, _code, state) => {
        if (keyval === Gdk.KEY_Return || keyval === Gdk.KEY_KP_Enter)
            write(`${file}.enter`, enters += 'enter\n');
        const paste = state & Gdk.ModifierType.CONTROL_MASK && Gdk.keyval_to_lower(keyval) === Gdk.KEY_v;
        if (!paste || !/terminal/i.test(id))
            return false;
        if (state & Gdk.ModifierType.SHIFT_MASK)
            view.emit('paste-clipboard');
        return true;
    });
    view.add_controller(keys);
    const window = new Gtk.ApplicationWindow({application: app, title: id, child: view, default_width: 900, default_height: 500});
    window.present();
});
app.run([]);
