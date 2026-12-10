// @ts-nocheck: written for the island, which is not typed yet
// SPDX-License-Identifier: GPL-3.0-or-later

// What mood the Niro Devices page's slime is in, from what island-daemon says of the phones, kept apart from GNOME so tests run it
// anywhere (tests/). Cases, in the order they are looked at: a code open (listening: it waits for a phone), no phone yet (curious),
// phones but none here (sad), a phone whose battery is low and not charging (sleepy: it is tired too), and otherwise calm. And two
// short greetings: happy when a phone comes online, in love when one is paired.

/** A battery at or below this is low. */
export const LOW_BATTERY = 15;
/** How long a greeting lasts (ms). */
export const GREETING_MS = 4000;

/** What matters of the state, in a few facts. */
export function summarize({phones, pairing} = {}) {
    const list = Array.isArray(phones) ? phones : [];
    const online = list.filter(phone => phone?.connected);
    return {
        count: list.length,
        online: online.length,
        low: online.some(({status}) => typeof status?.battery === 'number' && status.battery <= LOW_BATTERY && !status.charging),
        pairing: Boolean(pairing),
    };
}

/** The mood that goes with the facts, when no greeting is on. */
export function baseMood(facts) {
    if (facts.pairing)
        return 'listening';
    if (facts.count === 0)
        return 'curious';
    if (!facts.online)
        return 'sad';
    return facts.low ? 'sleepy' : 'idle';
}

/** A short greeting for what just changed, or null: a phone paired (love) or one came online (happy). */
export function greetingFor(before, now) {
    if (!before)
        return null;
    if (now.count > before.count)
        return 'love';
    return now.online > before.online ? 'happy' : null;
}
