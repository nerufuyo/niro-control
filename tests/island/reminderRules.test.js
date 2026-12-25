import test from 'node:test';
import assert from 'node:assert/strict';
import {registerHooks} from 'node:module';
import {nextDue, recurrence} from '../../shell/island/build/src/reminderRules.js';

// GNOME faked: the watcher only sets GLib timeouts.
registerHooks({resolve: (spec, ctx, next) => spec === 'gi://GLib'
    ? {url: 'data:text/javascript,export default {timeout_add: () => 1, source_remove() {}}', shortCircuit: true} : next(spec, ctx)});
const {ReminderWatcher} = await import('../../shell/island/build/src/reminders.js');

test('recurring reminders: the marker ends the text, the text is shown without it', () => {
    assert.deepEqual({...recurrence('take the pill /daily'), next: undefined}, {text: 'take the pill', period: 86400000, label: 'every day', marked: 'take the pill /daily', next: undefined});
    assert.equal(recurrence('minum obat /harian').text, 'minum obat');
    assert.equal(recurrence('rapat tim /Mingguan').period, 7 * 86400000);
    assert.equal(recurrence('standup /weekdays').label, 'every weekday');
    assert.equal(recurrence('standup /harikerja').text, 'standup');
    assert.equal(recurrence('bayar listrik /bulanan').label, 'every month');
    assert.equal(recurrence('call /daily about the bill'), null);      // only at the end
    assert.equal(recurrence('plain reminder'), null);
});

const at = (y, m, d, h = 9) => new Date(y, m - 1, d, h, 0, 0).getTime();

test('recurring reminders: the next time keeps the same local hour', () => {
    const daily = recurrence('x /daily');
    assert.equal(daily.next(at(2026, 11, 21), at(2026, 11, 21, 8)), at(2026, 11, 21));       // not due yet: unchanged
    assert.equal(daily.next(at(2026, 11, 21), at(2026, 11, 21, 10)), at(2026, 11, 22));
    assert.equal(daily.next(at(2026, 11, 21), at(2026, 11, 24, 12)), at(2026, 11, 25));      // days missed: one reminder, the next day
    const weekly = recurrence('x /weekly');
    assert.equal(weekly.next(at(2026, 11, 21), at(2026, 11, 22)), at(2026, 11, 28));
});

test('recurring reminders: weekdays skip the weekend, months keep the day (or the last one)', () => {
    const wd = recurrence('x /weekdays');
    assert.equal(new Date(at(2026, 11, 20)).getDay(), 5);                                     // a Friday
    assert.equal(wd.next(at(2026, 11, 20), at(2026, 11, 20, 10)), at(2026, 11, 23));          // Friday -> Monday
    assert.equal(wd.next(at(2026, 11, 23), at(2026, 11, 23, 10)), at(2026, 11, 24));
    const mo = recurrence('x /monthly');
    assert.equal(mo.next(at(2026, 11, 15), at(2026, 11, 16)), at(2026, 12, 15));
    assert.equal(mo.next(at(2026, 1, 31), at(2026, 2, 1)), at(2026, 2, 28));                  // February has no 31st
    assert.equal(mo.next(at(2026, 12, 20), at(2026, 12, 21)), at(2027, 1, 20));               // over the year's end
    // one of the 31st goes back with its day, or it would stay on the 28th after February
    const rent = recurrence('rent /monthly', at(2026, 1, 31));
    assert.equal(rent.marked, 'rent /monthly 31');
    const later = recurrence(rent.marked, at(2026, 2, 28));
    assert.deepEqual([later.text, later.marked], ['rent', 'rent /monthly 31']);
    assert.equal(later.next(at(2026, 2, 28), at(2026, 2, 28, 10)), at(2026, 3, 31));
    assert.equal(recurrence('rent /monthly', at(2026, 1, 15)).marked, 'rent /monthly');
});

test('recurring reminders: fixed-period helper', () => {
    const day = 86400000, due = 1000 * day + 9 * 3600000;
    assert.equal(nextDue(due, due - 5, day), due);
    assert.equal(nextDue(due, due + 3 * day + 5, day), due + 4 * day);
});

test('recurring reminders: put back before the shown one goes, and kept when island-daemon will not take it back', async () => {
    for (const answer of [[2], null]) {
        const calls = [];
        const daemon = {
            state: {reminders: [{id: 1, text: 'rent /monthly', due_ms: Date.now() - 1000}]},
            connect: () => 1, disconnect() {},
            call: async (_name, method, ...args) => { calls.push([method, ...args]); return method === 'Add' ? answer : []; },
        };
        let shown;
        const watcher = new ReminderWatcher(daemon, (_item, done) => (shown = done));
        await shown();
        assert.deepEqual(calls.map(([method]) => method), answer ? ['Add', 'Dismiss'] : ['Add']);
        const [, delay, text] = calls[0];
        const day = new Date(daemon.state.reminders[0].due_ms).getDate();
        assert.equal(text, day > 28 ? `rent /monthly ${day}` : 'rent /monthly');
        assert.ok(delay > 7 * 86400000 && delay <= 32 * 86400000, `${delay} ms: past a week, within island-daemon's 32 days`);
        watcher.destroy();
    }
});
