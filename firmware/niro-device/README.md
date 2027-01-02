# Niro Device firmware

Firmware for the ESP32-S3 assistant board (a 240 × 240 screen, three buttons, a speaker and a microphone) that pairs with
one user's Niro by a six-digit code and shows the notifications Niro sends it. The protocol is in
[`docs/device-protocol.md`](../../docs/device-protocol.md); the board's pins, and how each was learned, are in
[`docs/device-hardware.md`](../../docs/device-hardware.md).

## What it does

1. Joins the Wi-Fi network you give it over the serial console (`wifi <ssid> <password>`; also `forget`, `unpair`, `restart`, `hw`, which checks every part of the board, and `heat <degrees>`, which tests its protection).
2. Not paired: shows "Press BOOT to pair". In Niro (the Niro Device page) press **Add a device**; on the board press **BOOT**, type the
   six digits with **UP** / **DOWN** (BOOT moves to the next digit, a long BOOT gives up), and allow the device on the PC.
3. Paired: finds the daemon on the local network (mDNS, `_niro-device._tcp`), connects, and shows its pages (below). It answers the
   daemon's pings, reports its signal strength every 30 seconds, and shows a notification (any button dismisses it).
4. If the daemon stops knowing it (it was forgotten on the PC), the screen says so and a long BOOT forgets the pairing here too.

The screen shows [Niro, a little drop of glass with an ember in it](MASCOT.md), whose face follows what the device is doing (waking, looking for Wi-Fi, curious when it is not
paired, happy when it is connected, alert for an urgent notification, sad when offline, sleepy when left alone) and what the daemon sets.

## The screen

![The screens](../../docs/images/niro-device-screens.png)

One thing at a time, on black with nothing behind the words. Each page has its own colour, so that it is known at a glance; red is kept for what needs you.
Niro stands on the dot of the page that is on, and goes along when a tap on **VOL+** brings the next one:

| Page | What it shows |
|---|---|
| Home | the date, the device's own temperature (red when it runs warm), a large clock, and the one thing that matters most now: the focus timer, else what comes next, else the music |
| Computer | the paired computer's processor, GPU, memory and disk: how busy or full, the temperature or the room left, red from 90 % or 90 °C. The GPU is the AMD or NVIDIA one that draws the screen |
| Your own line | what your own program at `~/.config/niro-control/corner` says, the same as in the corners of the screen: `text` large, the parts of `detail` (split at ` · `) under each other, and `title` above, red when its `tone` is `warn` or `bad`; no program, no page |
| AI sessions | what Claude, ChatGPT, OpenCode or DeepSeek did last: the session's name, the result or what it asks, and how long ago; **VOL−** shows an older one, of three |
| Next up | the next three of Island's own events and reminders |
| AI limits | the three fullest limits, when each starts over, red from 80 % |
| Now playing | title, artist and place in the song; **BOOT** pauses, **VOL−** goes to the next. While a song with timed lyrics plays, its words instead: the line sung now large, those before and after it around it, gliding up with the song |
| Device | Wi-Fi, power, temperature, version |

Home comes back after 30 seconds, or as the user set it; while there are words to sing along to, they come by themselves and stay in its place. All of it comes from the paired computer (`info` in the protocol). A notification, an answer or the code
takes the whole screen until it is dealt with. Holding **VOL+** asks a question.

The screen dims after two minutes without news or a button (that, and which way up it is, is set in Island: Controls, Phones, **Settings** on the board's card), and the device slows down, dims and at last switches itself off when it runs
hot: see "Heat" in [the board](../../docs/device-hardware.md).

### How it moves

- A page slides in row by row, like cloth in water, in one of five ways and never the same one twice in a row. What comes over the pages (a notification, an
  answer, the code) opens out of Niro in a circle, and closes into it.
- Niro jumps along to its place on the next screen. At home it mostly walks under the clock before a full minute and knocks the new digit in with its head.
- The bars hold a liquid that swashes when a page comes to a stop. What has been played of a song is a wave that runs while the song does.
- A press is felt at once, whatever moves, and the next one cuts a running turn short: it goes on from the very picture that is on.
- It is all worked out from the time that has passed. There are no stored pictures, nothing is allocated while it draws (two pictures in the PSRAM, 230 KB, are
  kept for the turns), only the rows that change are drawn and sent, and while nothing moves nothing is.

There is no setting for less motion yet: it would have to come from the computer, with the device's other settings.

### To change it

`main/screen.c` draws every one of them from a plain description and runs on the PC too, so a change is looked at and tested there first:

```sh
J=~/esp/esp-idf/components/json/cJSON
gcc -O2 -o /tmp/screens test/host/screen_preview.c main/screen.c main/face.c main/draw.c $J/cJSON.c -Imain -I$J -lm
mkdir -p /tmp/frames && /tmp/screens sheet /tmp/frames && test/host/screen_sheet.py /tmp/frames /tmp/screens.png 8   # needs Pillow
/tmp/screens test       # every screen and mood, with the longest and the oddest texts: nothing cut off, nothing outside
```

`main/ui.c` holds the description on the board, moves Niro and decides what is drawn when. It runs on the PC as well, with a made-up clock and display:

```sh
gcc -O2 -DNIRO_CLOCK -Wl,--wrap=malloc,--wrap=calloc,--wrap=realloc,--wrap=free -o /tmp/ui_test \
    test/host/ui_test.c main/screen.c main/face.c main/draw.c $J/cJSON.c -Imain -Itest/host/stub -I$J -lm
for t in shows presses lasts rests; do /tmp/ui_test $t & done; wait   # the display is right, presses at any time, 2000 pages without a leak or a slowdown, rest
mkdir -p /tmp/film && /tmp/ui_test film /tmp/film && ffmpeg -framerate 50 -i /tmp/film/%05d.ppm -pix_fmt yuv420p /tmp/film.mp4   # a tour of how it moves
```

The times that it prints are estimates. On the board, `hw` on the console says how long a frame takes and how much memory is left.

`main/main.c` says what the buttons and the computer's messages do; `main_test` presses every button and plays the computer:

```sh
gcc -O2 -DNIRO_CLOCK -ffunction-sections -Wl,--gc-sections -o /tmp/main_test \
    test/host/main_test.c main/screen.c main/face.c main/draw.c main/adpcm.c $J/cJSON.c -Imain -Itest/host/stub -I$J -lm && /tmp/main_test
```

The letters are Niro's own Inter, made by `tools/make_font.py`.

## Build

ESP-IDF 5.4 (`~/esp/esp-idf`), with a Python it supports (3.9 to 3.13; the system's 3.15 is too new):

```sh
cd ~/esp/esp-idf && ./install.sh esp32s3 && . ./export.sh
cd firmware/niro-device
idf.py set-target esp32s3 && idf.py build
```

`idf.py menuconfig` → *Niro Device* has what is fixed when it is built: the display's inverted colours, the battery, the microphone's gain.

## Updating over Wi-Fi

A paired board that is connected takes new firmware from the computer, without a cable or a button (since firmware 0.2.0, with a
daemon that knows it):

```sh
cp build/niro-device.bin ~/.local/share/island/device-firmware.tmp
mv ~/.local/share/island/device-firmware.tmp ~/.local/share/island/device-firmware.bin   # taken within 30 seconds
journalctl --user -f | grep firmware
```

If the new firmware crashes or cannot reach the computer within three minutes, the board goes back to the one before it. How it
works: "Updating the firmware" in `docs/device-protocol.md`. The cable is needed for the first install, for a change of
`partitions.csv` or the bootloader, and when both slots are broken.

## Flashing with the cable

**Writing the firmware replaces the one the board came with, which cannot be put back:** only the first 4 MB of its flash was
backed up (`~/niro-device-backups/`), not all of its 5 MB app.

- Enter the bootloader by holding **BOOT** while plugging the USB cable in (pressing it after the board is running does nothing; there
  is no reset button, `EN` on the header to `GND` resets).
- The board's USB link drops easily: a short data cable on a rear port, and do not touch it during the write.
- `idf.py -p /dev/ttyUSB0 flash`, or esptool with the `flash_args` the build leaves in `build/`.

## Tests

The daemon's tests build the firmware's own C for the PC and run it against the daemon, over real sockets:

```sh
firmware/niro-device/test/host/build.sh /tmp/niro-host      # needs ESP-IDF and gcc; prints the two programs it made
NIRO_ESP_SRP_HARNESS=/tmp/niro-host/harness \
    cargo test -p island-daemon -- --ignored agrees_with_the_real_esp_srp          # 1200 SRP sessions against esp_srp.c
NIRO_DEVICE_SIM=/tmp/niro-host/device_sim \
    dbus-run-session -- cargo test -p island-daemon -- --ignored firmware_e2e      # the whole pairing and a connection
```

The microphone's setup, on ESP-IDF's own header for the ESP32-S3 (a second, no daemon):

```sh
firmware/niro-device/test/host/mic_test.sh
```

## Using it

Pair it (BOOT, then type the six digits). Then **hold VOL+** (GPIO 10) and speak; let go to send. The
mascot listens, thinks, and the answer appears on the screen: VOL− turns its pages, BOOT closes it. The PC does the hearing (whisper, set up
in the island's assistant) and the answering (the AI chosen in Settings): an unset-up assistant is said so on the screen. Notifications
(an AI that needs you or is done, a reminder, a meeting, the PC's battery) come the same way, with the mascot's mood to match.

## What is not proven

- **The speaker**: it was unplugged when the board was tested; plug it in and run `hw`, which plays a tone and listens for it.
- **A battery**: the board on hand has none, so the pins that read one are a guess (`docs/device-hardware.md`), and it is off by default.
- `esp_srp`'s own salt handling has a flaw (one salt in 256 is read one byte too long); `srp_device.c` makes the salt itself to avoid it.
