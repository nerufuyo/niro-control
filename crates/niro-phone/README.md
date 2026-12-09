# niro-phone

The computer side of [Nearside](https://github.com/ramiejleh/Nearside)'s direct link, ported to Rust for Linux.
It talks to the **Niro phone app** in [`android/`](../../android) (Niro's rebranded fork of Nearside's phone
app), with no Wireless debugging needed. Licensed AGPL-3.0-or-later as a port; see [NOTICE](NOTICE).

```sh
niro-phone pair     # shows a QR code: scan it with the phone's camera, tap Pair in the Niro app
niro-phone run      # keeps the link open: phone messages on stdout, JSON lines on stdin go to the phone
niro-phone forget
```

Example: `echo '{"t":"clip","text":"hello"}' | niro-phone run` sets the phone's clipboard.

State lives in `~/.config/niro-control/phone/` (`key.pem`, this computer's P-256 key, and `phone.json`, the
pinned phone key), both mode 0600.

## Port status

| Phase | What | State |
|---|---|---|
| 1 | Direct link: pairing, TLS 1.3 with both keys pinned, mDNS via Avahi, framed JSON, a JSON-lines bridge | done |
| 2 | Island daemon integration: clipboard, notifications (with replies), phone status, texts, now playing | next |
| 3 | File transfers (kind-1 frames, `file-get` / `file-put`), photos | |
| 4 | Wireless-debugging link: the shell helper over system `adb` (pair, connect, push the helper) | |
| 5 | Phone apps in windows, calls through the computer, webcam (display protocol, video decode) | |

## The phone app and its pairing page

- `android/`: build with `./gradlew assembleDebug` (JDK 17+ and the Android SDK).
- `android/pair-page/`: the page the QR code opens; it belongs at `/pair/` on the gh-pages branch
  (`https://nerufuyo.github.io/niro-control/pair/`). Until then, open the link on the phone with
  `adb shell am start -a android.intent.action.VIEW -d 'niro://pair?s=…&c=…&n=…'`.
