// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

// What can be made of a file on the Shelf (island-daemon's Convert1), in words. Pure, so tests can run it.

type Choice = {what: string, label: string};

const size = (bytes: number) => bytes < 1_000_000 ? `${bytes / 1000} KB` : `${bytes / 1_000_000} MB`;

/** The buttons for `offers` (JSON from Convert1.Offers), and the sizes to get it under, behind "Smaller". */
export function choices(offers?: string | null): {buttons: Choice[], sizes: Choice[]} {
    const all: string[] = JSON.parse(offers ?? '[]');
    const sizes = all.filter(what => Number(what)).map(what => ({what, label: size(Number(what))}));
    const name = (what: string) => what === 'pdf' ? 'To PDF' : what === 'jpg' ? 'To JPG' : what.replace(/^join-(\d+)$/, 'Join $1 PDFs');
    // Left as it came: made by a newer island-daemon, in no words here.
    const buttons = all.filter(what => !Number(what) && name(what) !== what).map(what => ({what, label: name(what)}));
    return {buttons, sizes};
}

/** What the Shelf says while `what` is made of the file `name`. */
export function making(name: string, what: string): string {
    if (what.startsWith('join'))
        return 'Joining the PDFs…';
    return Number(what) ? `Making ${name} smaller…` : `Making a ${what.toUpperCase()} of ${name}…`;
}
