// @ts-nocheck: written for the island, which is not typed yet
// SPDX-License-Identifier: GPL-3.0-or-later
// What counts as a game and when it is too hot, apart from GNOME so tests run it anywhere.

/** Steam games (`steam_app_<id>`, as Proton names its windows), Gamescope, and the launchers' own games. */
const GAME_ID = /^(steam_app_\d+|gamescope|net\.lutris\.|lutris\b|com\.heroicgameslauncher\.hgl\.game|.*\.exe)/i;

/** Whether a desktop app id or window class (with or without `.desktop`) is a running game. */
export function isGameId(id) {
    return GAME_ID.test(String(id ?? '').replace(/\.desktop$/, ''));
}

/** CPU or GPU degrees at which Island says so. */
export const HOT_C = 90;
/** Said again no sooner than this (ms) while it stays hot. */
export const HOT_REPEAT_MS = 5 * 60 * 1000;

/** Whether to say "hot" now: `last` is when it was last said (ms, or null). */
export function shouldWarn(temps, now, last) {
    const hottest = Math.max(0, ...temps.filter(Number.isFinite));
    return hottest >= HOT_C && (last === null || now - last >= HOT_REPEAT_MS) ? Math.round(hottest) : null;
}

/** nvidia-smi's "12, 45" (percent busy, degrees) as {busy: 0..1, temp}, or null. */
export function parseNvidia(text) {
    const [busy, temp] = String(text).trim().split('\n')[0].split(',').map(Number);
    return Number.isFinite(busy) && Number.isFinite(temp) ? {busy: busy / 100, temp} : null;
}
