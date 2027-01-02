// Which number in a phone's notification is a one-time code. Every message and code here is made up.
import assert from 'node:assert/strict';
import {test} from 'node:test';

import {findCode, hideCode, withCopy} from '../../shell/island/build/src/codeRules.js';

const code = (body, title = 'Pengirim') => findCode(title, body);
const all = (expected, messages) => messages.forEach(message => assert.equal(code(message), expected, message));

test('codes in Indonesian', () => all('482913', [
    'Kode verifikasi Anda 482913. Jangan berikan kepada siapa pun.',
    'KODE VERIFIKASI: 482913. Kode berlaku 5 menit.',
    'Kode OTP Anda adalah 482913',
    'Ini kode OTP kamu 482913. Jangan kasih ke siapa pun, termasuk CS 1500123.',
    '482913 adalah kode verifikasi kamu. Hubungi 1500123 bila bukan Anda.',
    'Gunakan 482913 untuk verifikasi akun Anda.',
    'Masukkan kode 482913 untuk masuk ke akunmu.',
    'Kode masuk: 482913. Jangan bagikan kode ini, meski diminta.',
    'JANGAN BERIKAN OTP KEPADA SIAPA PUN. OTP utk transaksi Rp. 1.250.000 di TOKO ABC kartu xxxx-7736 adalah 482913.',
    'Kode OTP untuk pesanan 24123456 adalah 482913.',
    'Kode OTP transaksi: 482913',
    'Kode Akun Apple Anda adalah: 482913.',
    'Kode: 482913',
    'Kata sandi sekali pakai Anda 482913 berlaku s/d 31-12-2026 23:59 WIB',
    'Promo diskon 50% menanti! Kode OTP Anda 482913.',
    '(Jangan berikan kode ini ke siapapun) Kode verifikasi/mToken BANK Anda 482913',
]));

test('codes in English', () => all('482913', [
    'Your verification code is 482913. Do not share it.',
    '<#> 482913 is your Uber code. Never share it. FA+9qCX9VSu',
    'Use 482913 as your login code.',
    'Use verification code 482913 for Microsoft authentication.',
    'Use 482913 to verify your account.',
    'Login code: 482913. Do not give this code to anyone!',
    'Your Apple Account code is: 482913. Don’t share it with anyone.',
    'Your OTP for order 24123456 of $150.00 is 482913, valid for 10 minutes.',
    'Your one-time password is 482913 and expires on 31/12/2026.',
    'Your confirmation code is 482913',
]));

test('however it is written, it is copied as it is typed', () => {
    all('482913', [
        'Kode verifikasi WhatsApp Anda: 482-913 Jangan bagikan kode ini',
        '*482-913* adalah kode verifikasi Anda.',
        'Your Instagram login code: 482 913.',
        'G-482913 is your Google verification code.',
        'Kode verifikasi Google Anda adalah G-482913.',
        'FB-482913 is your Facebook confirmation code',
        'Kode OTP Anda "482913".',
        'Kode OTP\n\n482913\n\nBerlaku 5 menit',
    ]);
    // As Android writes it: a space that does not break, a dash of its own, marks round it.
    all('482913', ['Your login code: 482\u00a0913', 'Kode OTP Anda: 482\u2011913', 'Your verification code is \u2068482913\u2069.']);
    all('48291736', ['Your security code is 4829 1736.']);
    all('4829', ['Kode OTP Anda 4829', 'Your Gojek code is 4829. Keep it secret.']);
    // Letters are part of it.
    all('5HK2P', ['Your login code is 5HK2P.']);
    all('WD7K-48JM', ['Your security code: WD7K-48JM']);
    all('TK-48291', ['TK-48291 is your verification code']);
});

test('the title may name it, or say it', () => {
    assert.equal(code('482913', 'Kode verifikasi Anda'), '482913');
    assert.equal(code('Jangan berikan kepada siapa pun.', '482913 adalah kode OTP Anda'), '482913');
    assert.equal(code('Your code is 482913', '32665'), '482913');
    assert.equal(code('Your code is 482913', '+62 812-3456-7890'), '482913');
});

test('a year or a day is a code only where nothing else can be meant', () => {
    all('2026', ['Kode OTP Anda adalah 2026.']);
    all(null, ['Kode OTP Anda berlaku hingga 31 Desember 2026', 'Kode verifikasi berubah per 2027', 'Kode 2026', 'Kode verifikasi dikirim 20261231', 'Kode OTP berlaku 31122026']);
});

test('no amounts, phones, orders, dates or other codes', () => all(null, [
    'Transfer Rp150000 berhasil.',
    'Transfer Rp 482.913 ke REK 12345678 berhasil. Kode unik 913.',
    'Pembayaran 150000 IDR diterima. Kode transaksi 48291377.',
    'Kode OTP utk transaksi Rp 150000 telah dikirim.',
    'Your account was charged $4829. Security code not needed.',
    'Jangan berikan OTP kepada siapa pun termasuk pihak bank 1500123',
    'Do not share your OTP. Call 1500123 for help.',
    'Kode OTP telah dikirim ke nomor 08123456.',
    'Your verification code was sent to the number ending in 7736.',
    'Kode verifikasi telah dikirim ke ****7736',
    'OTP salah. Hubungi (021) 5566778.',
    'Call 0812-3456-7890 for your verification code',
    'Your code was sent to +62 812 3456 7890.',
    'Pesanan 24123456 sedang dikirim. Kode resi: 48291377',
    'OTP untuk pesanan: 24123456',
    'Order code 482913 is ready for pickup.',
    'Kode booking Anda: 482913',
    'Your confirmation code is QX7T2P for flight GA 123.',
    'Kode pembayaran Anda: 48291377. Bayar sebelum 31/12/2026 23:59.',
    'Kode pos Anda 90231', 'Your zip code 28001 is saved', 'Kode area 0411', 'Error code 50031: try again',
    'Pakai kode 12345 dan dapatkan diskon 50%!', 'Use code 2026 to get 20% off', 'Use code SAVE2026 at checkout',
    'Rapat jam 1030, tanggal 12-10-2026', 'Meeting ID: 812 3456 7890 Passcode: 482913',
    'Kode kelas: 482913', 'Kode pintu 4829', 'INV-482913 sudah lunas', 'Kodenya besok ya', 'Kode OTP 123', 'OTP 123456789',
    'Fix the verification code parser (commit 4829137)', 'Your login id 482913 is active', 'Token listrik Anda 1234 5678 9012 3456 7890',
    'Your account ending 7736 was used to sign in', 'Your order 482913 has been verified', 'Driver (B 4829 XYZ) sudah tiba. PIN 7302',
    'Masa berlaku kode OTP 1440 menit', 'Saldo Anda 482913', '', '482913',
]));

test('told to someone else, the code is left out wherever it stands', () => {
    assert.equal(hideCode('Kode Anda 482-913, atau buka contoh.id/482913.', '482913'), 'Kode Anda ••••, atau buka contoh.id/••••.');
    assert.equal(hideCode('Your login code: 482\u00a0913', '482913'), 'Your login code: ••••');
    assert.equal(hideCode('Your code: WD7K-48JM', 'WD7K-48JM'), 'Your code: ••••');
});

test('a long or hostile text is read in no time', () => {
    const start = performance.now();
    for (const piece of ['kode ', 'kode verifikasi ', '482913 ', 'A1-', 'is ', 'OTP 1234 5678 ', '*a', 'kode. '])
        findCode('x', piece.repeat(50_000));
    assert.ok(performance.now() - start < 500, `${performance.now() - start} ms`);
});

test('its button comes last, within the limit, in place of the phone\'s own', () => {
    const pressed = [], button = label => ({label, activate: () => pressed.push(label)});
    const read = button('Mark as read'), copy = value => pressed.push(`copied ${value}`);
    const buttons = withCopy([read, button('Copy "482-913"'), button('Open'), button('Delete')], '482913', copy, 3);
    assert.deepEqual(buttons.map(b => b.label), ['Mark as read', 'Open', 'Copy 482913']);
    assert.deepEqual(pressed, []);   // nothing is copied before it is pressed
    buttons.at(-1).activate();
    assert.deepEqual(pressed, ['copied 482913']);
    assert.deepEqual(withCopy([read], null, copy, 3), [read]);
});
