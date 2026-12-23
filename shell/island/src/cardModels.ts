// @ts-nocheck: reads the pages' own data, as they do
// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

// What each page's card says and does (drawn by cards.ts). A card: `note` (right of its name), `title`, `sub`, a large `value`, `art`
// (a cover's path), `side` buttons beside them or a `body` of its own; a `line` (a share, or [share, colour] parts) or a `seek`; and
// its foot: `foot` text, a `legend` or `segments`, and `buttons` (at most one `main`; `lit` for a switch that is on), or `sliders`. Nothing here keeps state.

import GLib from 'gi://GLib';

import {TILES, shares, weekOf} from './cardRules.js';
import * as Format from './format.js';
import {phoneStatus} from './niroDeviceRules.js';
import {plainBody} from './notifications.js';
import * as Playback from './playback.js';
import {batteryStatus} from './powerRules.js';
import {radioOn} from './pages/power.js';
import {airplaneOn} from './systemControls.js';

/** App time's parts: the most used first, the rest in the track's grey. */
const PARTS = ['#c79bff', '#5ab0ff', '#f5b84b', null];
const PROVIDER_COLORS = {claude: '#d97757', codex: '#19c3a5', grok: '#e4e7ec', agy: '#5ab0ff'};
const PEOPLE = ['#2fb5a6', '#e8743b'];
const MODES = {'power-saver': 'Saver', balanced: 'Balanced', performance: 'Fast'};
/** Hotter, or fuller, than this: worth a word. */
const HOT = 0.85;
const MAX_STEPS = 12;

const clock = ms => Format.timeOfDay(GLib.DateTime.new_from_unix_local(Math.floor(ms / 1000)));
const plural = (n, word) => `${n} ${word}${n === 1 ? '' : 's'}`;
const oneLine = text => (text ?? '').replace(/\s+/g, ' ').trim();

export const CARDS = {
    music({daemon, state, open}) {
        const now = state.nowPlaying;
        if (!Playback.hasTrack(now))
            return {title: 'Nothing is playing', sub: 'What you play shows here', foot: '', buttons: [{text: 'Open', run: open}]};
        const media = (method, ...args) => () => daemon.call('media', method, ...args);
        const playing = Playback.isPlaying(now), at = Playback.positionMs(now), length = Playback.lengthMs(now);
        const lines = state.lyrics?.status === 'synced' ? state.lyrics.lines ?? [] : [];
        const line = lines[Playback.lineIndexAt(lines, at)]?.text;
        return {
            note: length > 0 ? `-${Format.duration(length - at)}` : '',
            art: now.art_path ?? '', title: now.title, sub: now.artist || now.identity,
            seek: length > 0 ? {value: at / length, to: value => daemon.call('media', 'SetPosition', Math.round(value * now.length_us))} : undefined,
            foot: line || now.album || now.identity,
            buttons: [
                {icon: 'island-backward-symbolic', name: 'Previous', run: media('Previous')},
                {icon: playing ? 'island-pause-symbolic' : 'island-play-symbolic', name: playing ? 'Pause' : 'Play', main: true, run: media('PlayPause')},
                {icon: 'island-forward-symbolic', name: 'Next', run: media('Next')},
            ],
        };
    },

    notifications({page, open}) {
        const center = page._center, [latest] = center.notifications;
        const quiet = {icon: 'island-moon', name: center.dnd ? 'Turn Do Not Disturb off' : 'Do Not Disturb', lit: center.dnd,
            run: () => (center.dnd = !center.dnd)};
        if (!latest)
            return {title: 'All caught up', sub: center.dnd ? 'Do Not Disturb is on' : 'New alerts show here', foot: '', buttons: [quiet]};
        const count = center.notifications.length;
        // While the screen is shared, only who wrote, not what.
        const actions = page._sharing ? [] : (latest.actions ?? []).slice(0, 2);
        return {
            note: Format.ago(latest.datetime),
            title: oneLine(latest.title || latest.source?.title), sub: page._sharing ? 'Hidden while you share' : oneLine(plainBody(latest)),
            foot: count > 1 ? `${count - 1} more` : latest.source?.title,
            buttons: actions.length
                ? actions.map((action, i) => ({text: action.label, main: i === actions.length - 1, run: () => action.activate()}))
                : [quiet, {text: 'Clear', run: () => center.clearAll()}, {text: 'Open', main: true, run: () => latest.activate?.() ?? open()}],
        };
    },

    focus({page, daemon, state, open}) {
        if (page._mode === 'watch') {
            const watch = page._watch, elapsed = watch.elapsed(Format.nowMs());
            return {source: 'Stopwatch', title: watch.running ? 'Running' : elapsed ? 'Stopped' : 'Ready', sub: plural(watch.laps.length, 'lap'),
                value: Format.duration(elapsed), foot: '',
                buttons: [{text: 'Open', run: open}, {text: watch.running ? 'Stop' : elapsed ? 'Resume' : 'Start', main: true, run: () => watch.toggle(Format.nowMs())}]};
        }
        const timer = state.pomodoro ?? {phase: 'idle'}, config = state.pomodoroConfig ?? {};
        const call = (method, ...args) => () => daemon.call('pomodoro', method, ...args);
        if (timer.phase === 'idle') {
            const minutes = config.focus_minutes ?? 25;
            return {title: 'Ready to focus', sub: `Then a ${config.short_break_minutes ?? 5} min break`, value: Format.duration(minutes * 60000), line: 0,
                foot: timer.today_sessions ? `${plural(timer.today_sessions, 'session')} today` : 'None yet today',
                buttons: [{text: 'Break', run: call('StartPhase', 'short_break')}, {text: 'Start', main: true, run: call('Start')}]};
        }
        const left = page._remaining(timer), focus = timer.phase === 'focus';
        return {
            note: `Round ${Math.min(timer.completed_sessions + (focus ? 1 : 0), timer.sessions_before_long_break) || 1} of ${timer.sessions_before_long_break}`,
            title: focus ? 'Deep work' : Format.phaseName(timer.phase), sub: timer.running ? focus ? 'One thing at a time' : 'Look away for a while' : 'Paused',
            value: Format.duration(left), line: 1 - left / timer.duration_ms,
            foot: timer.running ? `Ends ${clock(timer.ends_at_ms)}` : '',
            buttons: [{text: 'End', run: call('Stop')}, {text: '+5 min', run: call('Extend', 5)},
                {text: timer.running ? 'Pause' : 'Resume', main: true, run: call(timer.running ? 'Pause' : 'Start')}],
        };
    },

    reminders({page, daemon, state, open}) {
        const tasks = state.tasks ?? [], left = tasks.filter(task => !task.done).sort((a, b) => a.id - b.id);
        const [soonest] = [...state.reminders ?? []].sort((a, b) => a.due_ms - b.due_ms);
        const foot = soonest ? `${clock(soonest.due_ms)}: ${oneLine(soonest.text)}` : left[1] ? `Next: ${oneLine(left[1].title)}` : '';
        const add = {text: 'Add', run: () => {
            open();
            page._focusNew();
        }};
        if (!left.length)
            return {title: tasks.length ? 'All done' : 'Nothing to do', sub: tasks.length ? plural(tasks.length, 'task') : 'Add what you must not forget', foot,
                buttons: [{...add, main: true}]};
        const done = tasks.length - left.length, steps = Math.min(tasks.length, MAX_STEPS), filled = Math.round(done / tasks.length * steps);
        return {
            title: oneLine(left[0].title), sub: left.length > 1 ? `${left.length - 1} more after this` : 'The last one',
            value: `${done}/${tasks.length}`, line: Array.from({length: steps}, (_, i) => [1 / steps, i < filled ? TILES.reminders.tint : null]), foot,
            buttons: [add, {text: 'Done', main: true, run: () => daemon.call('todo', 'SetDone', left[0].id, true)}],
        };
    },

    shelf({page, daemon, state, open}) {
        const files = state.shelf ?? [], copied = state.clipboard ?? [];
        const show = tab => () => {
            open();
            page.showTab(tab);
        };
        const clipboard = {text: 'Clipboard', run: show('clipboard')};
        const foot = copied.length ? `${copied.length} copied` : 'Nothing copied';
        if (!files.length)
            return {title: 'The shelf is empty', sub: 'Drag files onto the island', foot, buttons: [{text: 'From phone', run: show('phone')}, clipboard]};
        return {title: files.length === 1 ? files[0].name : plural(files.length, 'file'), sub: 'Open it to drag them out',
            value: files.length > 1 ? String(files.length) : undefined, foot,
            buttons: [{text: 'Clear', run: () => daemon.call('shelf', 'Clear')}, clipboard, {text: 'To phone', main: true, run: show('phone')}]};
    },

    calendar({page, open}) {
        const now = new Date();
        const same = (a, b) => a.toDateString() === b.toDateString();
        const show = day => () => {
            open();
            page._select(day);
        };
        const text = (day, format) => day.toLocaleDateString([], format);
        const next = page._eventsOn(now).filter(event => !event.allDay && event.start > now).sort((a, b) => a.start - b.start)[0];
        const today = page._eventsOn(now).filter(event => event.allDay)[0];
        const at = next && clock(next.start.getTime()), minutes = next && Math.round((next.start - now) / 60000);
        return {
            source: text(now, {month: 'long'}), note: `${text(now, {weekday: 'short'})} ${now.getDate()}`,
            body: {kind: 'week', data: weekOf(now, page._weekStart).map(day => ({name: text(day, {weekday: 'narrow'}), date: day.getDate(),
                label: text(day, {weekday: 'long', day: 'numeric', month: 'long'}), today: same(day, now),
                busy: page._eventsOn(day).length > 0, run: show(day)}))},
            foot: next ? `${oneLine(next.title)}  ${at}${minutes < 60 ? `, in ${plural(Math.max(1, minutes), 'minute')}` : ''}` : today ? oneLine(today.title) : 'Nothing more today',
            buttons: [{icon: 'island-plus-symbolic', name: 'Add an event', run: () => {
                show(now)();
                page._focusNew();
            }}],
        };
    },

    apps({page, open}) {
        const apps = page._stats?.today ?? [], total = apps.reduce((sum, app) => sum + app.ms, 0);
        if (!total)
            return {title: 'Today', sub: 'Counted as you use the computer', foot: '', buttons: [{text: 'Open', run: open}]};
        const parts = shares(apps.map(app => app.ms));
        return {
            note: 'Today', title: apps[0].name, sub: `${Format.hoursMinutes(apps[0].ms)}, the most`, value: Format.hoursMinutes(total),
            line: parts.map((share, i) => [share, PARTS[i]]), legend: parts.map((_share, i) => [PARTS[i], i === 3 ? 'Other' : apps[i].name]),
        };
    },

    devices({state, open}) {
        const [first, ...others] = state.system?.bluetooth ?? [];
        if (!first)
            return {title: 'No device connected', sub: 'Headphones, a mouse, a controller', foot: '', buttons: [{text: 'Open', run: open}]};
        const has = typeof first.battery === 'number';
        return {title: first.name, sub: has && first.battery <= 20 ? 'Charge it soon' : 'Connected', value: has ? `${first.battery}%` : undefined,
            line: has ? first.battery / 100 : undefined,
            foot: others.map(device => typeof device.battery === 'number' ? `${device.name} ${device.battery}%` : device.name).join(', '),
            buttons: [{text: 'Open', run: open}]};
    },

    niro({page, state, open}) {
        const phones = [...state.phones?.phones ?? []].sort((a, b) => b.connected - a.connected);
        if (!phones.length)
            return {title: 'No phone yet', sub: 'See its alerts and its screen here', foot: '', buttons: [{text: 'Pair a phone', main: true, run: open}]};
        const online = phones.filter(phone => phone.connected), [first] = online;
        return {
            note: `${online.length} connected`,
            body: {kind: 'people', data: phones.slice(0, 2).map((phone, i) => ({name: phone.name, color: PEOPLE[i],
                sub: phoneStatus(phone).replace('Online · ', '').split(' · ').slice(0, 2).join(' · ')}))},
            foot: phones.length > 2 ? `${phones.length - 2} more` : '',
            buttons: [{text: 'Open', run: open}, ...first ? [{text: first.mirroring ? 'Close screen' : 'Mirror', main: true, run: () => page._mirror(first)}] : []],
        };
    },

    usage({page, open}) {
        // The two closest to their limit, each by its fullest window.
        const plans = page._providers().map(plan => ({plan, window: [...plan.windows ?? []].sort((a, b) => b.percent - a.percent)[0]})).filter(({window}) => window)
            .sort((a, b) => b.window.percent - a.window.percent).slice(0, 2);
        if (!plans.length)
            return {title: 'No numbers yet', sub: 'They come as you use your AI', foot: ''};
        // One alone is a card as any other.
        if (plans.length === 1) {
            const [{plan, window}] = plans;
            return {title: plan.name, sub: resetsIn(window.resets_at_ms), value: `${Math.round(window.percent)}%`, line: window.percent / 100,
                foot: [plan.plan, window.label].filter(Boolean).join(', '), note: plan.updated_ms ? `Updated ${clock(plan.updated_ms)}` : '', buttons: [{text: 'Open', run: open}]};
        }
        const updated = Math.max(...plans.map(({plan}) => plan.updated_ms ?? 0));
        return {
            note: updated ? `Updated ${clock(updated)}` : '', noFoot: true,
            body: {kind: 'rows', data: plans.map(({plan, window}) => ({name: plan.name, sub: resetsIn(window.resets_at_ms), value: `${Math.round(window.percent)}%`,
                share: window.percent / 100, color: PROVIDER_COLORS[plan.id]}))},
        };
    },

    controls({page}) {
        const {_wifi: wifi, _bluetooth: bluetooth, _audio: audio, _brightness: brightness} = page;
        const {notifications, night} = page._settingsFor;
        const airplane = airplaneOn(radioOn), quiet = notifications ? !notifications.get_boolean('show-banners') : false;
        const nightOn = night?.get_boolean('night-light-enabled') ?? false;
        const switches = [
            wifi.available && {name: 'Wi-Fi', icon: 'island-wifi-symbolic', on: wifi.enabled, run: () => wifi.setEnabled(!wifi.enabled)},
            bluetooth.available && {name: 'Bluetooth', icon: 'island-bluetooth-symbolic', on: bluetooth.powered, run: () => bluetooth.setPowered(!bluetooth.powered)},
            notifications && {name: 'Quiet', icon: 'island-moon', on: quiet, run: () => notifications.set_boolean('show-banners', quiet)},
            night && {name: 'Night', icon: 'island-sunset-symbolic', on: nightOn, run: () => night.set_boolean('night-light-enabled', !nightOn)},
            audio.hasInput && {name: 'Mic', icon: audio.micMuted ? 'island-mic-off-symbolic' : 'island-mic-symbolic', on: !audio.micMuted, run: () => audio.toggleMicMuted()},
            airplane !== null && {name: 'Flight', icon: 'island-airplane-symbolic', on: airplane,
                run: () => GLib.spawn_command_line_async(`rfkill ${airplane ? 'unblock' : 'block'} all`)},
        ].filter(Boolean);
        return {
            body: {kind: 'toggles', data: switches},
            sliders: [
                {icon: audio.iconName, name: 'Volume', value: audio.muted ? 0 : audio.volume, set: value => (audio.volume = value)},
                ...brightness.available ? [{icon: 'island-sun-symbolic', name: 'Brightness', value: brightness.value, set: value => (brightness.value = value)}] : [],
            ],
        };
    },

    system({page, open}) {
        const {cpu, mem, temp} = page._cells;
        const columns = [['CPU', cpu], ['Memory', mem], ['Heat', temp]].map(([name, cell]) => {
            const number = cell.value.text;
            return {name, value: number >= 10 ? String(Math.round(number)) : number, unit: cell.unit.text, share: Math.min(1, Math.max(0, cell.meter.share || 0))};
        });
        const high = columns.filter(({share}) => share >= HOT);
        return {
            note: high.length ? `${high.map(({name}) => name).join(', ')} high` : 'All calm',
            body: {kind: 'columns', data: columns},
            foot: mem.detail.text ? `Memory ${mem.detail.text}` : '', buttons: [{text: 'Open', run: open}],
        };
    },

    power({page}) {
        const battery = page._battery, profiles = page._profiles;
        const {title, detail} = battery.available ? batteryStatus(battery) : {title: 'Plugged in', detail: 'This computer has no battery'};
        return {
            title, sub: detail, value: battery.available ? `${Math.round(battery.percent)}%` : undefined,
            line: battery.available ? battery.percent / 100 : undefined,
            segments: profiles.available ? profiles.profiles.map(name => ({text: MODES[name] ?? name, on: name === profiles.active, run: () => profiles.set(name)})) : undefined,
            buttons: [{icon: 'island-lock-symbolic', name: 'Lock', run: () => page._run('loginctl lock-session')},
                {icon: 'island-moon', name: 'Sleep', run: () => page._run('systemctl suspend')},
                {icon: 'island-power', name: 'Shut down', run: () => page._run('gnome-session-quit --power-off')}],
        };
    },

    call({page}) {
        const call = page._call;
        if (!call.active)
            return {title: 'No call', sub: 'A call shows here while it lasts', foot: ''};
        return {
            title: call.name, sub: call.video ? 'Video call' : 'On a call', value: Format.duration((GLib.get_monotonic_time() - call.since) / 1000),
            foot: call.muted ? 'You are muted' : 'They can hear you',
            buttons: [{text: call.muted ? 'Unmute' : 'Mute', run: () => call.toggleMuted()}, {text: 'Show call', main: true, run: () => page._open()}],
        };
    },

    meeting({page, daemon, open}) {
        const meeting = page._meeting;
        switch (meeting.phase) {
        case 'recording':
            return {title: 'Taking notes', sub: oneLine(meeting.lines?.at(-1)?.text) || 'Listening', value: Format.duration(Format.nowMs() - meeting.started_ms),
                foot: meeting.auto ? 'Answers questions by itself' : '', buttons: [{text: 'Open', run: open}, {text: 'End', main: true, run: () => daemon.call('meeting', 'Stop')}]};
        case 'writing':
            return {title: 'Writing the notes', sub: 'This takes a moment', foot: ''};
        case 'done':
            return {title: 'Notes are ready', sub: 'A summary and what to do', foot: '', buttons: [{text: 'Dismiss', run: () => daemon.call('meeting', 'Dismiss')}, {text: 'Read', main: true, run: open}]};
        case 'failed':
            return {title: oneLine(meeting.error), sub: oneLine(meeting.hint), foot: '', buttons: [{text: 'Try again', main: true, run: () => page._start()}]};
        default:
            return {title: 'Meeting notes', sub: 'Hears you and the computer', foot: 'Your AI reads the transcript', buttons: [{text: 'Start', main: true, run: () => page._start()}]};
        }
    },
};

function resetsIn(ms) {
    if (!ms)
        return '';
    const minutes = Math.max(1, Math.round((ms - Format.nowMs()) / 60000));
    const days = Math.floor(minutes / 1440), hours = Math.floor(minutes % 1440 / 60);
    return `resets in ${days ? `${days}d ${hours}h` : hours ? `${hours}h ${minutes % 60}m` : `${minutes}m`}`;
}
