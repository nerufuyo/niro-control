// @ts-nocheck: plain rules, tested outside GJS (tests/island/pageRules.test.js)
// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

// Which pages the open island has and how they are grouped, and what runs besides the thing it shows. No GNOME here.

/** Every page: its name, its icon and its colour. */
export const TILES = {
    music: {label: 'Music', icon: 'island-music', tint: '#ff8fb1'},
    notifications: {label: 'Notifications', icon: 'island-bell', tint: '#8fd3f0'},
    focus: {label: 'Timer', icon: 'island-timer', tint: '#f5b84b'},
    reminders: {label: 'Reminders', icon: 'island-tasks', tint: '#3ddc84'},
    calendar: {label: 'Calendar', icon: 'island-calendar', tint: '#ff6b61'},
    shelf: {label: 'Shelf', icon: 'island-shelf', tint: '#a9bccb'},
    niro: {label: 'Phones', icon: 'island-smartphone', tint: '#5fe0d0'},
    devices: {label: 'Devices', icon: 'island-headphones', tint: '#5ab0ff'},
    meeting: {label: 'Meeting', icon: 'island-meeting', tint: '#5ab0ff'},
    agents: {label: 'Agents', icon: 'island-agents', tint: '#c79bff'},
    commands: {label: 'Commands', icon: 'island-terminal-symbolic', tint: '#5fe0d0'},
    call: {label: 'Call', icon: 'island-phone', tint: '#3ddc84'},
    usage: {label: 'AI usage', icon: 'island-gauge', tint: '#d97757'},
    apps: {label: 'Screen time', icon: 'island-apps', tint: '#c79bff'},
    system: {label: 'System', icon: 'island-bolt', tint: '#5fe0d0'},
    power: {label: 'Power', icon: 'island-power', tint: '#3ddc84'},
    controls: {label: 'Controls', icon: 'island-sliders', tint: '#c3cbd4'},
};

/** The row below every page: six buttons, each for the pages that answer the same question. The pages stand in this order. */
export const GROUPS = [
    {label: 'Now', icon: 'island-music', pages: ['music', 'focus', 'meeting', 'agents', 'commands', 'call']},
    {label: 'Alerts', icon: 'island-bell', pages: ['notifications']},
    {label: 'Today', icon: 'island-calendar', pages: ['calendar', 'reminders']},
    {label: 'Shelf', icon: 'island-shelf', pages: ['shelf']},
    {label: 'Controls', icon: 'island-sliders', pages: ['controls', 'niro', 'devices', 'power']},
    {label: 'System', icon: 'island-bolt', pages: ['system', 'apps', 'usage']},
];

/** The group the page called `name` is in. */
export const groupOf = name => GROUPS.find(({pages}) => pages.includes(name));

/** Of a group's `pages` the one its button opens: something running on it first, else the one shown `last`; null with none to show. */
export function pageToOpen(pages, last) {
    const shown = pages.filter(page => page.available), running = shown.filter(page => page.relevant);
    const from = running.length ? running : shown;
    return from.find(page => page.name === last) ?? from[0] ?? null;
}

/** What runs now, the most pressing first. */
export const LIVE_ORDER = ['call', 'recording', 'meeting', 'agents', 'commands', 'music', 'focus', 'usage'];

/** What the circle of Orca's `agents` at work says: how many, and in amber once one waits for the user. */
export function agentsCount(agents) {
    const waiting = agents.filter(agent => agent.waiting).length, working = agents.length - waiting;
    const say = (count, one, more) => count ? [`${count} ${count === 1 ? one : more}`] : [];
    return {
        text: agents.length > 9 ? '9+' : String(agents.length),
        label: [...say(working, 'agent working', 'agents working'), ...say(waiting, 'agent needs you', 'agents need you')].join(', '),
        tint: waiting ? '#ff9f0a' : TILES.agents.tint,
    };
}

/** How a command ended, by its exit code as a shell has it (128 and the signal, for one ended by a signal). */
export function commandEnd(code) {
    if (code === 0)
        return {failed: false, status: 'Finished'};
    // Ctrl+C: whoever pressed it meant to.
    return code === 130 ? {failed: false, status: 'Stopped'} : {failed: true, status: 'Failed'};
}

/** How far along the `commands` still running are, 0..1: the newest that says so, else 1, as for what has no end in sight. */
export function commandsProgress(commands) {
    const percent = commands.find(run => run.ended_ms === null && run.percent !== null)?.percent;
    return percent === undefined ? 1 : percent / 100;
}

/**
 * The circles beside the island: of the `live` things all but `shown` (the one the island itself is about), at most `most` of them.
 * The first goes to the right, the second to the left, so two sit evenly; more than fit are counted on the left one (`more`).
 */
export function circlesFor(live, shown, most) {
    const rest = LIVE_ORDER.filter(name => live.includes(name) && name !== shown);
    const [right = null, left = null] = rest.slice(0, Math.max(0, most));
    return {left, right, more: most >= 2 ? Math.max(0, rest.length - 2) : 0};
}
