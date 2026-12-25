// @ts-nocheck: plain rules, tested outside GJS (tests/island/cornerRules.test.js)
// SPDX-License-Identifier: GPL-3.0-or-later

// What the corners of the screen say (corners.ts), and the readings of /proc they share with the System page and the desktop widgets. No GNOME here.

/** Their traffic is counted again on the card under them. */
const VIRTUAL = /^(lo|docker|veth|virbr|br-|tailscale|wg|tun)/;

/** Everything received and sent since the computer started, from /proc/net/dev. */
export function netTotals(text) {
    let rx = 0, tx = 0;
    for (const row of text.split('\n').slice(2)) {
        const [name, rest] = row.split(':');
        if (!rest || VIRTUAL.test(name.trim()))
            continue;
        const fields = rest.trim().split(/\s+/).map(Number);
        rx += fields[0] || 0;
        tx += fields[8] || 0;
    }
    return {rx, tx};
}

/** The processor's time from /proc/stat, null when it cannot be read. */
export function cpuTimes(text) {
    // user nice system idle iowait irq softirq steal; the guests' time after them is part of user's.
    const fields = text.split('\n', 1)[0].trim().split(/\s+/).slice(1, 9).map(Number);
    return fields.length < 5 ? null : {idle: fields[3] + fields[4], total: fields.reduce((a, b) => a + b, 0)};
}

/** The share of it in use between two readings, 0..1; null for none. */
export function cpuLoad(before, after) {
    const total = before && after ? after.total - before.total : 0;
    return total > 0 ? Math.max(0, 1 - (after.idle - before.idle) / total) : null;
}

/** Every line of /proc/meminfo by its name, in KB. */
export const memInfo = text => Object.fromEntries([...text.matchAll(/^(\w+):\s+(\d+)/gm)].map(([, name, kb]) => [name, Number(kb)]));

/** How much memory is in use, of those: what is not available to a program that asks. */
export const memUsed = info => info.MemTotal - (info.MemAvailable ?? info.MemFree);

/** Bytes a second, as short as it gets: 512B, 80K, 1.2M. */
export function shortRate(bytes) {
    if (bytes < 1024)
        return `${Math.round(bytes)}B`;
    return bytes < 1048576 ? `${Math.round(bytes / 1024)}K` : `${(bytes / 1048576).toFixed(1)}M`;
}

/** Each AI plan's fullest limit, or for DeepSeek, which has none, the money left (its plan says it: "API · $12.34"). */
export function limitsOf(providers, {warn, critical}) {
    return (providers ?? []).flatMap(({id, name, plan, windows}) => {
        if (id === 'deepseek') {
            const money = (plan ?? '').split('· ')[1];
            return money ? [{id, name, text: money.replace(/\d+\.\d+/, amount => String(Math.round(Number(amount)))), tone: ''}] : [];
        }
        if (!windows?.length)
            return [];
        const percent = Math.round(Math.max(...windows.map(window => window.percent)));
        return [{id, name, text: `${percent}%`, tone: percent >= critical ? 'bad' : percent >= warn ? 'warn' : ''}];
    });
}

/** What the user's own program printed: a line of text, or of JSON with {text, detail, icon, tone, open}. Null for nothing to show. */
export function parseOwn(output) {
    const line = (output ?? '').trim().split('\n', 1)[0];
    let said = null;
    try {
        said = JSON.parse(line);
    } catch {
        // Plain text.
    }
    if (typeof said !== 'object' || said === null)
        said = {text: line};
    const words = (value, most) => typeof value === 'string' ? value.slice(0, most) : '';
    const text = words(said.text, 80);
    return text ? {
        text,
        detail: words(said.detail, 80),
        icon: words(said.icon, 80),
        tone: ['warn', 'bad', 'quiet'].includes(said.tone) ? said.tone : '',
        open: /^https?:\/\//.test(said.open) ? words(said.open, 2000) : '',
    } : null;
}

/** How many of `widths`, from the screen's edge inwards, fit in `room` with `gap` between them. */
export function howManyFit(widths, room, gap) {
    let used = 0;
    const over = widths.findIndex((width, i) => (used += width + (i ? gap : 0)) > room);
    return over < 0 ? widths.length : over;
}
