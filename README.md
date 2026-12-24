# Niro Control: GNOME Shell extensions for Fedora and Ubuntu

<p align="center"><img src="docs/images/niro-banner.png" alt="Niro Control on a GNOME desktop: the top-bar island and the macOS-style dock over a blurred, rounded-window desktop"></p>

**Niro Control is a suite of GNOME Shell extensions that gives the whole desktop one look.** A top-bar island, a macOS-style dock, a Spotlight-like application search (`Super+Space`), window blur and
rounded corners, a tiling window manager (layout manager), an emoji picker, and a control panel that sets them all from one place. One repository, one package.

Runs on **Fedora 45 (GNOME Shell 51)** and **Ubuntu 24.04 (GNOME Shell 46)**, on Wayland. The extensions declare GNOME Shell 46 to 51.
Packages: `.rpm` for Fedora, `.deb` for Ubuntu and Debian. Both are built from the same tree. Current version: **1.20.0** ([releases](https://github.com/nerufuyo/niro-control/releases)).

Jump to: [Install](#install) · [Screenshots](#screenshots) · [What you get](#what-you-get) · [Updating](#updating)

## What you get

| Part | What it does |
|---|---|
| **Island** | A notch at the top of the screen that opens in one step into music with synced lyrics, calls, a focus timer and a stopwatch with laps, quick controls (thick volume and brightness sliders, Wi-Fi with its password asked on the spot, Bluetooth, Night Light…), reminders, a clipboard and file shelf, calendar, notifications, system stats, a battery card for laptops with the power mode and session controls, AI usage (Claude, ChatGPT Plus or Pro, Grok and an opencode Go plan through their sign-ins, and the balance of a DeepSeek API account with its key, every provider in its own column so all the numbers are in view at once), alerts when Claude Code, Codex or opencode needs you or is done, and a voice assistant that can also look at the screen and click and type for you (with Claude, Codex or opencode; it asks first, once per request, and moving the mouse stops it). Alerts for volume, battery, Bluetooth, meetings and more. In the corners of the screen: how full your AI plans are, the next event, a line of your own, network, processor, battery and the date, each with its switch and a click away from its page. |
| **Dock** | Two looks, chosen in the panel's Dock page: like macOS (floating, with icon magnification) or like Windows 11 (small centred icons along the bottom edge, with no bar behind them). It has window previews, genie minimise (a pinned app's window becomes a thumbnail at the dock's end as on macOS, an unpinned app's icon becomes its overview), running indicators, unread-notification counts on app icons, Downloads and Documents stacks at its end (a click lists the newest files; a bar pulses under Downloads while a download is being written; a Trash stack with a two-click Empty, and a folder stack of your choice; the memory an app holds shows in its tooltip), an app's own actions in its right-click menu ("New Private Window"…), auto-hide (also over full-screen apps, brought back by the screen edge) four positions, and its size and icons your own: icon size, spacing and padding, any installed icon theme, tiles (rounded, circle, glass), muted or grey icons. |
| **Search** | `Super+Space`: a command palette for applications, a calculator, unit and time zone conversion (`jam di tokyo`, `10:00 jakarta to london`), currency (`150 usd to idr`; only the two currency codes are sent, to [Frankfurter](https://frankfurter.dev)'s ECB rates, kept for six hours), open windows, files by name (`f invoice` looks in the whole home folder, an ordinary query in Documents, Desktop, Downloads and Pictures; names only, on this computer), emoji (`:smile`), dates (`30 days from now`, `selisih 1 jan ke 17 agu`), a passwords and ids generator (`pass 20`, `uuid`), translation (`tr id good morning`) and word meanings (`define serendipity`) (the words typed go to MyMemory and dictionaryapi.dev), weather (`cuaca bandung`; the city name goes to Open-Meteo), world clocks (`world`), QR codes (`qr text`), notes, to-dos and habits kept as plain files in Documents/Niro (`note`, `todo`, `habit`), the next events of the island's calendar (`next`), your terminal history (`h docker`), words inside files (`fc invoice`), stopping a process (`kill zoom`, asks first), window layouts by name (`layout save work`, `layout work`), Home Assistant lights and switches (`ha light`; your own server, the token in `~/.config/niro-control/ha-token`), autostart entries (`autostart`), and, under Search › Search Behaviour in the panel, an opt-in suggestion of a profile for the application in front (Search shows one row, Enter applies it, nothing happens by itself), whether tools come above applications, which cities `world` shows, the language of dates and weather (English or Indonesian), the days of forecast, and what `kill` never offers; and a window switcher with a live picture of every window on a shortcut of your own (off until you set one; Alt+Tab is not changed), base64 and hashes (`b64 text`, `sha256 text`), a calculator that remembers names (`gaji = 8jt`, then `gaji * 12`; `ans` is the last result), every Niro setting, changed right in its row (a switch, − and +, or its choices; the arrow keys work too, and Ctrl+Z takes it back), profiles, system actions (lock, Do Not Disturb, presentation mode, VPN, battery health, network speed, empty the trash, screen recorder, magnifier, pointer spotlight, keep a window on top, Wi-Fi, Bluetooth, mute, Night Light, screenshot, suspend, log out…) and the island's clipboard history. Eleven opt-in switches under Search › System Experience (all off) add actions to that registry: clean secrets and old items out of the clipboard history, notification rules with snooze and quiet hours, performance readings and a numbers-only export, a privacy overview (microphone, camera, screen sharing), per-application volume and output, a message in GNOME's on-screen display, named shelf collections of references, and a short list of widgets (processor, memory, load, battery) in Search results. Before anything is typed it offers six quick actions, the windows used last and the next meeting with its Join button; a word written wrong gets the nearest match, and what is not found can be looked up on the web (the words go to Google only when that row is chosen) or asked of Niro. One typed action registry, also on D-Bus. |
| **Niro Snip** | `Super+Shift+S`: a screenshot (the desktop's own area / window / screen picker) opened in an editor: pen, highlighter, arrow, rectangle, text, numbered steps, pixelate to hide what is private, and crop. A button copies the text in the picture (OCR, needs `tesseract`), and another hides e-mail addresses, phone and card numbers and keys it finds (pixelated, undo removes them). Also a ruler, a colour picker, a frame (gradient, rounded corners, shadow), an optional history of snips (`snips` in Search) and an optional upload to an address of your own. Save writes over the screenshot and copies it; Save As keeps a copy; Copy & close (`Ctrl+Enter`). `niro-snip --delay 5` waits first, `niro-snip --full` takes the whole screen, `niro-snip FILE` edits any picture. |
| **Window blur** | Frosted glass behind application windows, with one strength and opacity for everything. |
| **Rounded corners** | Round corners and shadows for every window, including Chrome and Electron apps. |
| **Tile** | A window layout manager for GNOME, off until you switch it on (`Super+Alt+G`): 18 layouts, nine of them made for ultrawide screens (Center stage, Center pair, Wide grid, Four columns, Accordion, Scrolling…), a layout for each workspace and monitor, rules per application (float, tile, send to a workspace), a quick switcher (`Super+Alt+Space`), directional focus and swap, drag a window to a cell of the layout shown as a preview, resize by pulling an edge, profiles, and the `niro-tile` command line. In the panel, picking a layout is one click on its picture. |
| **Emoji, Emulator** | An emoji picker on `Super+.` or `Super+;` with every emoji, 179 kaomoji and about 1,100 text symbols (arrows, maths, Greek, currency, box drawing, accents…), searched by name in English or Indonesian, with its settings in the panel under Search; keeps the Android Emulator window on top. |
| **Profiles** | Save the whole desktop as a profile and switch with one action: four built-ins (Everyday, Deep Work, Creative, Gaming), preview before applying, backups, rollback, import and export. |
| **Niro Devices** | Your Android phones in the island, as many at once as you pair: each one's battery, temperature, network, memory, storage, what it plays and its newest notifications, and its screen in a window you can click and type in, one window per phone. Notifications also arrive as the desktop's, named after their phone. Add your own phone with **Add my phone** (its code shows "OW") and a guest's with **Add a guest**: only your phones get the computer's clipboard, its screen, its relay and your servers' load, memory, disk and network (listed in `~/.config/niro-control/servers.json`, read over SSH every minute); a guest's phone only shows its own things here. The link is the Niro phone app's ([`android/`](android)) over your own network, TLS 1.3 with both keys pinned. Mirroring uses [scrcpy](https://github.com/Genymobile/scrcpy) (`niro-install-scrcpy` gets it where the distribution has none) and needs USB or Wireless debugging. Away from home, phones reach the computer through your own relay ([`niro-relay`](crates/niro-relay)), and `niro-phone screen on` puts the computer's screen on the phones and on other computers, any system, through the same relay. Off until you switch it on in Settings → Island. |
| **Niro board** | An ESP32-S3 assistant with a small screen, as it was: firmware in [`firmware/niro-device`](firmware/niro-device/README.md), protocol in [`docs/device-protocol.md`](docs/device-protocol.md). A board paired before still works, through `Devices1` on D-Bus; the island has no page for it any more. |
| **Niro Control** | The control panel, which opens on **Start here** the first time: what is where, the keys to know and the few choices worth making first. One list of pages at the left, a small copy of your desk where you click the part you want to change (dock, island, look, windows, search), its four most used settings right there and the rest in groups that open in place, search over all 251 settings, what you changed at a glance, undo, Simple and Advanced modes, a shortcut recorder that refuses clashes, per-setting reset, and a light-by-day, dark-by-night schedule and Do Not Disturb hours (Look). A reminder ending in `/daily`, `/weekdays`, `/weekly` or `/monthly` comes back by itself. |

Opacity, blur, blur strength, accent and tint are set once, in **Look**, and the island, dock, search and windows follow.
Light and dark appearance both work, and the panel adapts to narrow windows.

## Niro, the mascot

<p align="center"><img src="docs/images/niro-mascot-poster.png" alt="Niro, the Niro Control mascot: a little blue slime with big eyes, shown in twelve moods from idle to sleepy"></p>

Niro is a small slime (a nod to Rimuru's slime form) that lives in two places and means the same thing in both:

- **On the Niro board's screen**, with its own face for each state: idle, listening, thinking, speaking, happy, alert, sleepy, sad, curious, love, plus waking and searching for Wi-Fi. The daemon can set the mood with `Devices1.Face`. It is drawn by the firmware (anti-aliased, with a jelly body) and previewed on a PC with `firmware/niro-device/test/host`.
- **In the island**, on the Niro Devices page, where it follows your phones: curious with none, listening while a pairing code is open, in love for a moment once one is paired, happy when one comes online, sad when all are away, sleepy when a battery is low. Poke it and it boings. It is also a ninth **Slime** shape for the island's assistant (Settings → Assistant → Shape; best in colour Sky).

It costs nothing when it is not in view: no frames and no timers while the island is closed or the page is off, and under 1% of a core while it is on screen and calm. Notes on how it is drawn and tested are in [`firmware/niro-device/MASCOT.md`](firmware/niro-device/MASCOT.md).

## Screenshots

The island alone at the top (GNOME's top bar is taken away; maximized windows start under the island), with the dock below:

![The Niro island open on a song, with a timer in a circle beside it, and the dock below](docs/images/island-active.png)

Taken from a headless GNOME Shell with an empty account and the default settings (`scripts/screenshots.sh` regenerates them).

| The first page | Profiles |
|---|---|
| ![Control panel, a small desk with the dock chosen](docs/images/panel-home.png) | ![Control panel Profiles page](docs/images/panel-profiles.png) |
| **Look** | **Search: settings** |
| ![Control panel, every setting of Look](docs/images/panel-look.png) | ![Super+Space search finding a Niro setting](docs/images/search-settings.png) |
| **Search: calculator** | **Search: profiles** |
| ![Super+Space search showing a calculator result](docs/images/search-calculator.png) | ![Super+Space search listing profiles](docs/images/search-profiles.png) |
| **Start here** | **About: updates and health** |
| ![Control panel, what is where and the keys to know](docs/images/panel-start.png) | ![Control panel, the version, its updates and the health checks](docs/images/panel-about.png) |
| **Search: before anything is typed** | **The island chosen on the desk** |
| ![Super+Space search with its quick actions](docs/images/search-open.png) | ![Control panel, the island chosen and its four most used settings](docs/images/panel-island.png) |

## Universal Appearance

One shared look with glass for backgrounds and solid text: presets, safe mode, a global switch, per-application rules and an opt-in GTK theme integration (never installed without your consent, always restorable). See [docs/APPEARANCE.md](docs/APPEARANCE.md) for what reaches which application, and what is only documented, not tested.

| Compatibility | GTK apps with the integration (Files, Settings) |
|---|---|
| ![Universal Appearance compatibility report](reports/ui/compatibility.png) | ![GNOME Settings app with the Niro GTK theme integration in dark mode](reports/ui/gtk/settings-dark-on.png) |

## Install

On **Fedora**, from the package repository (the quickest, and it keeps you up to date; see [Updating](#updating) for what to know about it):

```sh
sudo curl -o /etc/yum.repos.d/niro-control.repo https://nerufuyo.github.io/niro-control/niro-control.repo
sudo dnf install niro-control
```

Or build it from this repository (Fedora and Ubuntu/Debian):

```sh
git clone https://github.com/nerufuyo/niro-control.git
cd niro-control
make deps           # build tools and libraries from your distribution (asks for sudo)
make install        # builds the package for this system (.rpm on Fedora, .deb on Ubuntu/Debian) and installs it
```

Log out and in to load the extensions (or run `make activate`: it logs you out for you after a countdown and, once you are back, checks by itself and tells you in a notification), then open **Niro Control** from the applications menu (or run `niro-control`).
`make rpm` or `make deb` only builds the package, into `out/`.

`niro-doctor` (installed with the package) reports whether the eight parts are active in this session, the daemon, the icon and the dock's pin; `niro-doctor --relogin` logs you out when the shell has not loaded Niro yet (and, when GDM is set to log you in by itself, restarts GDM after the logout so you come back without the password: GDM's own timed login does not log anyone in after a logout), `niro-doctor --pin` pins it to the dock.

What `make deps` installs, if you prefer to do it by hand:

| | Fedora | Ubuntu / Debian |
|---|---|---|
| Rust 1.88+, C/C++ compiler | `rust cargo gcc gcc-c++` | `build-essential`, Rust from [rustup](https://rustup.rs) |
| Speech recognition (island-whisper) | `cmake clang-devel vulkan-loader-devel glslc` | `cmake libclang-dev libvulkan-dev glslc` |
| Island shelf window | `gtk4-devel libadwaita-devel glib2-devel` | `libgtk-4-dev` |
| Control panel and extensions | `nodejs npm gjs dconf` | `nodejs npm gjs dconf-cli` |
| Packaging | `rpm-build cpio` | `dpkg-dev cpio` |
| System tray icons, user themes | `gnome-shell-extension-appindicator gnome-shell-extension-user-theme` | `gnome-shell-extensions gnome-shell-extension-appindicator` |

Node 20+ is needed. The first build compiles whisper.cpp and takes a few minutes. Without `glslc` the speech recognition is
built for the CPU only.

On Fedora, if the extensions do not show up after logging in, enable them once: `gnome-extensions enable dock@niro.local`
(and `island@`, `search@`, `blur@`, `corners@`, `emoji@`, `emulator@`). The package sets them on by default through dconf.

## Updating

The island tells you when a newer version is out, and **Update** installs it: on that notice, in the banner Niro Control shows, or in Niro Control → About. It asks for your password, runs `dnf upgrade niro-control` and nothing else, and offers to log out, since GNOME loads the new version at the next login. This needs the package repository below, added once. Niro asks GitHub for the latest release every six hours and sends nothing but the request; turn it off in About.

Updating from 1.6.1 or older on Ubuntu: if Ubuntu Dock or Dash to Dock stayed off after Niro Dock hid it, turn it on again once by hand (the old version did not remember what it had turned off).

Tile window rules: a title pattern that repeats a group with choices or repeats inside, such as `/(ab|cd)+/`, is now refused because it can freeze the desktop. Remove or rewrite such a rule; until then it does not apply and other advanced rules cannot be saved.

On **Fedora**, add the package repository once, then update from Niro Control, or like any package (GNOME Software shows it too):

```sh
sudo curl -o /etc/yum.repos.d/niro-control.repo https://nerufuyo.github.io/niro-control/niro-control.repo
sudo dnf install niro-control        # later: sudo dnf upgrade niro-control
```

To have Fedora install new versions by itself, turn on **Install updates by itself** in Niro Control → About (off until you do; it asks for your administrator password once). That switches on a systemd timer, `niro-control-update.timer`, which once a day runs `dnf upgrade niro-control` and nothing else; turn it off the same way, or `sudo systemctl disable --now niro-control-update.timer`. It needs the repository above.

The packages and the repository are **signed** by the maintainer, and `dnf` refuses any that are not. If you added the repository while it was still unsigned (`grep gpgcheck /etc/yum.repos.d/niro-control.repo` says `gpgcheck=0`), run the `curl` line above once more: nothing checks your updates until you do. Log out and back in after an update: GNOME Shell loads a new version of an extension only at login. On Ubuntu/Debian, download the `.deb` from the releases and open it.

## Repository layout

```
shell/island/   the island: GNOME Shell extension (TypeScript)         island@niro.local
shell/dock/     the dock (TypeScript)                                  dock@niro.local
shell/search/   application search (TypeScript)                        search@niro.local
shell/emulator/ Android Emulator window helper (TypeScript)            emulator@niro.local
shell/blur/     window blur (from Blur my Shell, GPL)                  blur@niro.local
shell/corners/  rounded corners (from Rounded Window Corners, GPL)     corners@niro.local
shell/emoji/    emoji picker (from Emoji Copy, GPL)                    emoji@niro.local
crates/         Rust programs behind the island: daemon, shelf window, speech recognition
firmware/       the Niro board's firmware (ESP-IDF, ESP32-S3) and its host tests
control/        the control panel (TypeScript on GJS) and the shared schema org.niro.control
data/           systemd unit, D-Bus services, fonts, dconf defaults
packaging/      the Debian package
tests/          node and GJS tests
docs/           maintenance notes, the island's guide and D-Bus API, the list of every panel setting
```

## Development

| | |
|---|---|
| `make test` | build the TypeScript; run the node tests, the GJS tests (every setting binds, writes and resets), the Rust tests and, with an Android SDK, the phone app's tests and lint |
| `make test-shell` | a headless GNOME Shell against this checkout, no installed package needed: extensions load, search, appearance, blur rules, tiling, and the island's Controls and Power pages (with a stand-in `nmcli` and a battery the test sets) |
| `make test-dbus` | every D-Bus call the island makes against the real `island-daemon` |
| `make rpm` / `make deb` | build `out/niro-control-<version>-<commits>.<dist>.<arch>.rpm` / `out/niro-control_<version>+git<commits>_amd64.deb` |
| `scripts/set-version.sh X.Y.Z`, `scripts/release.sh` | raise the version in every place it is kept; publish a GitHub release with the RPM and the dnf repository (see [`docs/MAINTAINING.md`](docs/MAINTAINING.md)) |
| `make catalog` | regenerate the control panel's settings catalog from the schemas |
| `make lint` | check the dock's code with Biome |

`gsettings set org.niro.control opacity 70` does what the panel's slider does. See [`docs/MAINTAINING.md`](docs/MAINTAINING.md)
for how the parts talk to each other and where to change things.

## Status

A personal desktop project, shared as it is. Tested on Ubuntu 24.04 (GNOME 46, Wayland, NVIDIA) and Fedora 45 (GNOME 51, Wayland):
on Fedora, all eight extensions enable in a real headless GNOME Shell 51 and the node and GJS tests pass.
The Fedora `.rpm` is installed and used daily on the maintainer's Fedora 45 desktop. Not run on real hardware: a laptop battery, a Wi-Fi adapter and a screen backlight (the island's battery card, Wi-Fi list and brightness slider were tested with stand-ins), opencode itself (its alerts and its Go-plan limits were tested against the same messages and a local server, not against a real opencode), and the Ubuntu package since the Fedora work began. The Niro Device's pairing, reconnection and notifications have run on a real board; its mascot firmware and the island's Niro Device page were tested on a PC and in a headless Shell, not yet on the board's own panel. `docs/UAT.md` is the checklist for a full session.
The island's TypeScript still carries `// @ts-nocheck`: converted from JavaScript, to be typed file by file.

## Credits and licence

GPL-3.0-or-later ([`LICENSE`](LICENSE)). The island and the dock started as forks of
[zickrian/isle](https://github.com/zickrian/isle) (GPL-3.0) and
[vinnytherobot/MacOSDock](https://github.com/vinnytherobot/MacOSDock) (MIT, [`shell/dock/LICENSE`](shell/dock/LICENSE)).
`shell/blur`, `shell/corners` and `shell/emoji` are copies of [Blur my Shell](https://github.com/aunetx/blur-my-shell),
[Rounded Window Corners Reborn](https://github.com/flexagoon/rounded-window-corners) and
[Emoji Copy](https://github.com/felipeftn/emoji-copy), all GPL-3.0, with their licences. The application search and the
control panel are new. The Inter font is under the SIL OFL ([`data/fonts/Inter-LICENSE.txt`](data/fonts/Inter-LICENSE.txt)).
Their copyright notices are kept in the files.
