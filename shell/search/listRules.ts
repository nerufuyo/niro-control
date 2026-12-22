// How the results are laid out and what is said round them. Pure, so node tests it.

export interface Shown {section: string; title: string; per?: number; answer?: boolean; extra?: boolean}

export const ROW = 40, HEAD = 22;
const AROUND = 60, DOCK = 72;          // the panel's field and edges; the dock and the gap over it

/** A screen twice as wide as high gets the wider panel (560 instead of 460). */
export const isWide = (width: number, height: number): boolean => width / height > 2;
export const panelWidth = (width: number, height: number): number => isWide(width, height) ? 560 : 460;
/** How far from the screen's top: higher on a laptop's HD screen, for more rows. */
export const topOf = (height: number): number => Math.round(height * (height < 900 ? 0.12 : 0.18));

/** The tallest the list gets: 7 rows on a laptop's HD screen, 9 on a taller one, 10 on an ultrawide; fewer where they would reach the dock. */
export function listCap(width: number, height: number, top: number): number {
    const rows = height < 900 ? 7 : isWide(width, height) ? 10 : 9;
    return Math.max(2 * ROW, Math.min(rows * ROW + HEAD, height - top - AROUND - DOCK));
}

/** The results in lines: a result alone, or up to `per` of them side by side (tiles, emoji, the two buttons of a question). */
export function lines(results: Shown[]): number[][] {
    const out: number[][] = [];
    results.forEach((r, i) => {
        const last = out.at(-1), per = r.per ?? 1;
        if (per > 1 && last && last.length < per && results[last[0]].per === per) last.push(i);
        else out.push([i]);
    });
    return out;
}

const NAMES: Record<string, string> = {Applications: 'Apps', Clipboard: 'Copied lately'};

/** The name over the list when it is all of one kind; of several kinds each row says where it comes from. */
export function heading(results: Shown[]): string | null {
    const section = results[0]?.section;
    return section && !results[0].answer && !results[0].extra && results.every(r => r.section === section) ? NAMES[section] ?? section : null;
}

/** A subtitle without what Enter does: the row says that at its end. */
export const brief = (subtitle = ''): string => subtitle.split(/\s+·\s+/).filter(part => part && !/^Enter /.test(part)).join('  ·  ');

/** A sum as it is written by hand: 2*pi+17 is 2 × π + 17. */
export const sumText = (sum: string): string => sum.trim().replace(/\bpi\b/gi, 'π').replace(/(?<=[\p{L}\d)!%])\s*([-+*/])\s*(?=[\p{L}\d(.])/gu, (_m, op) => ` ${({'*': '×', '/': '÷', '-': '−'} as Record<string, string>)[op] ?? op} `);

/** "5 minutes ago"; nothing when the time is not known or longer than a day ago. */
export function agoText(ms: number): string {
    const minutes = Math.floor(ms / 60000);
    if (!(ms >= 0) || minutes >= 1440) return '';
    if (minutes < 1) return 'just now';
    const n = minutes < 60 ? minutes : Math.floor(minutes / 60);
    return `${n} ${minutes < 60 ? 'minute' : 'hour'}${n === 1 ? '' : 's'} ago`;
}

/** A question as its first sentence and the rest. */
export function askText(question: string): [string, string] {
    const at = question.indexOf('?');
    return at < 0 ? [question, ''] : [question.slice(0, at + 1), question.slice(at + 1).trim()];
}

// ---- A word written wrong
const plain = (s: string) => s.toLowerCase().normalize('NFKD').replace(/[^\p{L}\d]/gu, '');
/** How a word sounds, roughly: its first letter, then its consonants, each once. "blutut" and "bluetooth" are the same. */
const sound = (s: string) => (s[0] ?? '') + s.slice(1).replace(/[aeiouyh]/g, '').replace(/(.)\1+/g, '$1');

/** How many letters to change, add or leave out to make `a` into `b` (two swapped letters count once). */
export function distance(a: string, b: string): number {
    let before: number[] = [], last = Array.from({length: b.length + 1}, (_, j) => j);
    for (let i = 1; i <= a.length; i++) {
        const row = [i];
        for (let j = 1; j <= b.length; j++) {
            row[j] = Math.min(last[j] + 1, row[j - 1] + 1, last[j - 1] + (a[i - 1] === b[j - 1] ? 0 : 1));
            if (i > 1 && j > 1 && a[i - 1] === b[j - 2] && a[i - 2] === b[j - 1]) row[j] = Math.min(row[j], before[j - 2] + 1);
        }
        [before, last] = [last, row];
    }
    return last[b.length];
}

/** Which of `choices` (each by its names) `query` was most likely meant to be, or -1: at most one letter in three wrong, or the same sound. */
export function nearest(query: string, choices: string[][]): number {
    const q = plain(query);
    if (q.length < 3) return -1;
    let best = -1, least = Infinity;
    choices.forEach((names, i) => {
        for (const name of names.flatMap(n => [n, ...n.split(/\s+/)]).map(plain)) {
            if (name.length < 3 || Math.abs(name.length - q.length) > 4) continue;
            const wrong = distance(q, name) / Math.max(q.length, name.length);
            const off = wrong <= 0.34 ? wrong : sound(q).length > 2 && sound(q) === sound(name) ? 0.35 : Infinity;
            if (off < least) { least = off; best = i; }
        }
    });
    return best;
}
