// @ts-nocheck: written for the island, which is not typed yet
// SPDX-License-Identifier: GPL-3.0-or-later

// What the Niro Devices page says of a phone, and what a Niro board's buttons do, kept apart from GNOME so tests run it anywhere (tests/).

/** Megabytes as gigabytes: "2.1" under ten, "41" from there. */
function gigabytes(mb) {
    const gb = mb / 1000;
    return gb < 9.95 ? gb.toFixed(1) : String(Math.round(gb));
}

/** "RAM 2.1 of 7.5 GB free", or null when the phone did not say. */
function free(what, amounts) {
    return Array.isArray(amounts) && amounts[1] > 0 ? `${what} ${gigabytes(amounts[0])} of ${gigabytes(amounts[1])} GB free` : null;
}

/** The line under a phone's name: whether it is here, its battery and how it is connected. */
export function phoneStatus(phone) {
    if (!phone.connected)
        return 'Offline';
    const {battery, charging, wifi, network, signal} = phone.status ?? {};
    return [
        'Online',
        typeof battery === 'number' ? `${battery}%${charging ? ' charging' : ''}` : null,
        phone.status ? wifi ? 'Wi-Fi' : network ?? 'Mobile data' : null,
        typeof signal === 'number' ? `Signal ${signal}/4` : null,
    ].filter(Boolean).join(' · ');
}

/** The line about its system; empty while it is away, or for a phone app that does not say. */
export function phoneSystem(phone) {
    if (!phone.connected)
        return '';
    const {temp, ram, storage} = phone.status ?? {};
    return [
        phone.android ? `Android ${phone.android}` : null,
        typeof temp === 'number' ? `${temp} °C` : null,
        free('RAM', ram),
        free('Storage', storage),
    ].filter(Boolean).join(' · ');
}

/** The watch picked on a phone, as its card shows it; null with none, or while the phone is away. */
export function phoneWatch(phone) {
    const watch = phone.connected ? phone.status?.watch : null;
    if (!watch?.name)
        return null;
    const battery = typeof watch.battery === 'number' ? ` · ${watch.battery}%` : '';
    return {name: watch.name, online: Boolean(watch.connected), status: watch.connected ? `Connected to ${phone.name}${battery}` : 'Not connected'};
}

/** What it plays, as "Song · Artist", or empty. */
export function phoneMedia(phone) {
    return [phone.media?.title, phone.media?.artist].filter(Boolean).join(' · ');
}

/** A notification on one line: "Chat · Budi: See you there". */
export function noteLine({app, title, text}) {
    const says = [title, text].filter(Boolean).join(': ');
    return [app, says].filter(Boolean).join(' · ').replace(/\s+/g, ' ');
}

/** What a button on a Niro board does when nothing is on its screen (UP is for talking and never comes): BOOT plays or pauses the
 * music, DOWN goes to the next song; held, BOOT starts or pauses the focus timer and DOWN goes back a song.
 * Returns `{service, method}` for island-daemon, or null for a press that means nothing. */
export function buttonCommand(id, action, pomodoroRunning) {
    if (action === 'press')
        return id === 1 ? {service: 'media', method: 'PlayPause'} : id === 2 ? {service: 'media', method: 'Next'} : null;
    if (action === 'long')
        return id === 1 ? {service: 'pomodoro', method: pomodoroRunning ? 'Pause' : 'Start'} : id === 2 ? {service: 'media', method: 'Previous'} : null;
    return null;
}
