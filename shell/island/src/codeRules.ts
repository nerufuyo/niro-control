// SPDX-License-Identifier: GPL-3.0-or-later

// The one-time code in a phone's notification, in Indonesian or English, kept apart from GNOME so tests run it anywhere (tests/).
// It would rather miss a code than offer an amount, a phone number or an order as one: a number counts only when a word for a
// code is tied to it in the same sentence.

type Button = {label: string; activate: () => void};

/** Longer texts are cut here: a code comes early, and the text is another device's. */
const MAX_TEXT = 1000;
/** From a word for a code to the code: with "is" or ":" before it, and without. */
const LINKED = 120;
const NEAR = 40;

const word = (words: string) => `(?<![\\p{L}\\p{N}])(?:${words})(?![\\p{L}\\p{N}])`;
const words = (list: string, flags = 'iu') => new RegExp(word(list), flags);

/** Digits (also in two halves), digits after a few capitals ("G-482913"), or capitals and digits mixed; never a piece of something longer. */
const NUMBER = new RegExp('(?<![\\p{L}\\p{N}_@#*•$€£¥+=%&]|[\\p{L}\\p{N}][-–./:,]|\\p{N} )' +
    '(?:\\d{3}[ -]\\d{3}|\\d{4}[ -]\\d{4}|[A-Z]{1,3}-\\d{4,8}|\\d{4,8}|(?=[A-Z-]*\\d)(?=[\\d-]*[A-Z])(?:[A-Z\\d]{3,4}-[A-Z\\d]{3,4}|[A-Z\\d]{5,8}))' +
    '(?![\\p{L}\\p{N}_@%*•]|[-–/][\\p{L}\\p{N}]|[.,:]\\p{N}| \\p{N})', 'gu');

/** Says by itself that a one-time code is meant. */
const KINDS = 'verification|verify|security|log[- ]?in|sign[- ]?in|access|authenti\\p{L}+|authori\\p{L}+|activation|reset|recovery|two[- ]factor|2fa|temporary|one[- ]time';
const SURE = word(`otp|(?:${KINDS}) (?:code|pass ?code|password|pin|number)|one[- ]time (?:security|verification) code|` +
    'kode (?:verifikasi|otp|otentikasi|autentikasi|keamanan|masuk|log[- ]?in|akses|aktivasi|rahasia|reset|pemulihan|otorisasi|pendaftaran|registrasi|sekali pakai)|' +
    '(?:kata sandi|sandi|password|pin) sekali pakai');
/** Any code: asks for more (see `tied`). */
const ANY = word('code|kode|pass ?code');
/** What makes any code another kind: a postcode, an order, a discount. */
const OTHER = words('pos|postal|post|zip|area|wilayah|negara|country|dial|promo\\p{L}*|voucher|kupon|coupon|diskon|discount|gift|hadiah|referral|undangan|invit\\p{L}+|' +
    'booking|pemesanan|pesanan|order|reserv\\p{L}+|tiket|ticket|resi|tracking|kurir|paket|pengambilan|pickup|bayar|pembayaran|payment|billing|tagihan|invoice|unik|bank|cabang|toko|agen|' +
    'transaksi|transaction|barang|produk|product|item|sku|model|error|status|exit|http|qr|bar|source|warna|saham|kelas|class|pintu|gerbang|gate|door|wi-?fi|member|pelanggan|customer');
const PROMO = /(?<!\p{L})(?:promo\p{L}*|diskon|discount|cashback|voucher|kupon|coupon|gratis ongkir|free shipping|flash sale|hemat)(?!\p{L})|%\s*off/iu;
/** A call to dial into: its numbers are no codes to sign in with. */
const MEETING = /meeting id|id rapat|zoom\.us|webex|dial[- ]in|join (?:the )?meeting/i;
const YOURS = words('your|anda|kamu|kamu\\p{L}*');
const SIGNING_IN = words('verif\\p{L}*|log[- ]?in|sign[- ]?in|masuk|[ao]uten?ti\\p{L}*|otentik\\p{L}*|2fa|keamanan|security|akun|account|akses|access|aktiv\\p{L}*|activat\\p{L}*|' +
    'confirm\\p{L}*|konfirmasi|reset|daftar|register');
const WARNING = words('jangan|jgn|never|do not|don[\'’]?t|dilarang|tidak|tdk|waspada|hati-hati');

/** Right before a number, it is money, a phone, a card, a date or where something went. */
const NOT_A_CODE = new RegExp(word('rp|idr|usd|sgd|myr|eur|us|nomor|nomer|no|num|number|hubungi|call|telp|telepon|telpon|tlp|phone|ponsel|hp|wa|sms|ext|fax|akhiran|berakhiran|ending(?: in| with)?|ends (?:in|with)|' +
    'kartu|card|total|sebesar|senilai|sejumlah|saldo|balance|harga|seharga|jumlah|nominal|amount|tahun|year|sejak|since|tanggal|tgl|date|pukul|jam|hingga|sampai|s/d|until|till|ke|to|di|at|januari|january|februari|february|' +
    'maret|march|april|mei|may|juni|june|juli|july|agustus|august|september|oktober|october|november|desember|december|jan|feb|mar|apr|jun|jul|agu|aug|sep|okt|oct|nov|des|dec') + '[ :.]*$', 'iu');
/** The same for what has a number of its own, unless a sure word introduces it ("Kode OTP transaksi: 482913"). */
const ITS_NUMBER = new RegExp(word('pesanan|pemesanan|order|booking|reservasi|reservation|invoice|inv|faktur|tagihan|bill|resi|tracking|transaksi|transaction|trx|trf|ref|referensi|reference|id|tiket|ticket|case|' +
    'rekening|rek|account|acct|akun|bayar|pembayaran|payment|va|versi|version|build|commit|issue') + '(?: (?:anda|kamu|number|nomor|no|id))?[ :.#-]*$', 'iu');
const PREPOSITION = words('untuk|utk|for|of|dari|from|dengan|with');
/** Right after a number, it counts something. */
const COUNTED = new RegExp('^ ?(?:%|(?:rb|ribu|jt|juta|rupiah|idr|usdt?|dolar|dollars?|poin|points?|koin|coins?|menit|mnt|minutes?|mins?|jam|hours?|hrs?|detik|seconds?|secs?|hari|days?|kali|times|orang|people|' +
    'km|m|kg|gr?|gb|mb|kb|wib|wita|wit|am|pm)(?![\\p{L}\\p{N}]))', 'iu');

/** A sentence's end; the point of "Rp. 150.000" or "No. 12" is none. */
const SENTENCE_END = /(?<!(?<!\p{L})(?:rp|no|pt|tgl|utk|jl|bpk|yth|sdr|dr|mr|mrs|inc|co|ltd|tbk))[.!?]+(?=\s)/giu;
/** Right before a code: it is introduced. */
const IS = /(?<!\p{L})(?:is|adalah|ialah|yaitu)[\s:="'“(]*$/iu;
const COLON = /(?:[:=]|\n)["'“(\s]*$/u;
/** Right after one: what it is follows. */
const IS_WHAT = /^["'”)]*\s*(?:is|adalah|ialah|merupakan|as|sebagai|untuk|for|[-–—:=])\s(.{1,70})/isu;
/** "Use 482913 to verify your account" names no code. */
const USE = words('use|enter|type|gunakan|masukkan|masukan|ketik|ketikkan');

/** A four-digit year, or a day written in eight digits: a code only where nothing else can be meant. */
const DATE = /^(?:(?:19|20)\d\d|(?:19|20)\d\d(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])|(?:0[1-9]|[12]\d|3[01])(?:0[1-9]|1[0-2])(?:19|20)\d\d)$/;

/** The last match of `pattern` in `text`: [where it starts, where it ends], or null. */
function last(text: string, pattern: string): [number, number] | null {
    const found = [...text.matchAll(new RegExp(pattern, 'giu'))].at(-1);
    return found ? [found.index, found.index + found[0].length] : null;
}

/** How surely a word for a code is tied to the number between `before` and `after` (its own sentence's): 0 is best, null is not at all. */
function tied(before: string, after: string, raw: string): number | null {
    const digits = /^[\d -]+$|^(?:G|FB)-/.test(raw), date = DATE.test(raw);
    if (NOT_A_CODE.test(before) || COUNTED.test(after))
        return null;
    const itsNumber = ITS_NUMBER.test(before);

    // "482913 is your verification code"
    const what = itsNumber ? undefined : IS_WHAT.exec(after)?.[1];
    if (what && new RegExp(SURE, 'iu').test(what))
        return 0;
    const sentence = before + after;
    if (what && digits && !date && new RegExp(ANY, 'iu').test(what) && !OTHER.test(what) && (YOURS.test(what) || SIGNING_IN.test(what)))
        return 3;
    if (digits && !date && !itsNumber && new RegExp(`${USE.source}\\s*$`, 'iu').test(before) && SIGNING_IN.test(after) && !OTHER.test(after))
        return 4;

    // "Your verification code is 482913", "Kode OTP Anda: 482913"
    const sure = last(before, SURE), any = sure ?? last(before, ANY);
    if (!any)
        return null;
    const gap = before.slice(any[1]);
    const is = IS.test(gap), linked = is || COLON.test(gap);
    if (gap.length > (linked ? LINKED : NEAR) || (!linked && (date || WARNING.test(before.slice(before.lastIndexOf(')', any[0]) + 1)))))
        return null;
    if (itsNumber && !(sure && (is || (linked && !PREPOSITION.test(gap)))))
        return null;
    if (sure) {
        // Capitals and digits are other things too (a booking, a product): only right after the words.
        if (!digits && !linked && !/^\s*(?:(?:anda|kamu|your)\s*)?$/iu.test(gap))
            return null;
        return is ? 0 : linked ? 1 : 2;
    }
    const bare = linked && !/[\p{L}\p{N}]/u.test(gap.replace(IS, ''));
    return digits && !date && !OTHER.test(before.slice(Math.max(0, any[0] - 25))) && (bare || YOURS.test(before) || SIGNING_IN.test(sentence)) ? 5 : null;
}

/** The one-time code in a notification's `title` and `body` as it is typed, or null: "482-913" is 482913, and "G-482913" too (the
 * page that asks says the "G-" itself). */
export function findCode(title: string, body: string): string | null {
    // Android's own spaces, dashes and marks for the direction of the text, as plain ones. WhatsApp's *bold* is no part of a code;
    // "*1234" and "**** 1234" (a card) stay.
    const text = `${title}\n${body}`.slice(0, MAX_TEXT).replace(/[\u00a0\u2007-\u200f\u202a-\u202f\u2066-\u2069]/g, ' ').replace(/[\u2010-\u2013]/g, '-').replace(/(?<![*_\p{L}\p{N}])([*_])([\p{L}\p{N} -]{4,11})\1(?![*_\p{L}\p{N}])/gu, ' $2 ');
    if (MEETING.test(text))
        return null;
    let best: string | null = null, rank = PROMO.test(text) ? 3 : Infinity;   // where something is on sale, only the sure ones count
    for (const {0: raw, index} of text.matchAll(NUMBER)) {
        const end = index + raw.length;
        const start = [...text.slice(0, index).matchAll(SENTENCE_END)].at(-1);
        const stop = text.slice(end).search(/[.!?](?:\s|$)|\n/u);
        const sure = tied(text.slice(start ? start.index + start[0].length : 0, index), text.slice(end, stop < 0 ? undefined : end + stop), raw);
        if (sure !== null && sure < rank)
            [best, rank] = [raw, sure];
    }
    return best && /^(?:(?:G|FB)-)?[\d -]+$/.test(best) ? best.replace(/^(?:G|FB)-|[ -]/g, '') : best;
}

/** `text` without `code`, however often and however spaced ("482-913", and 482913 again in a link). */
export function hideCode(text: string, code: string): string {
    return text.replace(new RegExp([...code.replace('-', '')].join('[\\s\\u2007-\\u200f\\u2010-\\u2013\\u202a-\\u202f\\u2066-\\u2069-]?'), 'g'), '••••');
}

/** A notification's first `max` buttons; with a code, the last of them copies it. A button the phone made for that code
 * ("Copy 482913") gives way: it would copy on the phone, whose clipboard comes back here, into the history. */
export function withCopy(buttons: Button[], code: string | null, copy: (code: string) => void, max: number): Button[] {
    if (!code)
        return buttons.slice(0, max);
    const own = buttons.filter(({label}) => hideCode(label ?? '', code) === (label ?? ''));
    return [...own.slice(0, max - 1), {label: `Copy ${code}`, activate: () => copy(code)}];
}
