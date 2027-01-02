# Niro Control: frosted glass for your whole GNOME desktop

<p align="center"><img src="docs/images/niro-banner.png" alt="Niro Control: frosted glass for your whole GNOME desktop. A glass dock with Niro, the glass mascot, in its middle"></p>

**Niro Control is a suite of GNOME Shell extensions that share one look.** A top-bar island, a dock, Spotlight-style search, window tiling, blur and desktop widgets
arrive as one package. You set their colour, glass and opacity once, in one control panel, and all of them follow.

**Fedora 45 (GNOME 51)** and **Ubuntu 24.04 (GNOME 46)**, on Wayland. Free and open source, GPL-3.0.

```sh
sudo curl -o /etc/yum.repos.d/niro-control.repo https://nerufuyo.github.io/niro-control/niro-control.repo
sudo dnf install niro-control        # Fedora; then log out and in
```

On Ubuntu and Debian you [build the package](#install) with two commands.

[What you get](#what-you-get) · [Screenshots](#screenshots) · [Install](#install) · [Updating](#updating) · [Every feature](docs/FEATURES.md) · [Releases](https://github.com/nerufuyo/niro-control/releases)

![The Niro island open on a song, with a timer in a circle beside it, and the dock below](docs/images/island-active.png)

## What you get

| | |
|---|---|
| **Island** | Music with synced lyrics, calls, timers, quick controls, your next meeting and AI usage, at the top of the screen. It opens in full in one step. |
| **Search** | `Super+Space` opens apps, files and windows, does sums, converts money and time zones, and changes any Niro setting right in its row. |
| **Dock** | Like macOS, with magnification and genie minimise, or like Windows 11, small and centred. Your choice of size, icons and screen edge. |
| **Tile** | 20 window layouts, ten of them made for ultrawide screens, one per workspace or monitor. Off until you press `Super+Alt+G`. |
| **Glass** | Clear glass on the dock, Search, menus and notifications, frosted glass and round corners on your windows. |
| **Desktop widgets** | Clock and weather, calendar, system and music, under your windows. Drag them where you like. |
| **Snip** | `Super+Shift+S` takes a screenshot into an editor that copies its text and hides private details. |
| **Your phones** | Battery, notifications, files and screen of your Android phones, over your own network, with the Niro Control app: `Niro-Control.apk` in the [newest release](https://github.com/nerufuyo/niro-control/releases/latest). Off until you pair one. The app is also an [icon pack](docs/phone-icons.md). |
| **Profiles** | Save the whole desktop and switch it with one action. Preview before, roll back after. |

Every part has its own switch, so you can keep only the ones you want. The details, shortcuts and limits of each are in [docs/FEATURES.md](docs/FEATURES.md).

**What leaves your computer.** There is no Niro account and no telemetry. Weather, currency, translation, word meanings and song lyrics send what is looked up to the services named in
[docs/FEATURES.md](docs/FEATURES.md). The assistant and the AI usage page use your own sign-ins. The check for a new version asks GitHub every six hours; switch it off in About.

## Screenshots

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

## Niro, the mascot

<p align="center"><img src="docs/images/niro-mascot-poster.png" alt="Niro, the Niro Control mascot: a small drop of frosted glass, shown in twelve moods from idle to searching"></p>

Niro is a drop of frosted glass with no colour of its own. It lives on the island's Niro Devices page and follows your phones: curious with none, listening while a pairing code is open, happy when
one comes online, sad when all are away, sleepy when a battery is low. Poke it and it boings. It is also a **Slime** shape for the island's assistant.

It costs nothing out of view: no frames and no timers while the island is closed, and under 1% of a core while it is on screen and calm. The [Niro board](firmware/niro-device/MASCOT.md) and the phone app
each draw their own small Niro.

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

The packages and the repository are **signed** by the maintainer, and `dnf` refuses any that are not. If you added the repository while it was still unsigned (`grep gpgcheck /etc/yum.repos.d/niro-control.repo` says `gpgcheck=0`), run the `curl` line above once more: nothing checks your updates until you do. Log out and back in after an update: GNOME Shell loads a new version of an extension only at login. On Ubuntu/Debian, run `git pull` and `make install` in your copy of this repository.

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
The Fedora `.rpm` is installed and used daily on the maintainer's Fedora 45 desktop. Not run on real hardware: a laptop battery, a Wi-Fi adapter and a screen backlight (the island's battery card, Wi-Fi list and brightness slider were tested with stand-ins), opencode itself (its alerts and its Go-plan limits were tested against the same messages and a local server, not against a real opencode), and the Ubuntu package since the Fedora work began. The Niro Device's pairing, reconnection, notifications, screens, updates over Wi-Fi and protection from heat have run on a real board, one without a battery; its speaker has not been heard yet, and the island's Niro Device page was tested in a headless Shell. `docs/UAT.md` is the checklist for a full session.
The island's TypeScript still carries `// @ts-nocheck`: converted from JavaScript, to be typed file by file.

## Credits and licence

GPL-3.0-or-later ([`LICENSE`](LICENSE)). The island and the dock started as forks of
[zickrian/isle](https://github.com/zickrian/isle) (GPL-3.0) and
[vinnytherobot/MacOSDock](https://github.com/vinnytherobot/MacOSDock) (MIT, [`shell/dock/LICENSE`](shell/dock/LICENSE)).
`shell/blur`, `shell/corners` and `shell/emoji` are copies of [Blur my Shell](https://github.com/aunetx/blur-my-shell),
[Rounded Window Corners Reborn](https://github.com/flexagoon/rounded-window-corners) and
[Emoji Copy](https://github.com/felipeftn/emoji-copy), all GPL-3.0, with their licences. The application search and the
control panel are new. Sending files between the Shelf and a phone, and a button for the one-time code in a phone's notification, are ideas from [Tepi](https://github.com/odlaver/tepi); none of its code, texts or pictures are used. The Inter font is under the SIL OFL ([`data/fonts/Inter-LICENSE.txt`](data/fonts/Inter-LICENSE.txt)).
Their copyright notices are kept in the files.
