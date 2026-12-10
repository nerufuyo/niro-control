# niro-phone

The computer side of [Nearside](https://github.com/ramiejleh/Nearside)'s direct link, ported to Rust for Linux.
It talks to the **Niro phone app** in [`android/`](../../android) (Niro's rebranded fork of Nearside's phone
app), with no Wireless debugging needed. Licensed AGPL-3.0-or-later as a port; see [NOTICE](NOTICE).

```sh
niro-phone pair          # shows a QR code: scan it with the phone's camera, tap Pair in the Niro app; again for another phone
niro-phone list          # the paired phones: id and name
niro-phone run [ID]      # keeps the link to one open: its messages on stdout, JSON lines on stdin go to it
niro-phone forget [ID]
```

The id can be left out while one phone is paired. Example: `echo '{"t":"clip","text":"hello"}' | niro-phone run`
sets the phone's clipboard.

State lives in `~/.config/niro-control/phone/` (`key.pem`, this computer's P-256 key, and a `phone-<id>.json` with
each phone's pinned key), all mode 0600. The `phone.json` of a version that knew one phone is read too, and
becomes a `phone-<id>.json` the next time that phone is reached.

## Port status

| Phase | What | State |
|---|---|---|
| 1 | Direct link: pairing, TLS 1.3 with both keys pinned, mDNS via Avahi, framed JSON, a JSON-lines bridge | done |
| 2 | Island daemon integration, several phones at once: clipboard, notifications, phone status, now playing | done, but replies and texts |
| 3 | File transfers (kind-1 frames, `file-get` / `file-put`), photos | |
| 4 | Wireless-debugging link: the shell helper over system `adb` (pair, connect, push the helper) | |
| 5 | Phone apps in windows, calls through the computer, webcam (display protocol, video decode) | |

## The phone app and its pairing page

- `android/`: build with `./gradlew assembleDebug` (JDK 17+ and the Android SDK).
- `android/pair-page/`: the page the QR code opens, at `/pair/` on the gh-pages branch
  (`https://nerufuyo.github.io/niro-control/pair/`); `scripts/publish-rpm-repo.sh` puts it there with a release.
  Without it, plug the phone in with USB debugging on: the island's "Add a phone" opens the link on it. By hand:
  `adb shell am start -a android.intent.action.VIEW -d 'niro://pair?s=…&c=…&n=…'`.
