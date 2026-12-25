// The Connections on the Island's AI Usage page: opencode's Go plan is signed in only with an API key for it in opencode's auth.json.
// The DeepSeek key on the Island's AI Usage page: refused when it is not a key, saved as a private file (mode 600) when it is, never put into the settings,
// forgotten on request; saving it turns the card on.
import Adw from 'gi://Adw?version=1';
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import Gtk from 'gi://Gtk?version=4.0';

const fail = m => { throw new Error(m); };
const tmp = GLib.dir_make_tmp('niro-ai-XXXXXX');
GLib.setenv('XDG_CONFIG_HOME', `${tmp}/config`, true);
GLib.setenv('DEEPSEEK_API_KEY', '', true);

if (!Gtk.init_check()) { print('aiConnections: no display, skipped'); imports.system.exit(0); }
Adw.init();

const {aiConnectionsGroup, checkKey, deepseekKeyFile, keyStatus, opencodeGoSignedIn, removeKey, saveKey} = await import('../../control/build/aiConnections.js');
const {Stores} = await import('../../control/build/store.js');
const {full} = await import('./fullDisk.js');

const stores = new Stores();
const island = stores.by.island ?? fail('no island schema (NIRO_SCHEMA_DIR)');
const toasts = [];
const group = aiConnectionsGroup({stores}, {toast: m => toasts.push(m), confirm: (_t, _b, _v, go) => go()});

const all = (w, test, out = []) => { if (test(w)) out.push(w); for (let c = w.get_first_child(); c; c = c.get_next_sibling()) all(c, test, out); return out; };
const entry = all(group, w => w instanceof Adw.PasswordEntryRow)[0] ?? fail('no key field');

// not a key
for (const bad of ['', '   ', 'short', 'two words here that are long enough to pass the length']) {
    try { checkKey(bad); fail(`"${bad}" was accepted`); } catch (e) { if (!/does not look like an API key/.test(e.message)) throw e; }
}
entry.set_text('too short');
entry.emit('apply');
if (!toasts.some(t => /does not look like an API key/.test(t))) fail(`no sentence for a bad key (${toasts})`);
if (GLib.file_test(deepseekKeyFile(), GLib.FileTest.EXISTS)) fail('a bad key was saved');

// a key: saved privately, the card is turned on, the field is cleared, the settings do not hold it
island.set_boolean('usage-deepseek', false);
island.set_boolean('usage-enabled', false);
const KEY = 'sk-0123456789abcdef0123456789abcdef';
entry.set_text(KEY);
entry.emit('apply');
const info = Gio.File.new_for_path(deepseekKeyFile()).query_info('unix::mode', 0, null);
if ((info.get_attribute_uint32('unix::mode') & 0o777) !== 0o600) fail(`the key file has mode ${(info.get_attribute_uint32('unix::mode') & 0o777).toString(8)}, wanted 600`);
const dirInfo = Gio.File.new_for_path(GLib.path_get_dirname(deepseekKeyFile())).query_info('unix::mode', 0, null);
if ((dirInfo.get_attribute_uint32('unix::mode') & 0o077) !== 0) fail('the folder of the key is open to others');
if (new TextDecoder().decode(Gio.File.new_for_path(deepseekKeyFile()).load_contents(null)[1]).trim() !== KEY) fail('the key was not written as given');
if (entry.get_text() !== '') fail('the field still shows the key');
if (!island.get_boolean('usage-deepseek') || !island.get_boolean('usage-enabled')) fail('saving a key did not turn the card on');
if (keyStatus().tail !== KEY.slice(-4) || keyStatus().source !== 'file') fail(`status: ${JSON.stringify(keyStatus())}`);
full(10);
try { saveKey(`${KEY}0`); fail('a full disk went unsaid'); } catch (e) { if (/unsaid/.test(e.message)) throw e; }
full('unlimited');
if (keyStatus().tail !== KEY.slice(-4)) fail('a full disk took the key that was there');
// nothing the settings hold contains the key
for (const k of island.settings_schema.list_keys())
    if (String(island.get_value(k).print(false)).includes(KEY)) fail(`the key is in the setting ${k}`);
if (!all(group, w => w instanceof Adw.ActionRow && /ends in …cdef/.test(w.subtitle ?? '')).length) fail('the page does not say a key is saved');

// forgotten
all(group, w => w instanceof Gtk.Button && w.label === 'Forget the key…')[0].emit('clicked');
if (GLib.file_test(deepseekKeyFile(), GLib.FileTest.EXISTS)) fail('the key file is still there');
if (keyStatus().saved) fail('the key is still reported');
removeKey();   // forgetting again is not an error

// opencode's Go plan: a "opencode-go" API key in opencode's own auth.json, and nothing else, counts
const opencodeAuth = (name, content) => {
    const dir = `${tmp}/${name}`;
    GLib.mkdir_with_parents(`${dir}/opencode`, 0o700);
    if (content !== null)
        GLib.file_set_contents(`${dir}/opencode/auth.json`, JSON.stringify(content));
    return dir;
};
if (!opencodeGoSignedIn(opencodeAuth('oc-go', {'opencode-go': {type: 'api', key: 'sk-go-123'}}))) fail('a Go key was not seen');
for (const [name, content] of [['oc-none', null], ['oc-empty', {}], ['oc-zen', {opencode: {type: 'api', key: 'sk-zen'}}],
    ['oc-oauth', {'opencode-go': {type: 'oauth', access: 'x'}}], ['oc-blank', {'opencode-go': {type: 'api', key: '  '}}]]) {
    if (opencodeGoSignedIn(opencodeAuth(name, content))) fail(`${name} counted as the Go plan`);
}
if (!all(group, w => w instanceof Adw.ActionRow && w.get_title() === 'opencode (Go plan)').length) fail('no opencode row in Connections');

print('aiConnections: ok');

// Sign in buttons: a terminal command that runs the AI's own sign-in, and says so when there is no terminal or no CLI.
{
    const {SIGN_INS, signInScript, terminalCommand} = await import('../../control/build/aiConnections.js');
    const has = names => n => names.includes(n);
    const argv = terminalCommand(signInScript(SIGN_INS.opencode), has(['kgx', 'xterm']));
    if (argv[0] !== 'kgx' || argv[1] !== '-e' || argv[2] !== 'sh' || argv[3] !== '-c') fail(`terminal command: ${argv}`);
    if (terminalCommand('x', has([])) !== null) fail('a terminal was invented');
    const script = signInScript(SIGN_INS.opencode);
    if (!script.includes('opencode auth login') || !script.includes('is not installed')) fail(`sign-in script: ${script}`);
    for (const [kind, s] of Object.entries(SIGN_INS)) if (!/^[a-z]+$/.test(s.bin) || /["`$\\]/.test(s.hint + s.args)) fail(`${kind}: unsafe for a shell line`);
    // the buttons are there for the AIs that are not signed in
    const buttons = all(group, w => w instanceof Gtk.Button && w.get_label() === 'Sign in');
    if (buttons.length !== 4) fail(`${buttons.length} Sign in buttons, 4 expected`);
    // a real terminal runs the line (ptyxis here, when it exists); ptyxis starts it through the systemd user manager, which a private test bus lacks
    const systemd = () => { try { return Gio.DBus.session.call_sync('org.freedesktop.DBus', '/org/freedesktop/DBus', 'org.freedesktop.DBus', 'NameHasOwner', new GLib.Variant('(s)', ['org.freedesktop.systemd1']), null, 0, -1, null).deep_unpack()[0]; } catch (_e) { return false; } };
    if (GLib.find_program_in_path('ptyxis') && !systemd()) {
        print('aiConnections: terminal check skipped: no systemd user manager on this session bus, so ptyxis cannot run a command');
    } else if (GLib.find_program_in_path('ptyxis')) {
        const out = `${tmp}/ran`;
        const cmd = terminalCommand(`echo ok > ${out}`, has(['ptyxis']));
        const terminal = Gio.Subprocess.new(cmd, Gio.SubprocessFlags.NONE);
        const loop = GLib.MainLoop.new(null, false);
        let tries = 0;
        GLib.timeout_add(GLib.PRIORITY_DEFAULT, 200, () => { if (GLib.file_test(out, GLib.FileTest.EXISTS) || ++tries > 40) { loop.quit(); return GLib.SOURCE_REMOVE; } return GLib.SOURCE_CONTINUE; });
        loop.run();
        terminal.force_exit();   // its agent goes with it: no terminal outlives the test
        if (!GLib.file_test(out, GLib.FileTest.EXISTS)) fail('ptyxis did not run the command');
    }
    print('aiConnections sign-in: ok');
}

// back from the terminal where a sign-in was made, the page reads the sign-ins again (it stayed "Not signed in" until the panel was reopened)
{
    GLib.setenv('GROK_HOME', `${tmp}/grok`, true);
    const win = new Gtk.Window();
    const again = aiConnectionsGroup({stores}, {toast: () => {}, window: win});
    const grok = () => all(again, w => w instanceof Adw.ActionRow && w.get_title() === 'Grok')[0];
    if (!/^Not signed in/.test(grok().subtitle)) fail(`Grok before its sign-in: ${grok().subtitle}`);
    GLib.mkdir_with_parents(`${tmp}/grok`, 0o700);
    GLib.file_set_contents(`${tmp}/grok/auth.json`, '{}');
    win.notify('is-active');
    if (!/^Signed in with Grok/.test(grok().subtitle)) fail(`the page did not notice the sign-in: ${grok().subtitle}`);
    print('aiConnections: back from the terminal ok');
}
