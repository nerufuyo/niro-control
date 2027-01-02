# island-daemon D-Bus API

`island-daemon` owns `org.niro.island.Daemon` on the session bus and serves every
interface at `/org/niro/island/Daemon`. State is exposed as read-only string
properties holding JSON, with `PropertiesChanged` emitted on every change.
Timestamps are milliseconds since the Unix epoch; durations are
milliseconds unless the name says `_us` (microseconds).

What reads what the user copied (`Clipboard1.Items`, `GetText` and `Search`), steers the
assistant (every `Assistant1` method but `ClearChat`), answer an AI agent
(`Agents1.Resolve` and `SetPresent`), change an AI's settings (`Agents1.SetHooked`) or share
with a phone (`Share1.Start`, `Stop` and `Answer`), pair a device (every `Devices1` method) or message the phone or send it a file (`Phone1.Send`, `SendFile`) or record a meeting (every `Meeting1` method and its `State`) or show Orca's agents (`Orca1`) or the terminal's commands (`Commands1`) or dictate (every `Dictation1` method and its `State`) answer GNOME Shell only, where the extension runs; any other caller gets
`org.freedesktop.DBus.Error.AccessDenied`.

`island-daemon --version`, `island-daemon --doctor` (what works: the service, speech
recognition, each AI's install and sign-in, and whether its alerts are on) and
`island-daemon --report` (that, the versions and recent logs, for a bug report) print
and exit. `island-daemon --unhook-all` takes Island's alert hooks out of Claude Code's
and Codex's settings (`uninstall.sh` runs it), one line per AI. A second
`island-daemon` started by hand exits at once ("already running") and leaves the
running one alone.

## org.niro.island.Media1

The active MPRIS player: the one picked with `Choose` while it runs, else the one playing, else the one
that played last, a paused song before a browser's media that rests. Another player starting to play ends
the pick. A player put away with `Dismiss` is left out until it plays again.

| Member | Signature | |
|---|---|---|
| `PlayPause()`, `Next()`, `Previous()` | | Control the active player. |
| `SetPosition(x position_us)` | | Seek to an absolute position. |
| `Raise()` | | Bring the player's window to the front. |
| `Choose(s name)` | | Show and control the player `name` (from `Players`). |
| `Dismiss()` | | Put the active player away until it plays again (the Music page's ×); another shows, or none. |
| `SetLyrics(b enabled)` | | Look lyrics up online (LRCLIB), or not; off, `Lyrics` says `off`. The extension sends its setting whenever island-daemon appears. |
| `ShiftLyrics(s track, x shift_ms)` | | Have the lines of `track` (the one in `Lyrics`) come `shift_ms` later than LRCLIB says, sooner when negative, now and whenever it plays; 0 forgets it. At most an hour. Refused when another song is shown, or its lyrics have no times. Kept in `~/.local/share/island/lyric-shifts.json`. |
| `SetWatching(b watching)` | | While on, read the active player at once and then every second it plays (every 0.35 s to confirm a read that fell behind or while it buffers, every 0.5 s after a read that was off or while a new speed is measured, every 10 s after a read failed). The extension turns it on only while the open island shows the position (the player or lyrics), and sends it again whenever island-daemon appears; off, island-daemon sets no timer at all. |
| `NowPlaying` | `s` | `{available, identity, desktop_entry, status, title, artist, album, art_path, length_us, position_us, sampled_at_ms, rate, can_go_next, can_go_previous, can_play_pause, can_seek, resting}`; `resting`: a browser's media that is over (paused at its end, or paused for a minute), which the closed island leaves out |
| `Lyrics` | `s` | `{track, status, lines: [{time_ms, text}], shift_ms}`; the times have `shift_ms` (see `ShiftLyrics`) in them already, so one may be below 0; `status` is `none`, `loading`, `synced`, `plain` (lines have `time_ms` -1), `instrumental`, `not_found`, `error` (LRCLIB could not be reached), `unavailable` (LRCLIB answered but is busy or failing) or `off` (turned off with `SetLyrics`); island-daemon retries `error` and `unavailable` on its own. |
| `Players` | `s` | `[{name, identity, desktop_entry, playing, active}]`, sorted by name; empty unless two or more players run. |

The position is sampled when something changes, and while watched (see
`SetWatching`) every second as well: MPRIS signals no progress, and players
signal stalls, ads and seeks made inside them unreliably. While playing, the
current position is `position_us + (now - sampled_at_ms) * 1000 * rate`.
A player that reports position 0 while it is still playing (Firefox and Zen do)
does not move that sample; a `Seeked` signal does, and its position is the one
kept. A browser's read more than 1.5 s behind the sample is kept only once the
next read moved on from it at a speed a player plays at (a stall, not a stale
read); so is a 0 from any player's poll. Firefox reads whole seconds, cut
down: once three reads in a row are whole seconds, a read moves the sample
only when the sample falls outside the second after it. `rate` is the player's `Rate`, unless
two agreeing steps between reads show another speed (0.25–4, a player that keeps
`Rate` at 1 while it plays faster); that measure ends with a seek, a pause, the
song or a new `Rate`. While two reads in a row stand at the same place though
the player says it plays (buffering), `rate` is 0 until a read moves on. A length that disappears for the same track is kept.
While playing with no length yet, island-daemon reads the player again after 1s and
after 3s. A relative seek, used when the player gives no track id, is measured
from this position when the player's own `Position` read is 0.

The control methods only fail when no player is running. They return
without waiting for the player, so a slow player cannot hold the daemon up;
if the player then rejects the command, island-daemon only logs it.

## org.niro.island.Pomodoro1

| Member | Signature | |
|---|---|---|
| `Start()` | | Start a focus session, or resume a paused phase. |
| `StartPhase(s phase)` | | Start `focus`, `short_break` or `long_break` right away (`idle` stops). |
| `Pause()`, `Stop()`, `Skip()` | | `Skip` ends the phase early without counting it. |
| `Extend(u minutes)` | | Makes the phase under way 1 to 60 minutes longer, running or paused. |
| `SetConfig(s json)` | | Replace the configuration (below). |
| `State` | `s` | `{phase, running, ends_at_ms, started_at_ms, remaining_ms, duration_ms, completed_sessions, sessions_before_long_break, today_sessions, today_focus_ms}`; `phase` is `idle`, `focus`, `short_break` or `long_break`; `started_at_ms` is when the phase first ran, null while it waits to be started (a focus session after a break, without `auto_start_focus`). |
| `Config` | `s` | `{focus_minutes, short_break_minutes, long_break_minutes, sessions_before_long_break, auto_start_breaks, auto_start_focus}` |
| `PhaseFinished(s finished, s next)` | signal | A phase ran out (not emitted for `Skip` or `Stop`). |

## org.niro.island.Todo1

| Member | Signature | |
|---|---|---|
| `Add(s text) → t id` | | Adds a task; a blank title is refused. |
| `SetDone(t id, b done)`, `Rename(t id, s title)`, `Remove(t id)`, `ClearDone()` | | Finished tasks are cleared at midnight. |
| `Items` | `s` | `[{id, title, done, done_at_ms}]`; `done_at_ms` is when the task was ticked off, or null. |

## org.niro.island.Calendar1

Island's own calendar events, kept in `~/.local/share/island/calendar.json`.
Times are local wall-clock times. (Events of the desktop's calendars come
from GNOME Shell, not from here.)

| Member | Signature | |
|---|---|---|
| `Add(s date, s text) → t id` | | Adds an event on `date` (`YYYY-MM-DD`) from a line of text, taking its time from it: `Dinner 8:00 pm`, `Standup 9:00-9:15`, `Gym at 7pm`; without a time it lasts all day. A date that does not exist, or no title left, is refused with `InvalidArgs`. |
| `AddTo(s calendar, s date, s text) → s` | | As `Add`, to a desktop calendar: a uid `Calendars` lists, or `"island"` for Island's own; `""`, or a uid no longer there, tries each account calendar in order (without waiting on which only read: one that does turns the event down). When none takes it (read only, offline, signed out) the event is kept in Island's own instead. A calendar out of reach (EDS offline, or its server not taking a TCP connection within 3 seconds; behind a proxy, EDS's word is taken) isn't written to, as EDS would only queue the event: the event waits in Island's own (its `send`) and island-daemon tries it again every 30 seconds with the same iCalendar uid, so it never lands twice; once there it leaves Island's own. It stays in Island's own for good when its calendar goes, or turns it down 10 times running. One its server had, with no answer within 20 seconds, counts as added, so it never shows twice; one still on its way to the server by then waits in Island's own as above. Returns where it went: the calendar's uid, or `""` for Island's own. |
| `Calendars() → s` | | The desktop's calendars a new event can go to, `[{uid, name, account, color}]` by account (its own calendar first) and name: those of Online Accounts and other accounts in Evolution Data Server, without the ones that only read (birthdays, weather, web subscriptions, and any EDS reports as not `Writable`, such as a subscribed holiday calendar) nor EDS's own on this computer. `[]` without accounts; fails (Failed) while EDS can't be asked (not running yet), so that is never taken for no accounts. |
| `Colors() → s` | | Every desktop calendar's colour, `{uid: "#rrggbb"}`, read only ones too: GNOME Shell's events name their calendar's uid on the first line of their id. `{}` without EDS. |
| `Parse(s text) → s` | | How `Add` reads `text`, without adding it: `{title, start, end}`, times as `HH:MM` or null. Fails (InvalidArgs) when no title is left. |
| `Remove(t id)` | | One waiting to be sent is taken out of its calendar too, in case a try with no answer got it there. |
| `MeetingLink(s source_uid, s event_uid) → s` | | The meeting link of a desktop calendar's event (the first two lines of the id GNOME Shell's calendar server gives it), or `""`. |
| `Events` | `s` | `[{id, title, date, start, end, send?}]` by day and time; `start` and `end` are `HH:MM` or null (all day; no end given); `send` (`{calendar, uid}`) on one waiting to go to a desktop calendar out of reach (see `AddTo`). Events over 400 days old are forgotten. |

`AddTo` writes through Evolution Data Server: `CalendarFactory.OpenCalendar`,
`Calendar.Open`, `CreateObjects([event], 0)` and `Close`, each step given five
seconds. The event is one `VEVENT` with its times in UTC (an hour long without
an end; a whole day without a time). `Calendars` reads the sources from
`org.gnome.evolution.dataserver.Sources5` (`ObjectManager.GetManagedObjects`),
leaving out those turned off, and those of an account whose calendars are off.
Each one left is opened once (`OpenCalendar`, and `Calendar.Open` when it
reads as read only, then asked again for up to 3 seconds, as a calendar just
opened reads as read only until it has reached its server) for its `Writable`
property. Writable is remembered while island-daemon runs; read only, for an hour, and
only from a server that takes a connection (out of reach, EDS calls a calendar
read only for now).

`MeetingLink` reads the event from Evolution Data Server
(`org.gnome.evolution.dataserver.Calendar8`, else `Calendar7`:
`CalendarFactory.OpenCalendar`, then `Calendar.Open`, `GetObject(uid, "")` and
`Close`) and looks in its `X-GOOGLE-CONFERENCE`, `URL`, `LOCATION` and
`DESCRIPTION`, in that order, for the first `https://` link to Google Meet
(`meet.google.com`), Zoom (`zoom.us` or `*.zoom.us`, `/j/`, `/my/` or `/w/`),
Microsoft Teams (`teams.microsoft.com/l/meetup-join/` or `/meet/`,
`teams.live.com`) or Webex (`*.webex.com`). Answers are kept for six hours (at
most 256 events). Without EDS (not installed, masked or not answering within
five seconds) it is `""`; empty or over-long ids are refused with
`InvalidArgs`.

## org.niro.island.Shelf1

| Member | Signature | |
|---|---|---|
| `Add(as uris)` | | Add local `file://` URIs (moved to the front if already there). The shelf holds 6 files: files that do not fit are refused with `LimitsExceeded`. Other URIs are skipped and reported with `InvalidArgs` once the rest are added. |
| `Remove(s uri)`, `Clear()` | | |
| `Refresh()` | | Drop items whose files no longer exist, shortly after it returns. A file that does not answer within two seconds (a network mount gone offline) stays. |
| `Items` | `s` | `[{uri, name, added_at_ms}]`, newest first. |

Files a phone sends (see `Share1`) are kept in the shelf's own folder,
`~/.local/share/island/shelf`, as copied clipboard images are; taking one off
the shelf deletes it.

## org.niro.island.Convert1

Other forms of a file on the Shelf. What is made is a new file there, kept in `~/.local/share/island/shelf` as a phone's
are; the original is only read. Both methods answer GNOME Shell only.

| Member | Signature | |
|---|---|---|
| `Offers(s uri)` | `s` | What can be made of it with what is installed, as a JSON list: `pdf` (a picture; an office document with LibreOffice), `jpg` (a PNG or WebP picture), `join-3` (the 3 PDFs on the Shelf as one, in the order they were put there; with `pdfunite`), and `500000`, `1000000`, `2000000`, a size in bytes to get under, below its own (a picture, as a JPG; a PDF, its pictures at fewer dots per inch, with Ghostscript). Empty for anything else. |
| `Make(s uri, s what)` | `s` | Makes one of them and returns the new file's name, after the original's; it may take up to three minutes. One at a time. `Failed` says why it couldn't, in words for the user. |

A file is what its first bytes say, whatever it is called. Pictures are decoded in island-daemon, in Rust, up to half a
gigabyte once decoded; what a photo says of itself (where it was taken) is not kept. Ghostscript, pdfunite and LibreOffice
run in a [bubblewrap](https://github.com/containers/bubblewrap) sandbox: no network, no home folder, nothing they can
write to but a gigabyte of memory, the file as `/in/0` whatever its name. Where that sandbox can't start (some systems
keep user namespaces from programs), only pictures are offered anything.

## org.niro.island.Share1

Sharing the shelf with a phone. While it runs, island-daemon serves
one web page and the shelf's files over plain HTTP on the local network; off,
nothing listens and nothing runs.

| Member | Signature | |
|---|---|---|
| `Start()` | | Starts sharing, or keeps the session already running. It listens on one IPv4 address: the one on the interface of the default route (not a container's, VM's or VPN's), private first, Wi-Fi first; on a random port from 47830 to 47839. Fails (`Failed`, with words for the island) without a network, or with all ten ports taken. GNOME Shell only. |
| `Stop()` | | Stops sharing: the port closes, transfers under way end, pages say it stopped. GNOME Shell only. |
| `Code() → s` | | `{url, qr}`: the address with its token (`http://<address>:<port>/<token>`) and its QR code (level L, without the quiet zone) as rows of `0` and `1` (dark). Kept out of `State`, which any program on the bus can read. Fails while not sharing. GNOME Shell only. |
| `Answer(s id, b allow)` | | Allows or turns down the phone `id` in `asking`, and only that one; turned down, it is told so and its address can't ask again until sharing stops. `InvalidArgs` when no such phone asks. GNOME Shell only. |
| `Remove(s id)` | | Takes the allowed phone `id` off: it sees nothing more, its downloads and uploads stop at their next piece (a file half received is deleted), it is told so, and its address can't ask again until sharing stops. `InvalidArgs` when no such phone is in. GNOME Shell only. |
| `State` | `s` | No secret in it. Off: `{active: false, ended}`, `ended` being why the last session ended (`stopped`, `idle`, `locked`, `asleep`, `gone`, `network`: its address left the computer) or null. On: `{active: true, session, network, firewall, asking, phones, idle_minutes}`: `session` counts sessions (a new one has a new `Code`); `network` is `home`, `open` (Wi-Fi without a password, or OWE), `public` (a public address) or `unknown` (NetworkManager could not say); `firewall`, while ufw is on with a dropping input policy and no phone has got through yet, the command that lets the local network in, else null; `asking` is `[{id, device, address, code}]`, the phones waiting for an answer with the four digits each one's page shows; `phones` is `[{id, device, address, code, here}]`, those allowed. A phone is `here` while its page polls, it moves a file, its page is behind the phone's file picker (up to 5 minutes, said by `api/picking`), or it asked anything in the last 90 s; after a goodbye, 4 s unless it is back (a reload). Away (`here` false) it is still in, still counted, and back without a new Allow when it returns with its cookie from the same address; `Remove` takes it off. An ask lives its full 2 minutes, unless its page said goodbye. An address makes one new phone per 2 minutes, and phones that ended are kept 16 at most. `id` is the island's handle on a phone, never its cookie; `device` is one of a few fixed names ("iPhone · Safari", "Android phone · Chrome"). At most three phones asking or allowed. |
| `Received(s name)` | signal | A file from a phone landed on the shelf under `name`. |

Sharing ends on its own after 10 minutes without a download, an upload, a
phone picking files to send or an Allow (a page open and polling, its hellos
and goodbyes don't count; a transfer under way holds it), when
the screen locks (logind's `LockedHint`), when the computer goes to sleep, and
when the caller of `Start` leaves the bus, and when its network is not the one
it started on: its address gone from its interface, or the connection active
on that interface another, even with the same address (looked at as
NetworkManager reports a change; no polling; another device taking the default
route, a VPN or NetworkManager restarting change nothing, and no answer is
taken as no change).
The extension calls `Stop` when it is turned off.

The phone's side, all under `/<token>`: `GET /<token>` the page; `POST
api/hello` asks to connect (sets the `island` cookie, `HttpOnly`,
`SameSite=Strict`; answers `{status, code}`, `status` being `asking`,
`allowed`, `denied`, `removed` or `expired`, or `403 {status: denied | busy}`,
or `403 {status: later, wait}` for a new phone from an address that made one
less than 2 minutes ago, `wait` the seconds left);
`GET api/state?v=<n>` where the phone stands (`code` while it asks) and, once
allowed, the shelf (`{v, status, items: [{id, name, size, kind, thumb, view}],
room, capacity, max_file, left}`), held up to 25 s until `v` changes or the
page goes; `POST api/bye` the page is going (closed, reloaded); `POST api/picking` the page goes behind the phone's file picker; `GET f/<id>` a file (`?view=1` shows a JPEG, PNG, GIF or WebP in
place); `GET t/<id>` a picture's preview (the extension's own, in
`~/.cache/island/shelf`); `PUT api/upload?name=<name>` a file as the body, with
a `Content-Length`, answered `201 {name}` or `400 incomplete`, `403
not-allowed`, `409 shelf-full`, `411 length`, `413 too-big` or
`session-full`, `507 disk`. Every other request is `404 Not found`.

## org.niro.island.Devices1

The Niro boards (ESP32-S3) paired with this user's Niro, and the pairing code. See [device-protocol.md](device-protocol.md).
The island's Niro Devices page is the phones' (`Phone1`); below them each board has a card with its settings (`SetConfig`, `SetScreen`, `SetKind`, `SetWake`).
The daemon listens for devices (a TCP port it picks, announced as `_niro-device._tcp` through Avahi) only while a
device is paired or a code is open, and only takes connections from the local network. Every method answers GNOME
Shell only.

| Member | Signature | |
|---|---|---|
| `StartPairing()` | `s` | Opens a pairing code (6 digits, two minutes, five tries, works once) and returns it for the island to show. Another code opened before is closed. The code is only ever returned here; no property holds it, because any program on the bus can read a property. |
| `CancelPairing()` | | Closes the code. |
| `Answer(b allow)` | | The user's answer to a device that asks to pair (`Request`). Unanswered for a minute, it is refused. `InvalidArgs` when no device waits. |
| `Rename(s device_id, s name)` | | A name is 1 to 64 characters without control characters. `InvalidArgs` when the name is not acceptable or no such device is paired. |
| `SetConfig(s device_id, u volume, u brightness, s language)` | | Volume 0 to 100 (0 is mute), brightness 5 to 100, language codes like `id,en` or empty for this computer's. Kept, and sent to the device at once and each time it connects. `InvalidArgs` out of range or for no such device. |
| `SetScreen(s device_id, u turn, u dim_after_s, u dim_to, u page_s)` | | How its screen behaves: the picture's quarter turns clockwise (0 to 3), the seconds without news or a button until it dims, the percentage of the brightness left then (5 to 100), and the seconds until a page gives way to Home (both up to 3600; 0 is never). Kept and sent as `SetConfig` is; `screen` in the `Devices` property. Needs firmware 0.5.0. `InvalidArgs` out of range or for no such device. |
| `Button(s device_id, u id, s action)` | signal | A button on a device (0 UP, 1 BOOT, 2 DOWN; UP is for talking and is not sent) was `press`ed or held (`long`) with nothing on its screen. The island plays or skips music, or starts the focus timer. |
| `SetWake(s device_id, b on)` | | Turns waiting for the keyword "Momo Niro" on or off for a device (on by default). On, the device sends its microphone to this computer, where a small network made for this name alone listens to it as it comes; only what is said after the name is turned into words, and nothing is kept. `InvalidArgs` for no such device. The `Devices` property has `wake`. |
| `StartLesson()` | | Asks for a lesson: the user says "Momo Niro" 10 times close to a device and 10 times from a metre away, to see what its microphone makes of it. Any program may ask, for asking records nothing: it begins when the user holds VOL− on the device, within two minutes. Only the twenty clips are kept, in `~/.local/share/island/momo-niro`, for the user alone. `Failed` when no device is listening for its name. `island-daemon --momo record` asks and tells how it goes, `--momo check` tells how the detector hears the clips, `--momo forget` deletes them. |
| `StopLesson()` | | Ends the lesson, started or not. |
| `Lesson(s report)` | signal | How a lesson goes, as JSON with numbers only: `ready` with the `room`'s level, `loud`, `walk`, a clip (`place`, `number`, `of`, `seconds`, `level`, `score`, `called`), `missed`, `stopped` or `done`. |
| `SetQuiet(b quiet)` | | Do Not Disturb: every device's slime sleeps (and wakes at the end), and notifications that are not urgent are not shown meanwhile. A device that connects meanwhile sleeps too. |
| `SetKind(s device_id, s kind, b on)` | | Turns the notifications of one kind (`agent`, `reminder`, `meeting`, `battery`, `system`) on or off for one device; the list's `muted` shows what is off. `InvalidArgs` for an unknown kind or device. |
| `Forget(s device_id)` | | The device's key stops working and it is told to disconnect. `InvalidArgs` when no such device is paired. |
| `Notify(s kind, s title, s body, b urgent)` | `u` | Shows a notification on every connected device and returns how many it was sent to. `kind` is `agent`, `reminder`, `meeting`, `battery` or `system`; `InvalidArgs` otherwise. |
| `Face(s name)` | `u` | Sets the face on every connected device and returns how many it reached. `name` is `idle`, `listening`, `thinking`, `speaking`, `happy`, `alert`, `sleepy`, `sad`, `curious` or `love`; `InvalidArgs` otherwise. |
| `Devices` | `s` | `[{device_id, name, paired_at_ms, online, status}]`, `status` being what the device last said (`battery`, `charging`, `temp_c`, `rssi`, `fw`) or null; never a key. Kept in `~/.local/share/island/devices.json`. |
| `Pairing` | `s` | `{active, expires_at_ms}`: whether a code is open, and when it ends. `active` turns false by itself when the time is up, the tries are used or a device paired, with `PropertiesChanged`. Never the code. |
| `Request` | `s` | `{pending, device_id?, name?}`: a device that typed the right code and waits for `Answer`. |

## org.niro.island.Phone1

The paired Android phones, through the Niro phone app (`android/`, a rebranded fork of Nearside's). For each
phone paired, island-daemon runs `niro-phone run <id>`, a separate program (AGPL-3.0-or-later, see
`crates/niro-phone/NOTICE`), and starts it again ten seconds after it ends. The link is TLS 1.3 with both keys
pinned, found over mDNS (`_niro._tcp`) or at the addresses `niro-phone host add` keeps (a Tailscale IP, say). A
phone silent for a minute is asked whether it is there, and is offline after two and a half.

A phone's notifications are shown as the desktop's (org.freedesktop.Notifications), under "App · Phone", with
their buttons (not reply buttons); closing one here closes it on the phone, and one the phone takes down goes
here too. Island finds a one-time code in them itself, by that name (`shell/island/src/codeRules.ts`), and never gives it to
`Clipboard1`. Text kept by `Clipboard1.AddText` goes to the owner's connected phones (secrets the history refuses
never do) but the one it came from; the phones' clips come back as `Clip`. Every method answers GNOME Shell
only, and a phone that is not paired is `InvalidArgs`.

Files go both ways with the owner's phones, never with a guest's; island-daemon, `niro-phone` and the app each refuse
one. What is shared with Niro on the phone lands on the Shelf: the phone offers a name and a size, island-daemon says
whether there is room (4 GB a file, six files on the Shelf, 1 GB left free on the disk), and only then are the bytes
asked for. They are written to a hidden part in `~/.local/share/island/shelf`, readable by the user alone, which becomes
the file once it is whole and is deleted otherwise (a lost link, more or fewer bytes than announced, 60 seconds without
any); the name loses its folders, and one already there gets a number. `SendFile` sends a file on the Shelf to the
phone's Download/Niro. An app or a computer from before this does everything else as it did.
`scripts/check-phone-files.py` checks all of it with simulated phones.

| Member | Signature | |
|---|---|---|
| `StartPairing(b owner)` | `s` | Opens a pairing code for ten minutes and returns `{"rows", "code"}` as JSON: its rows of 0s and 1s (strings), and the six digits the phone shows before Pair, from this computer's key, for the user to compare ("OW" before them for the owner's phone). Another code opened before is closed. The code is only ever returned here; no property holds it, because any program on the bus can read a property. Only a phone that scans it can pair, and it asks first. `owner`: the phone gets this computer's own data (its clipboard, servers, relay and screen); a guest's phone gets none of it. |
| `CancelPairing()` | | Closes the code. |
| `Forget(s phone)` | | Drops the pairing on this computer, the link and the phone's window. |
| `Mirror(s phone, b on)` | | Opens the phone's screen in a window (scrcpy over adb: a cable with USB debugging on, or Wireless debugging) or closes it. Each phone can have one open. `Failed` says why it did not open, in words for the user. |
| `Notifications(s phone)` | `s` | What the phone shows now, newest first: `[{app, title, text, when}]`. |
| `Send(s phone, s message)` | | A message to a connected phone's app, as a JSON object with `t` (`{"t":"media-cmd","do":"pause"}`). `InvalidArgs` otherwise: nothing is kept for a phone out of reach. |
| `SendFile(s phone, s uri)` | | Sends a file on the Shelf to one of the owner's phones, after those already on their way. `Failed` says why not, in words for the user; `Sent` tells how it went. |
| `Received(s name)` | signal | A file from a phone is on the Shelf. Sent to GNOME Shell alone. |
| `Sent(s phone, s name, s error)` | signal | A file is on the phone, or `error` says in words why it isn't. Sent to GNOME Shell alone. |
| `Clip(s text)` | signal | Text copied or shared on a phone, for the clipboard. Sent to GNOME Shell alone. |
| `State` | `s` | `{phones, pairing, servers}`: whether a code is open; the servers listed in `~/.config/niro-control/servers.json`, read over SSH every minute, each `{name, ok, warn, line}` (`ok` false when unreachable, `warn` when its memory or disk is 90% full or its processor busy, `line` the reading in words); and for each phone `{id, name, connected, owner, android, status, media, notifications, news, mirroring, files, sending}`, `owner` for the owner's phone, which alone gets this computer's clipboard and servers. `android` is its version; `status` is `{battery, charging, network, signal, wifi, temp, ram, storage, watch}` (`watch` is `{name, connected, battery?}`, the one picked in the phone app; `temp` in °C; `ram` and `storage` are `[free, total]` in MB) or null while it is away, each null where the phone did not say; `media` is `{app, title, artist, playing, pos, dur}` or null; `notifications` is how many it shows, and `news` moves whenever they change; `files` is whether its app takes files, and `sending` the one on its way there, `{name, percent}`, or null. |

## org.niro.island.Meeting1

Meeting notes. `Start` records two things at once: the microphone ("me") and what the computer plays, the
other side of a call ("them", the default output's monitor, captured as `org.niro.island` so a call is never
mistaken for it). Each side is cut into sentences at its pauses and made out by the same speech recognition as
the voice assistant, on this computer; nothing leaves it but the words, which go to the AI the user picked
(`Assistant1`'s settings), and only as text. While it runs, a question heard from the others is answered at
once (with a diagram when a picture says it better); when it ends the AI writes the notes. Nothing of the
sound is kept. Every method and `State` answer GNOME Shell only. The AI's own conversations are deleted as
they end.

| Member | Signature | |
|---|---|---|
| `Start(s context, b auto)` | | `context` is the assistant's JSON (the AI and models picked in Settings, `whisper_model` and `language`; `InvalidArgs` if it is not). Starts a meeting; `auto` answers questions as they are heard. Failing to start (speech recognition not set up) leaves `State.phase` `failed` with the reason in `error` and `hint`. Started while one is recording or being written, it does nothing. |
| `Stop()` | | Ends the recording and starts the notes; with nothing said, there are none. |
| `Ask(s question)` | | While recording: answers `question` now (at most 500 characters; empty: the last thing the others said), from the transcript so far. |
| `SetAuto(b on)` | | Whether questions heard are answered by themselves. |
| `Dismiss()` | | Clears a finished or failed meeting; `State` goes back to `idle`. |
| `State` | `s` | `{phase, started_ms, ended_ms, lines, heard, reply, notes, auto, error, hint}`. `phase` is `idle`, `recording`, `writing`, `done` or `failed`. `lines` is the last 40 of `{who: "me"\|"them", text, at}`, and `heard` how many there have been. `reply` is `{question, say, diagram, status: "thinking"\|"done"\|"error", auto}` or null; `diagram` is `{nodes: [{id, label}], edges: [{from, to, label?}]}` (at most 12 and 24) or null. `notes` is `{summary, decisions, actions, email}` or null. `hint` says what is missing in words ("Only your microphone is heard…"). PropertiesChanged is sent to GNOME Shell alone. |

A meeting is kept in `~/.local/share/island/meetings/<started_ms>.json` as it is heard (`{started_ms, ended_ms, lines, notes}`, private to the
user; the newest 30; `notes` is null until they are written), and sent to the owner's phone as it changes (`Phone1`'s `{"t":"meeting", ...State}`).

## org.niro.island.Orca1

The AI agents at work in Orca, read from its own command line (`orca-ide worktree ps`), and only while the extension says it
shows them: every 2 seconds with the Agents page open, every 5 with agents at work, every 15 with none. With Orca
closed it is asked again once it starts; without Orca, never. Both members answer GNOME Shell only.

| Member | Signature | |
|---|---|---|
| `SetWatching(b watching, b page)` | | Whether the island shows the agents at work, and whether its Agents page is open. |
| `Agents` | `s` | `[{id, name, project, agent, waiting, tool, since_ms}]`, those waiting for the user first, then the working ones; the others are left out. `agent` is `claude`, `codex`, `opencode`…; `tool` the name of the tool it is using, or null; `since_ms` when it started working or waiting. What it was asked, what it answered and what the tool was given are never in it. PropertiesChanged is sent to GNOME Shell alone. |

## org.niro.island.Dictation1

Dictation into the app in front. `Start` records the microphone until `Stop`, five minutes at most, and the same speech
recognition as the voice assistant makes the words out on this computer; no AI is asked. The sound is only ever in
memory and, for the moment it takes to hear, in a file of the user's own in `$XDG_RUNTIME_DIR`, removed right after
(one that a killed island-daemon left is removed as the next starts). The extension writes the words: only GNOME Shell
can type into another app on Wayland. Every method and `State` answer GNOME Shell only.

| Member | Signature | |
|---|---|---|
| `Start(s context)` | | `{whisper_model, language}`, as in `Assistant1.Listen` (`InvalidArgs` if it is not JSON). Started while one is under way, it does nothing. |
| `Stop()` | | Ends the recording; what was said comes as `Heard`. |
| `Cancel()` | | Forgets what was said, at any point; an `error` goes back to `idle`. |
| `Heard(s text)` | signal | What was said, once, just before `State` is `idle` again. Sent to GNOME Shell alone, and kept nowhere. |
| `State` | `s` | `{phase, error, hint, set_up, model}`. `phase` is `idle`, `listening`, `writing` (making the words out) or `error`: no microphone, a muted one (told after seven seconds of digital silence), nothing said, or speech recognition missing, which `set_up` says `island-setup-voice <model>` would put right. PropertiesChanged is sent to GNOME Shell alone. |

## org.niro.island.Commands1

Terminal commands started with `niro-run`. They are not started from here: `niro-run` (`crates/niro-run`) is the command's parent and tells
island-daemon over a datagram socket, `$XDG_RUNTIME_DIR/niro-run.sock`, without ever waiting for it. Words are separated by a zero
byte: `run`, its pid, when it started (ms) and its name; `percent`, the pid and 0 to 100; `end`, the pid, start and name again, and the exit
code. Both members answer GNOME Shell only.

| Member | Signature | |
|---|---|---|
| `Seen(s id)` | | The user was told how the command ended. |
| `Commands` | `s` | `[{id, name, started_ms, ended_ms, percent, code, seen}]`, running ones first, each newest first. Only those that ran for two seconds; those that ended are kept for an hour, six at most. `ended_ms` and `code` are null while it runs, `percent` until the command says it. `code` is as a shell has it: 128 and the signal for one ended by a signal. PropertiesChanged is sent to GNOME Shell alone. |

## org.niro.island.Clipboard1

Clipboard history. The extension watches the clipboard and reports each
copy; island-daemon keeps the list in `~/.local/share/island/clipboard.json` and
images in `~/.local/share/island/clips` (`<hash>.png` as copied, plus a
`<hash>.card.png` thumbnail: the middle of the image cut to the card's shape
at 272×216, or at its own pixels when too small or thin to fill that).
Thumbnails older versions made (`<hash>.thumb.png`) are made again shortly
after island-daemon starts. `app_id` is the desktop app id of the app copied from,
or `""`.

| Member | Signature | |
|---|---|---|
| `AddText(s text, s app_id) → t id` | | Copied text, at most 512 KiB and not blank. A lone `http://` or `https://` address is a `link`. |
| `AddImage(ay png, s app_id) → t id` | | A copied PNG image, at most 16 MiB. |
| `AddFiles(as uris, s app_id) → t id` | | Copied files; only `file://` URIs. |
| `GetText(t id) → s` | | The full content to copy back: the text, the URIs one per line, or the path of an image's PNG. GNOME Shell only. |
| `Search(s query) → at ids` | | The items whose whole text (or files' names) holds `query`, ignoring case, in the list's order; images match nothing. Only ids, never the text. GNOME Shell only. |
| `Touch(t id)` | | Move to the top, as copied again (e.g. from the history). |
| `SetPinned(t id, b pinned)` | | At most 10 items are pinned; pinning an eleventh fails with `LimitsExceeded`. |
| `Remove(t id)` | | |
| `Clear()` | | Remove every item that is not pinned. |
| `Items` | `s` | `[{id, kind, preview, uris, image, thumb, thumb_width, thumb_height, width, height, app_id, at_ms, pinned}]`, newest first. GNOME Shell only, and its `PropertiesChanged` is sent to GNOME Shell alone. `kind` is `text`, `link`, `image` or `files`; `preview` is the first 160 characters of a text, or the file names one per line; `uris` is empty except for files; `image` and `thumb` (paths), `width` and `height` are null except for images; `thumb` is null, and `thumb_width` and `thumb_height` too, while the thumbnail is being made again, and the two sizes are null while an older one stands in; `at_ms` is when it was last copied. |

Adding something already in the history (the same text, image or list of
files) moves that item to the top and returns its id; it stays pinned if
it was. Beyond 20 unpinned items the oldest are
dropped; pinned items are only removed by hand. Unknown ids and invalid
content are rejected with `InvalidArgs`.

## org.niro.island.Reminders1

Reminders the voice assistant sets ("remind me in ten minutes to…"), kept in
`~/.local/share/island/reminders.json`. The extension shows each as an alert
when it is due, then dismisses it.

| Member | Signature | |
|---|---|---|
| `Add(t delay_ms, s text) → t id` | | A reminder due `delay_ms` from now. |
| `Dismiss(t id)` | | Forgets one, once shown (or cancelled). |
| `Items` | `s` | `[{id, text, due_ms}]`, soonest first. |

## org.niro.island.AppUsage1

Time spent in each application, timed by the extension as GNOME's focus
changes and kept in `~/.local/share/island/app-usage.json` for 30 days. Only
the application in front is timed, whether or not there is keyboard or
pointer input; it stops when focus moves, when no window is in front, or
when the screen locks. Five minutes without input pause it too, unless a
program holds the session from going idle (a video playing does). The
extension keeps the stretches and reports them at most once a minute, when
the Apps page opens and when timing stops; turning the Apps page or its
switch in Settings off stops the timing.

Every method is GNOME Shell's: the history names every app the user ran.

| Member | Signature | |
|---|---|---|
| `Report(a(ssxx) stretches)` | | Adds timed stretches, each `(app_id, name, start_ms, ms)`: `app_id` is the desktop id (or `window:<wmclass>` when the app has no desktop file), `start_ms` when the stretch began in milliseconds since the Unix epoch, and `ms` how long it lasted. Stretches past local midnight are split between the days. At most 1,000 fit in one call; a blank id, a start before 1970, or a time not between 1 ms and 24 hours refuses the whole batch with `InvalidArgs`. |
| `GetStats() → s` | | `{today: [{id, name, ms}], week: [{id, name, ms}], month: [{id, name, ms}]}`, most used first; `week` is the last seven days including today, and `month` the last 30 (all that is kept). |
| `Clear()` | | Forgets every day. |

## org.niro.island.Assistant1

The voice assistant. island-daemon records the microphone, turns speech into text
(whisper.cpp, through `island-whisper`), asks the AI picked in Settings
(Claude Code, Codex, Grok, opencode or agy, with the user's own sign-in), runs the look-up
tools the AI asks for (finding files and apps, reading small text files), and
publishes the answer; the extension runs its actions. It works step by step:
desktop actions the AI takes mid-way go to the extension in the `acting`
phase, and what they did (`Results`) goes back to the AI for its next step.
A request carries on after `End`. The speech model runs only while needed;
the AI starts on `Warm` and quits 3 minutes after the last request.

Checks that only read (`uname`, `apt-cache policy`, `<program> --version`…)
island-daemon runs itself, without a shell. A command that changes the computer is
a `run` action: `{type: "run", id, command, why, detail, risks, spawn}`,
where `spawn` is the `systemd-run` argv that starts it as unit
`island-run-<id>` (the user's, or the system's for root), its output in
`~/.cache/island/runs/run-<id>.log`. The extension shows the card, waits for
Run, checks `spawn` starts exactly `command` with Island's own options, and
starts it; island-daemon follows the log to the end (its last line is
`[island-exit <code>]`) and, after a restart, finds running ones again in
`tasks.json`.

| Member | Signature | |
|---|---|---|
| `Listen(s context)` | | Records a request until the user pauses, then answers it. `context` is JSON from the extension: `{apps, running, windows, actions, provider, agy_model, claude_model, codex_model, grok_model, opencode_model, whisper_model, language, keep_chat, selection, notifications}`; `keep_chat` is `day`, `idle-2h` or `idle-30m`; `actions` lists the action types it can run, and the AI is offered only those. |
| `Warm(s context)` | | The island opened on the assistant: starts the AI so the request to come is answered sooner. Asks nothing. |
| `Ask(s text, s context)` | | Answers a typed request, with the same context. |
| `Stop()` | | Stops recording and answers what was said so far. |
| `End()` | | The island closed: listening stops, and the AI and the speech model quit. A request being answered carries on in the background and finishes as a `reply` or `error`. |
| `Results(t step, s results)` | | What the actions handed out as `step` did: JSON `[{type, ok, detail}]`, one per action, in order. Unanswered within 20 s, they count as not done. |
| `Cancel()` | | Stops the request being answered; the AI quits. |
| `NewChat()` | | Starts a new conversation. The old one comes back with `UndoNewChat()` within 5 seconds; after that it is deleted, with the AI's copy. |
| `UndoNewChat()` | | Brings back the conversation `NewChat` put away. |
| `ClearChat()` | | Deletes the conversation now, with the AI's copy. Any caller (Settings asks it). |
| `State` | `s` | `{phase, heard, reply, actions, error, hint, sign_in, provider, set_up, model, listen, heard_nothing, activity, device, turn, step}`. With `sign_in`, signing in to `provider` fixes the error; with `set_up`, running `island-setup-voice model` does. `phase` is `idle`, `listening`, `transcribing`, `thinking`, `acting`, `reply` or `error`. In `acting`, `actions` are to run now, once per `step`, and reported with `Results`; in `reply`, they are what the answer asks, run once per `turn`. `device` is true for a Niro Device's question (the island runs its actions all the same, with no view). `activity` says what the AI is doing while it thinks ("Searching ~/Downloads for “ttd”…"); `draft`, its answer so far as it writes it. `card` is the command it asked to run, or null: `{id, command, why, detail, risks, status, output, seconds, exit, stop}`, `risks` some of `root`, `internet`, `removes`, `status` `waiting`, `running`, `done`, `failed`, `denied` or `stopped`, `output` its last lines (secrets blanked), and `stop` the argv that stops it. |
| `History` | `s` | The conversation: `[{role, text, spoken, command, status, at}]`, `role` `user`, `assistant` or `command` (with `command` and its `status`), the newest 50. |
| `Models` | `s` | Each AI installed and signed in, its plan and the models the plan allows: `{claude, codex, grok, opencode, agy}`, each `{plan, default, default_name, models: [{id, name}], checked_ms}`. `plan` is as the account has it (`Team`, `Pro`, `Free`; empty for agy, whose plan cannot be read); `default` is what an empty model in the context answers with (empty: the CLI's own choice). Claude's models are its aliases (`opus`, `sonnet`, `haiku`, never Fable), named as the model each means now, from Claude Code's own cached catalog; Codex's from its app server's `model/list`; Grok's from `grok models`; opencode's from `opencode models` (no plan; its default is the model the user's own opencode uses); agy's from `agy models`. Kept in `models.json`. Any caller (Settings reads it). |
| `RefreshModels()` | | Looks at `Models` again in the background and returns at once; each AI but Claude at most once a minute. Also looked at: Codex's and Claude's when the usage shows another plan, agy's, Grok's and opencode's every 6 hours as the assistant opens (and Codex's when it has none), and an AI's after it refused a model. Any caller. |
| `ModelSwitched` (signal) | `ssss` | `(provider, plan, picked, used)`, by names: the AI answers with `used` because its plan lacks `picked` (or it refused it, and the request was asked again with `used`). Once per pick; the pick is kept and used again once the plan allows it. |
| `Notice` (signal) | `sb` | `(text, ok)`: a command ended while no request watched it (island-daemon had restarted). |
| `Level` (signal) | `d` | The microphone's level (0..1) while listening, 20 times a second. |

## org.niro.island.Usage1

How much of the user's AI plans is used. Claude's numbers come from
`api.anthropic.com/api/oauth/usage` with Claude Code's sign-in (asked every
ten minutes, at most every two when refreshed; offline, again within a
minute; backing off after the server fails; never refreshing the sign-in);
ChatGPT's from `chatgpt.com/backend-api/wham/usage` with Codex's sign-in (as
often as Claude's; when that fails, from Codex's own logs). Turned off,
nothing runs.

| Member | Signature | |
|---|---|---|
| `SetConfig(s config)` | | `{enabled, claude, codex, grok, deepseek, assistant, warn, critical}`, from Settings; off until set (`deepseek` off by default: it needs an API key). `assistant` false: a plan seen here starts no AI to list its models. |
| `Refresh()` | | Reads again now (Claude at most every two minutes). |
| `Usage` | `s` | `{providers: [{id, name, plan, windows: [{label, percent, resets_at_ms}], updated_ms, note}]}`; a provider not signed in is left out. |
| `Alert` (signal) | `ssdx` | `(provider, window, percent, resets_at_ms)`: a limit passed the warning or the critical share, once per window. |

## org.niro.island.Agents1

AI coding agents on the island: Claude Code and Codex ask their permissions
there (`Decide`), and say when they are waiting or done (`Report`). The
extension turns each on for an agent it finds (Settings can turn it off),
which puts hooks in that AI's own config, running island-daemon as a client
(`island-daemon --agent-hook claude|codex`).

| Member | Signature | |
|---|---|---|
| `SetHooked(s provider, b on)` | | Puts Island's hook in `claude`'s or `codex`'s config, or takes it out (below). GNOME Shell only. Fails with `Failed` and a message to show (`Codex already sends its notifications to another program`, a config that does not parse); an unknown `provider` is `InvalidArgs`. |
| `Decide(s json)` | `s` | From the hook: `{provider, project, cwd, session, tool, input, always, pids}` (`input` the command or file exactly as the AI would run it, cut to 300 characters, `InvalidArgs` with a line break or a character that hides or reorders text; `always` whether the AI offers to keep a rule, which only Claude Code and Grok do; `pids` the hook's parent processes, nearest first, at most 32, so the island can tell the agent's own window by its process). Emits `Asking` and waits, at most 9½ minutes, for `Resolve`: returns `allow`, `always` or `deny`, or `""` when the island will not answer (the AI then asks in its own terminal). Returns `""` at once with 8 already waiting, or while the island is away (`SetPresent`). When the caller leaves the bus first (the user answered in the terminal), it ends and emits `Withdrawn`. |
| `Resolve(s id, s decision)` | | The island's answer to `Asking` `id`. GNOME Shell only. |
| `SetPresent(b present)` | | Whether the island is there to answer `Asking`: the extension says `true` once it is built and whenever island-daemon appears, `false` as it is turned off (the screen locks too). Away, every `Decide` waiting returns `""` at once, and new ones do too until it is back; the caller leaving the bus (GNOME Shell stopping or restarting) counts as away, seen within 2 s. Never told (an older extension never says), island-daemon takes the island as there. GNOME Shell only. |
| `Asking` (signal) | `s` | The `Decide` JSON with its `id`. |
| `Withdrawn` (signal) | `s` | `id` needs no answer any more. |
| `Report(s json)` | | From the hook: `{provider, kind, project, cwd, message, session, pids}`. Unknown providers or kinds are `InvalidArgs`. Texts are put on one line and cut (`message` to 160 characters, `project` to 60, `session` to 100); a `cwd` that is not absolute is dropped, and `project` defaults to its last folder. An event follows another of the same `provider` and `kind` by at least 300 ms, or is dropped. |
| `Agents` | `s` | `{claude: {found, hooked}, codex: {found, hooked}}`: `found`, the CLI is installed; `hooked`, Island's hook is in its config. Read afresh on each `Get`, and published again after `SetHooked` and whenever either config file changes. |
| `Event(s json)` | signal | `{provider, kind, project, cwd, message, session, pids}`; `provider` is `claude` or `codex`, `kind` is `permission`, `waiting` or `done`, `project` the name of the folder it works in, `session` its session (Codex: thread) id or `""`. |

The hooks, put in idempotently; taking them out removes only Island's, and a
file is copied to `<name>.island-backup` once, before Island first changes it.
Each is rewritten whole and moved into place, keeping its permissions; a
file that does not parse is never written.

- **Claude Code**: `$CLAUDE_CONFIG_DIR/settings.json`, else
  `~/.claude/settings.json`, gets
  `{"hooks": [{"type": "command", "command": "<island-daemon> --agent-hook claude"}]}`
  under `hooks.Notification` and `hooks.Stop`, and with `"timeout": 600`
  under `hooks.PermissionRequest`, beside the user's own hooks (every other
  key keeps its place). Lists and `hooks` that only Island's hook was in go
  again with it.
- **Codex** 0.124 and newer: `$CODEX_HOME/hooks.json`, else
  `~/.codex/hooks.json`, gets the same for `PermissionRequest` (timeout 600)
  and `Stop`; Codex asks the user to trust them once. An older Codex gets
  `notify = ["<island-daemon>", "--agent-hook", "codex"]` in its `config.toml` (made
  if missing), with its comments and layout kept; a `notify` that runs
  another program is left alone, and `SetHooked` fails.

`<island-daemon>` is the running island-daemon's own path (`~/.local/bin/island-daemon` or
`/usr/bin/island-daemon`). The client reads the hook JSON from standard input (at
most 1 MB). A `PermissionRequest` goes to `Decide` (without starting island-daemon)
and the answer is printed as the hook's decision,
`{"hookSpecificOutput": {"hookEventName": "PermissionRequest", "decision":
{"behavior": "allow" | "deny", …}}}`, with Claude's own suggested rule as
`updatedPermissions` for `always`; no answer prints nothing. Claude Code
asks in its terminal at the same time, and leaves the hook waiting when
answered there, so the client watches its `transcript_path` for the call's
result and ends then. Otherwise: Claude's `Notification` is `waiting`,
with its message (one about a permission is left out: `PermissionRequest`
asked already); `Stop`, Claude's or Codex's, is `done`, with the first line
of `last_assistant_message`. An older Codex's `agent-turn-complete` JSON,
its last argument, is `done`, with the first line of
`last-assistant-message`. It calls `Report` with a one-second limit and
without starting island-daemon, prints nothing and always exits 0.

## org.niro.island.Updates1

Whether a newer Island is out: GitHub's latest release, looked up every six hours while enabled, and on `Check()`.

| Member | Signature | |
|---|---|---|
| `SetEnabled(b enabled)` | | Look, or not (Settings → New versions); off until set. |
| `Check()` | | Look now (Settings → About, "Check now"), whenever the last look was. |
| `Latest` | `s` | The latest release's version (`0.8.0`) when it is newer than this island-daemon; empty otherwise. |

## org.niro.island.System1

| Member | Signature | |
|---|---|---|
| `State` | `s` | `{battery: {percent (a whole number), plugged, charging} or null, network: {connected, connection, name}, bluetooth: [{path, name, icon, battery}], camera_in_use}` |
| `Event(s json)` | signal | One of `{kind: "power", plugged, percent}`, `{kind: "battery_low", percent}`, `{kind: "battery_full"}`, `{kind: "network", connected, connection, name}`, `{kind: "bluetooth", connected, device}`, `{kind: "bluetooth_low", device}` (a connected device's battery went under 20, 10 or 5%, `device.battery` its level now: once per level on the way down, again once it has charged more than 5 points above it). |

## org.niro.island.ShelfWindow1

Served by `island-shelf` (not `island-daemon`) as `org.niro.island.ShelfWindow` at
`/org/niro/island/ShelfWindow`.

| Member | | |
|---|---|---|
| `Show(i x, i y, i width, i height)` | | Show the shelf window over this area, in logical pixels. |
| `ShowOver(i x, i y, i width, i height, i ax, i ay, i awidth, i aheight)` | | While a file is dragged in: the window covers the whole island (the first four), so a drop lands anywhere on it, with the files in the tab's area inside it (the last four). |
| `Hide()` | | |
| `Scale()` | → `i` | The scale GTK draws the window at: X pixels per logical one. |
| `SetScale(i scale)` | | Draw at this scale (1 to 4) from now on: the extension sets it when the window comes out another size than asked, as when GTK started before GNOME told X11 apps the display's scale. |
| `SetDropping(b dropping)` | | A file is being dragged towards the island: show where it will land. |
| `Hovering` | signal `as uris` | The files dragged over the window, for the island to light in their colours; empty once they leave. |
| `SetSaves(b saves)` | | 1.5.4: the extension saves files on `Save`; until it says so (an older one), the helper shows no ↓. The extension says it whenever the helper starts. |
| `Save` | signal `s uri` | 1.5.4: ↓ was pressed on a file the shelf keeps itself (in island-daemon's shelf folder); the extension copies it into Downloads, as from its own tile, and only such a file. |
