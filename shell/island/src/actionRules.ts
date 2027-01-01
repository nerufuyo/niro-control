// @ts-nocheck: converted from JavaScript; types are added file by file
// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

// The assistant's rules that need nothing of GNOME, kept apart so tests run them anywhere (tests/).

/** What actions run mid-way do, for the island: "Opening Files…", or how many there are. */
export function describeActions(actions = []) {
    const [first] = actions;
    if (!first)
        return 'Working…';
    // On unless the action says off.
    const turning = (name, on) => `Turning ${name} ${on === false ? 'off' : 'on'}…`;
    const what = {
        open_app: `Opening ${first.app ?? 'the app'}…`,
        open_url: 'Opening the page…',
        open_file: 'Opening the file…',
        reveal_file: 'Showing the file in Files…',
        open_folder: 'Opening the folder…',
        chrome_profile: 'Opening Chrome…',
        window: 'Moving the window…',
        arrange: 'Arranging the windows…',
        play_music: 'Playing music…',
        media: 'Controlling the music…',
        close_app: `Closing ${first.app ?? 'the app'}…`,
        volume: Number.isFinite(first.level) ? `Setting the volume to ${first.level}%…` : 'Changing the volume…',
        brightness: Number.isFinite(first.level) ? `Setting the brightness to ${first.level}%…` : 'Changing the brightness…',
        wifi: turning('Wi-Fi', first.on),
        bluetooth: turning('Bluetooth', first.on),
        dnd: turning('Do Not Disturb', first.on),
        dark_mode: turning('dark style', first.on),
        night_light: turning('Night Light', first.on),
        power_mode: 'Switching the power mode…',
        settings: 'Opening Settings…',
        add_task: 'Adding a to-do…',
        done_task: 'Ticking off the to-do…',
        remove_task: 'Removing the to-do…',
        add_event: 'Adding it to your calendar…',
        remove_event: 'Removing the event…',
        remind: 'Setting a reminder…',
        cancel_reminder: 'Cancelling the reminder…',
        focus: 'Starting the timer…',
        terminal: 'Opening a terminal…',
        run: 'Asking to run it…',
        notifications: 'Opening your notifications…',
        screenshot: 'Taking a screenshot…',
        lock: 'Locking the screen…',
        write: 'Typing it out…',
        look: 'Looking at the screen…',
        click: 'Clicking…',
        scroll: 'Scrolling…',
        press: `Pressing ${first.keys ?? 'a key'}…`,
        type_text: 'Typing…',
    }[first.type] ?? 'Working on it…';
    return actions.length > 1 ? `${what.replace(/…$/, '')} and ${actions.length - 1} more…` : what;
}

/** What island-daemon's runner wraps each command in (see tasks.rs); a command to start must use exactly this. */
export const RUN_WRAPPER = '( eval "$1" ); printf \'\\n[island-exit %d]\\n\' "$?"';
/** As root: the same, its output written to the log by the user ($2, $3) rather than root. */
export const ROOT_WRAPPER = `{ ${RUN_WRAPPER}; } 2>&1 | chroot --userspec="$2:$3" / tee -a -- "$4" >/dev/null`;

/** Whether `action` starts exactly what its card shows: `systemd-run` with Island's own options, its log in Island's
 * cache, the shown command last. Nothing else starts, even if something posed as island-daemon on the bus. */
export function runnable(action, {home, cache = `${home}/.cache`, uid, gid}) {
    const argv = action?.spawn;
    if (!Array.isArray(argv) || argv[0] !== 'systemd-run' || typeof action.command !== 'string')
        return false;
    const end = argv.indexOf('--');
    const root = !argv.slice(0, end).includes('--user');
    const logPath = new RegExp(`^${literal(`${cache}/island/runs/`)}run-[\\w-]+\\.log$`);
    if (end < 0 || argv.length !== end + (root ? 9 : 6))
        return false;
    const [bash, flag, wrapper, name, command, ...rest] = argv.slice(end + 1);
    // As root it is shown with `sudo` and runs without it; one line, with nothing hidden (see tasks.rs).
    if (root !== action.command.startsWith('sudo ') || !showsWhole(action.command, MAX_COMMAND + (root ? 5 : 0)))
        return false;
    const shown = root ? action.command.replace(/^sudo /, '') : action.command;
    if (bash !== 'bash' || flag !== '-c' || wrapper !== (root ? ROOT_WRAPPER : RUN_WRAPPER) || name !== 'island' ||
        command !== shown)
        return false;
    // As root, the output reaches the log through the user, never a file root opens in their home.
    if (root && (rest[0] !== String(uid) || rest[1] !== String(gid) || !logPath.test(rest[2])))
        return false;
    const allowed = [
        /^--user$/, /^--unit=island-run-[\w-]+$/, /^--collect$/, /^--quiet$/, /^--expand-environment=no$/, /^--property=RuntimeMaxSec=\d+$/,
        /^--setenv=(DEBIAN_FRONTEND|LANG)=[\w.-]*$/,
    ];
    // Without it systemd rewrites `${…}` in the command after it was shown.
    if (!argv.slice(1, end).includes('--expand-environment=no'))
        return false;
    return argv.slice(1, end).every(option => allowed.some(rule => rule.test(option)) ||
        pathAllowed(option, root) || (!root && option === `--working-directory=${home}`) ||
        (!root && /^--property=Standard(Output|Error)=append:/.test(option) &&
            logPath.test(option.replace(/^--property=Standard(Output|Error)=append:/, ''))));
}

// The PATH a command gets (tasks.rs `path`): the system's folders, and for the user's own commands
// the folders of their programs first (home, nvm, Homebrew…); as root, nothing the user can write.
const SYSTEM_PATH = ['/usr/local/sbin', '/usr/local/bin', '/usr/sbin', '/usr/bin', '/sbin', '/bin', '/snap/bin'];

/** A PATH option passes only as the system's folders, after the user's own absolute ones (none as root). */
function pathAllowed(option, root) {
    if (!option.startsWith('--setenv=PATH='))
        return false;
    const dirs = option.slice('--setenv=PATH='.length).split(':');
    const own = dirs.slice(0, dirs.length - SYSTEM_PATH.length);
    return dirs.slice(own.length).join(':') === SYSTEM_PATH.join(':') && (root ? !own.length
        : own.every(dir => dir.startsWith('/') && !dir.split('/').includes('..') && !dir.includes('\n')));
}

/** What a risk's badge and alert say, and the badge's icon (see `risksOf` in island-daemon), the most telling first. */
export const RISKS = {
    removes: ['island-trash', 'Removes files or apps'],
    internet: ['island-link', 'Runs a script from the web'],
    root: ['island-lock-symbolic', 'Needs your password'],
};

// The longest command a card offers (tasks.rs MAX_COMMAND), and what may not be in it: line breaks,
// control characters, and characters that hide or reorder text (all that Unicode has a renderer draw as nothing,
// but the variation selector of a coloured emoji).
const MAX_COMMAND = 400;
const HIDDEN = /(?!\ufe0f)\p{Default_Ignorable_Code_Point}|[\u2028\u2029]/u;

/** Whether `text` shows as it is, whole, on one line of at most `max` characters. */
export function showsWhole(text, max) {
    return [...text].length <= max && !HIDDEN.test(text) &&
        ![...text].some(c => c.charCodeAt(0) < 0x20 || (c.charCodeAt(0) >= 0x7f && c.charCodeAt(0) <= 0x9f));
}

// The longest address shown whole on a card and in an alert.
const MAX_LINK = 600;

/** The Run or Deny card for a web or mail address the AI wants opened; null for anything else, and for one the user
 * could not see whole. */
export function linkCard(url, id) {
    if (typeof url !== 'string' || !/^(https?|mailto):/i.test(url) || !showsWhole(url, MAX_LINK))
        return null;
    return {id, link: true, why: /^mailto:/i.test(url) ? 'Write this email?' : 'Open this link?', command: url,
        status: 'waiting'};
}

/** The card that asks, once per request, to let the AI see and use the screen. */
export function screenCard(id) {
    return {id: `screen-${id}`, link: true, screen: true, why: 'Let Island use your screen?',
        detail: 'Your AI sees it. Move the mouse to stop.', command: 'see the screen, click and type', status: 'waiting'};
}

/** Longest side of the picture the AI gets: models shrink larger ones, and their x, y would then miss. */
export const LOOK_EDGE = 1366;

/** Picture point (x, y) on the stage, `factor` stage pixels to one of the picture; null if it is off it. */
export function toStage(x, y, factor, width, height) {
    if (!Number.isFinite(x) || !Number.isFinite(y))
        return null;
    const at = [x * factor, y * factor];
    return at[0] >= 0 && at[1] >= 0 && at[0] < width && at[1] < height ? at : null;
}

const MODIFIERS = {ctrl: 0xffe3, shift: 0xffe1, alt: 0xffe9};
const KEYS = {
    return: 0xff0d, enter: 0xff0d, tab: 0xff09, escape: 0xff1b, esc: 0xff1b, backspace: 0xff08, delete: 0xffff,
    space: 0x20, left: 0xff51, up: 0xff52, right: 0xff53, down: 0xff54, home: 0xff50, end: 0xff57,
    pageup: 0xff55, pagedown: 0xff56,
    ...Object.fromEntries(Array.from({length: 12}, (_, i) => [`f${i + 1}`, 0xffbe + i])),
};

/** The keysyms `keys` ("ctrl+l", "Return") holds down in order; null for none the AI may press: Super and
 * Ctrl+Alt are the desktop's shortcuts, and Alt+F2 runs commands. */
export function keysyms(keys) {
    const parts = String(keys ?? '').toLowerCase().split('+').map(part => part.trim().replaceAll('_', ''));
    const last = parts.pop();
    const key = KEYS[last] ?? (/^[\x21-\x7e]$/.test(last) ? last.charCodeAt(0) : null);
    if (!key || !parts.every(part => Object.hasOwn(MODIFIERS, part)))
        return null;
    if (parts.includes('alt') && (parts.includes('ctrl') || last === 'f2'))
        return null;
    return [...parts.map(part => MODIFIERS[part]), key];
}

/** The line `command` is typed into a terminal as, its lines joined by `&&` (a newline would be an Enter of its
 * own); null for one the user could not see whole there, as a card would not offer it. */
export function terminalLine(command) {
    const line = command.split('\n').map(part => part.trim()).filter(Boolean).join(' && ');
    return showsWhole(line, MAX_COMMAND) ? line : null;
}

/** `text` as one line: a newline, or another control character, would be a key of its own (Enter) where it is written. */
export function oneLine(text) {
    return text.replace(/[\s\p{Cc}]+/gu, ' ').trim();
}

/** Whether a window `title` names `project` as a word of its own: "island — Terminal", not "WhatsApp" for "app". */
export function namesProject(title, project) {
    if (!project)
        return false;
    const escaped = project.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
    return new RegExp(`(^|[^\\p{L}\\p{N}_-])${escaped}($|[^\\p{L}\\p{N}_-])`, 'u').test(title);
}

/** Whether `argv` only stops one of Island's commands. */
export function stoppable(argv) {
    return Array.isArray(argv) && argv[0] === 'systemctl' &&
        (argv.length === 3 || (argv.length === 4 && argv[1] === '--user')) &&
        argv.at(-2) === 'stop' && /^island-run-[\w-]+$/.test(argv.at(-1));
}

/** `text` escaped to match itself inside a RegExp. */
const literal = text => text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

// Parts of the screen's work area, as [x, y, width, height] shares of it: where one window goes...
export const TILES = {
    left: [0, 0, 0.5, 1],
    right: [0.5, 0, 0.5, 1],
    top: [0, 0, 1, 0.5],
    bottom: [0, 0.5, 1, 0.5],
    top_left: [0, 0, 0.5, 0.5],
    top_right: [0.5, 0, 0.5, 0.5],
    bottom_left: [0, 0.5, 0.5, 0.5],
    bottom_right: [0.5, 0.5, 0.5, 0.5],
    center: [0.125, 0.1, 0.75, 0.8],
};
// ...and where several go, left to right and top to bottom.
const LAYOUTS = {
    halves: [TILES.left, TILES.right],
    rows: [TILES.top, TILES.bottom],
    quarters: [TILES.top_left, TILES.top_right, TILES.bottom_left, TILES.bottom_right],
    thirds: [[0, 0, 1 / 3, 1], [1 / 3, 0, 1 / 3, 1], [2 / 3, 0, 1 / 3, 1]],
};

/** The places for `count` windows in `layout`, or in a grid that fits them when it names none. */
export function slotsFor(layout, count) {
    if (LAYOUTS[layout])
        return LAYOUTS[layout];
    if (count <= 1)
        return [[0, 0, 1, 1]];
    if (count <= 4)
        return [LAYOUTS.halves, LAYOUTS.thirds, LAYOUTS.quarters][count - 2];
    const columns = 3;
    const rows = Math.ceil(count / columns);
    return Array.from({length: count}, (_, i) =>
        [(i % columns) / columns, Math.floor(i / columns) / rows, 1 / columns, 1 / rows]);
}

/** An action that could not be done, and why. */
export function failed(detail) {
    return {ok: false, detail};
}

// What an action returned, as {ok, detail}: nothing (or a call's reply) is done, a string says what it
// did, an {ok, detail} is taken as it is, and false, '' or null (a failed call) is not done.
export function outcomeOf(outcome) {
    if (typeof outcome?.ok === 'boolean')
        return {ok: outcome.ok, detail: typeof outcome.detail === 'string' ? outcome.detail : ''};
    if (typeof outcome === 'string' && outcome)
        return {ok: true, detail: outcome};
    return {ok: outcome === undefined || outcome === true || Array.isArray(outcome), detail: ''};
}
