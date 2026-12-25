import assert from 'node:assert/strict';
import {spawnSync} from 'node:child_process';
import {readFileSync} from 'node:fs';
import {test} from 'node:test';

import {cpuLoad, cpuTimes, howManyFit, limitsOf, netTotals, parseOwn, shortRate} from '../../shell/island/build/src/cornerRules.js';

test('network: the real cards are counted, what runs over them is not', () => {
    const row = (name, rx, tx) => `  ${name}: ${rx} 1 0 0 0 0 0 0 ${tx} 1 0 0 0 0 0 0`;
    const text = ['Inter-|   Receive', ' face |bytes', row('lo', 9, 9), row('enp5s0', 100, 20), row('wlp3s0', 10, 2), row('tailscale0', 50, 50), row('docker0', 7, 7)].join('\n');
    assert.deepEqual(netTotals(text), {rx: 110, tx: 22});
    assert.deepEqual(netTotals(''), {rx: 0, tx: 0});
    assert.deepEqual([512, 81920, 1258291].map(shortRate), ['512B', '80K', '1.2M']);
});

test('processor: the share in use between two readings', () => {
    const at = (busy, idle) => cpuTimes(`cpu  ${busy} 0 0 ${idle} 0 0 0 0 5 0\ncpu0 1 2 3`);
    assert.equal(cpuLoad(at(100, 900), at(125, 975)), 0.25);
    assert.equal(cpuLoad(null, at(1, 1)), null);
    assert.equal(cpuLoad(at(1, 1), at(1, 1)), null);
    assert.equal(cpuTimes(''), null);
});

test('AI: the fullest limit of each plan, DeepSeek its money, a plan with neither nothing', () => {
    const marks = {warn: 80, critical: 95};
    const said = limitsOf([{id: 'claude', name: 'Claude', windows: [{percent: 12}, {percent: 81.6}]}, {id: 'codex', name: 'ChatGPT', windows: [{percent: 96}]},
        {id: 'grok', name: 'Grok', windows: []}, {id: 'deepseek', name: 'DeepSeek', plan: 'API · $12.34', windows: []}, {id: 'deepseek', name: 'DeepSeek', plan: 'No key'}], marks);
    assert.deepEqual(said.map(({id, text, tone}) => [id, text, tone]), [['claude', '82%', 'warn'], ['codex', '96%', 'bad'], ['deepseek', '$12', '']]);
    assert.deepEqual(limitsOf(undefined, marks), []);
});

test('your own program: a line of text or of JSON, and only a web address opens', () => {
    assert.equal(parseOwn(''), null);
    assert.equal(parseOwn(null), null);
    assert.equal(parseOwn('{"detail":"no text"}'), null);
    assert.equal(parseOwn('Backup done\nsecond line').text, 'Backup done');
    assert.equal(parseOwn('42').text, '42');
    assert.deepEqual(parseOwn('{"text":"Jobs","detail":"3 left","icon":"mail-send-symbolic","tone":"warn","open":"https://example.org"}'),
        {text: 'Jobs', detail: '3 left', icon: 'mail-send-symbolic', tone: 'warn', open: 'https://example.org'});
    assert.deepEqual(parseOwn('{"text":"x","tone":"loud","open":"file:///etc/passwd","icon":5}'), {text: 'x', detail: '', icon: '', tone: '', open: ''});
});

test('your own program: one that never stops printing is cut off at its first 4096 bytes', () => {
    const [, line] = /'sh', '-c', '(.*?)', OWN/.exec(readFileSync(new URL('../../shell/island/src/corners.ts', import.meta.url), 'utf8'));
    const {stdout, error} = spawnSync('sh', ['-c', line, 'yes'], {timeout: 10000});
    assert.deepEqual([error, stdout.length], [undefined, 4096]);
});

test('what has no room goes, the innermost first', () => {
    assert.equal(howManyFit([50, 50, 50], 190, 20), 3);
    assert.equal(howManyFit([50, 50, 50], 189, 20), 2);
    assert.equal(howManyFit([50], 49, 20), 0);
    assert.equal(howManyFit([], 0, 20), 0);
});
