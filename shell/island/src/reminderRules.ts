// @ts-nocheck: converted from JavaScript; types are added file by file
// Recurring reminders: a reminder whose text ends in /daily, /weekdays, /weekly or /monthly (/harian, /harikerja, /mingguan, /bulanan)
// comes back after it was shown. Kept apart from GJS so tests run it anywhere (tests/).

const DAY_MS = 86400000;
const plusDays = (ms, n) => { const d = new Date(ms); d.setDate(d.getDate() + n); return d.getTime(); };
/** The next `day` of a month after `ms`, at the same hour; its last one in a month too short. */
const nextMonthday = (ms, day) => {
    const d = new Date(ms);
    for (let month = d.getMonth(); ; month++) {
        const last = new Date(d.getFullYear(), month + 1, 0).getDate();
        const t = new Date(d.getFullYear(), month, Math.min(day, last), d.getHours(), d.getMinutes(), d.getSeconds()).getTime();
        if (t > ms) return t;
    }
};
const nextWeekday = (ms) => { let t = plusDays(ms, 1); while ([0, 6].includes(new Date(t).getDay())) t = plusDays(t, 1); return t; };

const RULES = [
    {re: /\s*\/(?:daily|harian|setiap hari)\s*$/i, period: DAY_MS, label: 'every day', step: ms => plusDays(ms, 1)},
    {re: /\s*\/(?:weekdays|hari ?kerja)\s*$/i, period: null, label: 'every weekday', step: nextWeekday},
    {re: /\s*\/(?:weekly|mingguan|setiap minggu)\s*$/i, period: 7 * DAY_MS, label: 'every week', step: ms => plusDays(ms, 7)},
    {re: /\s*\/(?:monthly|bulanan|setiap bulan)(?:\s+(\d{1,2}))?\s*$/i, period: null, label: 'every month', step: nextMonthday},
];

/**
 * The reminder as it is shown (without the marker) and how it repeats, or null when it does not. `next(due, now)` is its next time after
 * `now`; `marked` is the text it is put back with. It was `due` then: a monthly one of the 29th to the 31st takes its day along
 * ("/monthly 31"), which would be lost with the first short month.
 */
export function recurrence(text, due = NaN) {
    for (const rule of RULES) {
        const found = rule.re.exec(text);
        if (found) {
            const dayOf = ms => Number(found[1]) || new Date(ms).getDate();
            return {
                text: text.replace(rule.re, '').trim(), period: rule.period, label: rule.label,
                marked: text.trim() + (rule.step === nextMonthday && !found[1] && dayOf(due) > 28 ? ` ${dayOf(due)}` : ''),
                // the same local hour on the next day that fits: one reminder for several missed days, not one per day
                next: (due, now) => { let t = due; while (t <= now) t = rule.step(t, dayOf(due)); return t; },
            };
        }
    }
    return null;
}

/** The next time after `now` at the same hour for a fixed period: kept for callers that count in plain milliseconds. */
export function nextDue(due, now, period) {
    if (due > now)
        return due;
    return due + Math.ceil((now - due + 1) / period) * period;
}
