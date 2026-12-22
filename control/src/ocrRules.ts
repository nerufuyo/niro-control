// Finding what to hide in a screenshot from tesseract's TSV output: e-mail addresses, phone and card numbers, long keys and tokens.
// Pure (text in, boxes out) so tests can run it; niro-snip.ts runs tesseract and turns the boxes into pixelate marks.

// @ts-ignore: shell/shared is copied next to the build by `npm run build`
import {sensitiveKind} from './shared/clipboardTools.js';

export interface OcrWord {text: string; left: number; top: number; width: number; height: number; line: string}

/** The words of `tesseract <image> stdout tsv`: level 5 rows, with their position and the line they are on. */
export function parseTsv(tsv: string): OcrWord[] {
    const words: OcrWord[] = [];
    for (const row of tsv.split('\n')) {
        const c = row.split('\t');
        if (c.length < 12 || c[0] !== '5') continue;
        const text = c.slice(11).join('\t').trim();
        const [left, top, width, height] = c.slice(6, 10).map(Number);
        if (!text || ![left, top, width, height].every(Number.isFinite)) continue;
        words.push({text, left, top, width, height, line: `${c[2]}.${c[3]}.${c[4]}`});
    }
    return words;
}

const digits = (s: string) => (s.match(/\d/g) ?? []).length;
const EMAIL = /[^\s@]+@[^\s@]+\.[a-z]{2,}/i;
const WORD_SECRET = /^(?=.*\d)(?=.*[a-z])[A-Za-z0-9_\-+/=]{24,}$/;      // an API key or token: long, letters and digits mixed
const PHONE = /^\+?[\d().\- ]{8,}$/;
/** A piece of a longer number: "4242", "(555)", "123-4567", "+44" (OCR often reads the + as t), an IBAN's "DE89". */
const NUMBER_PART = /^[+t]?[\d().-]*\d[\d().-]*$|^[A-Z]{2}\d{2}$/;

export type Box = [number, number, number, number];

/** Boxes (x1, y1, x2, y2, a little padded) over the words that look private. */
export function sensitiveBoxes(words: OcrWord[], pad = 3): Box[] {
    const hit = new Set<number>();
    words.forEach((w, i) => {
        const t = w.text.replace(/^[<("'\[]+|[>)"'\],.;:]+$/g, '');
        if (EMAIL.test(t) || WORD_SECRET.test(t) || sensitiveKind(t) || (PHONE.test(t) && digits(t) >= 8) || digits(t) >= 9) hit.add(i);
    });
    // a card, bank account or phone number split by spaces ("3782 822463 10005", "+1 (555) 123-4567"): digit groups a space apart on
    // one line (wider apart they are a table's columns)
    const follows = (a: OcrWord, b: OcrWord) => b.line === a.line && b.left - a.left - a.width <= 1.5 * a.height && NUMBER_PART.test(b.text);
    for (let i = 0; i < words.length; i++) {
        if (!NUMBER_PART.test(words[i].text)) continue;
        let j = i;
        while (j + 1 < words.length && follows(words[j], words[j + 1])) j++;
        if (j > i && words.slice(i, j + 1).reduce((n, w) => n + digits(w.text), 0) >= 10) for (let k = i; k <= j; k++) hit.add(k);
        i = j;
    }
    return [...hit].sort((a, b) => a - b).map(i => {
        const w = words[i];
        return [w.left - pad, w.top - pad, w.left + w.width + pad, w.top + w.height + pad] as Box;
    });
}
