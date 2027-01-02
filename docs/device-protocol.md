# Niro Device protocol (draft)

How a Niro Device (an ESP32-S3 assistant with a screen, a microphone, a speaker and buttons) pairs with one
user's Niro and talks to it. **Built and tested against firmware code on a PC; not yet run on the board.** Open decisions are marked **[open]**.

## Goals

- One device belongs to one Niro (one desktop account). Another user cannot use it, and the device cannot
  reach another user's Niro, even on the same network.
- Pairing with a short code the user reads on the island and types on the device.
- Same Wi-Fi first (this document); the same messages later over USB serial.
- The AI, speech recognition and keys stay on the PC. The device holds no provider key.
- Ask and answer (voice in, text and audio out), notifications, and a status face on the screen.

## Roles

| | Role |
|---|---|
| `island-daemon` | Server. Listens on the LAN, advertises over mDNS, owns pairing, the device list and every answer. |
| Device | Client. Finds the daemon, pairs once, then reconnects by itself. |

The daemon is the server because it is the one holding secrets, and because a PC has a stable identity
(`daemon_id`) while a device only has a MAC.

## Discovery

The daemon advertises `_niro-device._tcp` with TXT records:

| Key | Value |
|---|---|
| `id` | `daemon_id`: 16 random bytes, hex, made once and kept in the daemon's store |
| `v` | protocol version, `1` |
| `pair` | `1` only while a pairing code is active, else `0` |

A paired device looks for its stored `id`. An unpaired one lists daemons with `pair=1`. mDNS never carries a
secret, only who to talk to.

The record names the computer as Avahi calls it (`fedora.local`). Avahi takes another name when one on the network
has it already, and forgets everything when it restarts: the daemon announces itself again after both.

## Pairing

1. In the control panel or the island the user presses **Add a device**. The daemon makes a code of 6 digits,
   shows it, sets `pair=1`, and keeps it for 2 minutes.
2. On the device the user types the code (buttons or the screen).
3. Device and daemon run **SRP-6a** with the code as the password. The code is never sent and cannot be
   guessed offline from a recording of the exchange. Why SRP: ESP-IDF ships it (`esp_srp`, the same code
   as protocomm security 2), so the firmware needs no hand-written cryptography.
   - The **device is the SRP server**, because `esp_srp` has no client side: it makes a salt and a
     verifier from the code the user typed. The **daemon is the SRP client**: it knows the code from the island.
     (After pairing the network roles are as before: the daemon listens and the device connects.)
   - Parameters, as `esp_srp` fixes them: the 3072-bit group with `g = 5`, SHA-512, `x = H(salt | H("niro-device:" code))`,
     `u = H(PAD(A) | PAD(B))` padded to 384 bytes, `K = H(S)` (64 bytes), `S` at its minimal length (tested against `esp_srp.c` itself over 1200 sessions).
   - The device makes the salt whole (16 bytes) and the verifier from it, and gives both to `esp_srp`
     (`firmware/niro-device/main/srp_device.c`): `esp_srp_srv_pubkey` makes its own salt at minimal length, so one
     salt in 256 is 15 bytes long where the code reads 16, and the pairing then fails by chance.
   - The `srp` crate disagrees with `esp_srp` on `u` (unpadded), on the key (raw `S`) and on the proofs, so the
     daemon uses only its arithmetic and follows `esp_srp.c` for the rest (`device/srp.rs`). The proofs M1 and M2 are
     not used: both sides hold `K`, and step 4 confirms it.
4. Both prove they hold `K` with `HMAC-SHA256(K, "device" | A | B)` and `HMAC-SHA256(K, "daemon" | A | B)`. Then
   they exchange the long-term material, sealed with `K`:
   - the daemon sends its `daemon_id` and a 32-byte `device_key` made for this device;
   - the device sends its `device_id` (the MAC, for display only) and a name.
5. The island asks the user to confirm ("Add *Niro Device 9D34*?"). Without it nothing is stored.
6. The daemon stores `{device_id, name, device_key, paired_at}` under the user's data directory
   (`~/.local/share/island/devices.json`, mode `0600`). The device stores `{daemon_id, device_key}` in NVS.

Limits: 5 wrong attempts end the code. One active code per daemon. A code works once.
The daemon refuses a device it already knows without a new pairing.

Unpair: either side forgets the key. The daemon's `Forget(device_id)` also closes its connection.

## Connection

Plain TCP on a port the daemon picks (advertised with the mDNS service). A frame is a 2-byte big-endian length
and that many bytes. (WebSocket was dropped: its handshake needs SHA-1 and a library, and every frame is
sealed anyway. The same frames can run over a USB serial cable later.) TLS is not used either: there is no
certificate a LAN device could check.

1. Device sends `hello` `{v, device_id, nonce}` (clear JSON, `nonce` is 16 random bytes in hex).
2. If the device is not paired the daemon closes the connection and answers nothing. Otherwise it answers
   `challenge` `{daemon_id, nonce}`.
3. Both derive `HKDF-SHA256(ikm = device_key, salt = nonce_device | nonce_daemon)` into three keys, one per
   direction (`niro-device v1 d2s` and `s2d`) and one for the MAC (`mac`).
4. Device sends `auth` `{mac = HMAC-SHA256(mac_key, "device" | nonce_daemon)}`; the daemon checks it in
   constant time and answers `ready` `{mac = HMAC-SHA256(mac_key, "daemon" | nonce_device)}`.
5. From here every frame is ChaCha20-Poly1305 over `[type][data]` (`0` JSON control message, `1` audio, `2` firmware),
   with a 64-bit counter as the nonce, one counter per direction. A frame that is changed, repeated,
   dropped or reordered fails to open and the connection ends.

Limits: a handshake frame is at most 512 bytes and a sealed one carries at most 16 KiB; a larger length is
refused before any of it is read. The daemon gives a handshake a few seconds, and refuses addresses that are
not on a local network.

## Messages

JSON text frames for control; binary frames for audio. `t` is the type.

### Device to daemon

| `t` | Fields | Meaning |
|---|---|---|
| `listen.start` | `lang`, `codec`, `rate: 16000`, `mode` | With `mode: "wake"` the device is waiting for the keyword "Momo Niro" (only when its `config` has `wake: true`): it sends its microphone until `listen.stop`, never while its speaker is talking, and the daemon listens for the name as the audio comes (`device/spot.rs`: a small network made for it, which also hears it over other talk or music). The name is answered with `face listening` at once, something close to it with `face curious` for 1.5 s. What is said next, in the same breath or within 6 s, is the question, until 0.8 s of quiet or 10 s; it then goes the way of one asked by button. Nothing is kept, unless the user holds VOL− for a lesson they asked for (`StartLesson` in `island-dbus-api.md`). Without `mode`: the user asked (hold UP). Audio frames follow. `codec` is `adpcm` (what the firmware sends: IMA ADPCM, 4 bits a sample, 20 ms = 163 bytes a frame, 64 kbit/s; the frame is a 3-byte header, the predictor and the step index, then the samples; `device/adpcm.rs` and `firmware/niro-device/main/adpcm.c` are the same code and are tested against each other) or `pcm` (16-bit little-endian samples, 640 bytes a frame); `opus` may come later. |
| `listen.stop` | | The user let go (or 15 s passed). The daemon turns the audio into words (whisper), asks the assistant and sends `face`, `stt` and `answer`. A tap under a third of a second is answered "I did not catch that". One question at a time per connection; the longest is 30 s. |
| *(binary)* | PCM (or Opus) frame, 20 ms | Audio, only between `listen.start` and `listen.stop`. |
| `button` | `id`, `action: press\|long` | BOOT (1) and DOWN (2) with nothing on the screen (UP, 0, is for talking). The daemon raises `Devices1.Button`; the island plays or skips the music, or starts the focus timer. |
| `status` | `battery`, `charging`, `temp_c`, `rssi`, `fw` | Every 30 s and when something changes. `battery` is 0 to 100, or 255 when none is fitted (the firmware's default). `temp_c` is the chip's own temperature. |
| `ack` | `id` | A notification was shown or dismissed. |
| `update` | `state`, `percent`, `error` | How an update goes: `ready` (send it), `writing` every 5 %, `done` (it restarts now), `failed` with the `error`. |
| `ping` | | Keep-alive, every 15 s. |

### Daemon to device

| `t` | Fields | Meaning |
|---|---|---|
| `stt` | `text`, `final` | What was heard, as it is recognised. |
| `answer` | `id`, `text`, `done`, `audio` | The AI's reply. Today one message with `done: true`, cut to 400 characters and 800 escaped bytes (the device's receive buffer is 1024 bytes: a larger frame ends the connection); a cut answer ends in an ellipsis. |
| *(binary)* | ADPCM frame, 20 ms, 16 kHz | Spoken reply (espeak-ng on the PC, in the device's language), after an `answer` with `audio: true`; the device plays each frame as it arrives, which also paces the daemon. |
| `audio.end` | | The speech is over. |
| `update` | `size` | New firmware waits, `size` bytes. After the device's `ready` it follows in binary frames of type `2`, 1024 bytes each. |
| `notify` | `id`, `kind`, `title`, `body`, `urgent`, `expire_ms`, `from`, `ago` | An alert. `kind`: `agent`, `reminder`, `meeting`, `battery`, `system`. For an AI `title` is its session's name, `body` what it said or asks, `from` (left out when empty) the AI and its project, and `id` is the same for one session, whatever it reports. With `ago` (seconds) it was told before, or came while the user is not to be disturbed: the device only puts it on its page of AI sessions. The whole message fits in 1024 bytes. |
| `face` | `name` | The mood of the mascot, a slime (see `firmware/niro-device/MASCOT.md`): `idle`, `listening`, `thinking`, `speaking`, `happy`, `alert`, `sleepy`, `sad`, `curious`, `love`. The device also has moods of its own for what it is doing (waking, searching for Wi-Fi). While an answer or a notification is on its screen a mood is let go, so that the words can be read; but `listening` closes either, and `thinking` an answer (firmware 0.8.0). |
| `config` | `volume`, `brightness`, `language`, `wake`, `turn`, `dim_after_s`, `dim_to`, `page_s` | Set by the user on the Niro Devices page (`Devices1.SetConfig`, `SetWake` and `SetScreen`), kept by the daemon and sent when the device connects and when they change. The device applies the volume (0 is mute) and the backlight; from 0.5.0 on also `turn` (the picture's quarter turns clockwise, 0 to 3, which it remembers itself), `dim_after_s` and `dim_to` (after so many seconds without news or a button, that percentage of the brightness is left) and `page_s` (after so many seconds a page gives way to Home). 0 seconds is never. |
| `info` | `now`, `next`, `ai`, `music`, `timer` | What the device's own pages show, every 5 s (`device/info.rs`). `now` is the PC's local time in seconds since 1970 as if it were UTC; `next` up to three of `title`, `when` (Island's own events and reminders, in words); `ai` up to three of `name`, `percent`, `resets`; `music` (`title`, `artist`, `playing`, `position`, `length`) and `timer` (`label`, `running`, `left`) only when there is one. Times are in seconds from the moment it is sent. Texts are cut to 48 bytes, and rows are left out until the message fits in 1024. |
| `computer` | `rows`, `own` | How the computer is doing, right after each `info` (`device/pc.rs`), in words the device only draws. `rows` up to four of `name`, `note`, `percent`, `high` (orange). `own` is what the user's program at `~/.config/niro-control/corner` says, asked every 30 s: `title`, `text`, `detail` (lines split by `\n`), `high`; left out without one, and the device then has no page for it. |
| `lyric` | `lines`, `at` | The words of the song that plays (`device/lyric.rs`), sent as each line comes, 0.35 s ahead (and where the user moved them for this song): up to two lines before it, the line itself at index `at`, up to three after it, each at most 120 bytes; `…` stands for a pause in the singing. No `lines`: the song is paused, has no timed lyrics, or is in letters the device's font lacks, and the music page shows the player. The player is read about once a second meanwhile, as players do not announce every seek. |
| `pong` | | |
| `bye` | `reason` | The daemon is closing (`forgotten`, `shutdown`). |

While pairing, before the connection is sealed, the daemon also sends `pair.a` and `pair.done`, and `pair.denied` when the user
does not allow the device: a device that typed the wrong code is not told anything, the connection is simply closed, so the two can
be told apart.

Notifications come from what the daemon already has, sent to every connected device by `device/feed.rs`: an AI that needs the user or has finished (the agent hooks, `agent`), the PC's battery low or full (`battery`), and, from the island, reminders and meetings that fall due (`reminder`, `meeting`, through `Devices1.Notify`). Which kinds reach a device is its own setting (`Devices1.SetKind`, the chips under each device on the island's Niro Device page; all on until turned off).

An AI's hook does not say what its session is called, so the daemon looks it up when one reports (`agents/session.rs`): Claude Code's transcript, Codex's `session_index.jsonl` (also in the homes Orca gives its accounts), `opencode export`. Without a name the project's stands there. OpenCode is called DeepSeek when that is the model behind it. The last three sessions are kept in memory and sent again, with `ago`, to a device that connects.

## Updating the firmware

An image named `device-firmware.bin` beside `devices.json` (`~/.local/share/island/`) is offered to the next device that sends its
`status`. The device writes it to the app slot that is not running, checks it, and restarts into it; the daemon deletes the file.
An image that is not the Niro Device's, or that the device refuses, is renamed to `device-firmware.failed`. A connection that ends
in the middle changes nothing: the device runs what it ran, and is offered the image again. New firmware that crashes, or does not
reach the daemon within three minutes, gives way to the one before it.

## Failure behaviour

- No daemon found: the device keeps its last face and retries with backoff (1 s up to 60 s). It never falls
  back to a cloud or a default server.
- Connection lost in a request: the device says so on screen. The daemon drops that request's answer.
- Daemon asleep or off: notifications are not queued past 5 minutes; a reminder is shown by the island as
  usual when the PC wakes.
- Wi-Fi unreachable: the device's own provisioning (BLE) is how the user fixes it, and does not involve Niro.

## Daemon work (not started)

- `crates/island-daemon/src/device/`: `mod.rs` (state, D-Bus `Devices1`), `pair.rs`, `server.rs`, `proto.rs`.
- `Devices1` on the bus: `Pairing` (code and time left), `List`, `StartPairing()`, `Confirm(id)`, `Forget(id)`;
  GNOME Shell only, like `Share1`.
- A way to feed audio into `assistant/` the way `mic.rs` does, and to send the answer back.
- Panel page: add, rename, forget, choose which notification kinds.

## Device firmware (not started)

ESP-IDF on ESP32-S3: Wi-Fi with BLE provisioning (as the board has now), mDNS, pairing, the TCP client,
Opus, I2S, the display and the buttons. The pin map comes from the current firmware, so it is read from
a **backup of the board first**.

## Open questions

- **[open]** The `srp` crate has had no independent audit; the daemon uses only its modular arithmetic.
- **[open]** Wake word on the device, or button only. A button is the first version.
- **[open]** Speaker output: Opus from the PC (needs TTS on the PC) or text only at first.
- **[open]** Several PCs for one device, or strictly one.
- **[open]** USB serial: the same frames, with a way to tell where one starts if a byte is lost.
