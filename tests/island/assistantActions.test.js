// What the assistant asks and does, with the island stubbed: the methods are taken from the build as they are.
import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';

const build = file => readFileSync(new URL(`../../shell/island/build/src/${file}`, import.meta.url), 'utf8');

test('a command\'s card takes the keyboard of an island that was opened, never of one only peeked at', () => {
    const js = build('controller.js');
    const from = js.indexOf('\n    _decide(action) {');
    const Controller = new Function('APPROVAL_MS', `return class { ${js.slice(from, js.indexOf('\n    }\n', from) + 7)} };`)(1);
    const asked = (voiceOpen, byHover) => {
        const did = [];
        Object.assign(new Controller(), {_voiceOpen: voiceOpen, _voiceByHover: byHover, _later() {},
            _askInAlert: () => did.push('alert'), _setKeyboard: on => did.push(`keyboard ${on}`)})._decide({id: 'c1', command: 'ls'});
        return did;
    };
    assert.deepEqual(asked(true, false), ['keyboard true']);
    assert.deepEqual(asked(true, true), []);             // the Enter being typed in the app would run the command
    assert.deepEqual(asked(false, true), ['alert']);
});

test('text that cannot go to its window is kept on the clipboard, and the user is told', () => {
    const code = /\n {4}write: (\([\s\S]*?\n {4}\}),\n\};/.exec(build('voice.js'))[1];
    const did = [];
    const write = new Function('St', 'Main', `return ${code};`)(
        {ClipboardType: {}, Clipboard: {get_default: () => ({set_text: (_type, text) => did.push(`clipboard: ${text}`)})}}, {notify: title => did.push(title)});
    const run = typed => write({text: 'Dear Ana'}, {closeThen: then => then(), target: 'w', writer: {write: () => typed}});
    run(true);
    assert.deepEqual(did, []);
    run(false);
    assert.deepEqual(did, ['clipboard: Dear Ana', 'The text is on the clipboard']);
});

test('a recording outlives the page it was started from: one recorder, and the page there is now hears of its end', () => {
    const js = build('pages/controls.js');
    const code = js.slice(js.indexOf('let recorder = null;'), js.indexOf('function run(command)'));
    const did = [];
    let ended;
    const Gio = {SubprocessFlags: {}, Subprocess: {new: () => { did.push('started');
        return {communicate_utf8_async: (_in, _cancel, done) => { ended = done; }, communicate_utf8_finish: () => [true, '/v.mp4\n', ''], send_signal() { ended(this, null); }}; }}};
    const [toggle, page] = new Function('Gio', 'Main', `${code}\nreturn [toggleRecording, told => { onRecording = told; }];`)(Gio, {notify: (_title, text) => did.push(text)});
    page(() => did.push('first page'));
    toggle();
    page(null);                                          // the lock screen takes it, and another comes
    page(() => did.push('second page'));
    toggle();
    assert.deepEqual(did, ['started', 'first page', 'Saved to /v.mp4', 'second page']);
});
