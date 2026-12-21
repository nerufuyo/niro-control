# Phone island

The Niro phone app ([`android/`](../android)) draws a Dynamic Island round the front camera: what is going
on (a call, a song, a route, a timer, a download, an order) and what just happened (a message, a charger, a
device). Nothing it shows leaves the phone.

Two engines draw it:

- **Niro's overlay** (`IslandOverlay.kt`): a window of its own, a black pill round the camera that opens into a
  card below the status bar. Gestures, quick reply, seek bar, second activity, quick actions, calibration. With
  the optional accessibility layer (`IslandOnTop.kt`) the pill sits above the status bar and takes taps.
- **HyperOS's own island** (`HyperIsland.kt`): on Xiaomi phones, Niro posts a focus notification and the system
  draws it. No gestures, replies or second activity. Chosen in Island settings ("Use the phone's own island").

Where the code lives, under `android/app/src/main/java/dev/niro/phone/`:

| File | What |
|---|---|
| `Island.kt` | What to show and when: notifications, media sessions, calls, system broadcasts, the order of activities. |
| `IslandOverlay.kt` | Niro's window: shape, spring, gestures, compact and opened layouts. |
| `HyperIsland.kt` | The HyperOS focus notification. |
| `bridge/*.kt` | Pure logic with JVM tests: settings, calibration, look, activity order, live notification kinds, delivery stages, masking, charge sums. |
| `IslandSettingsActivity.kt` | The settings screen and its "Try it" samples. |

## Capability matrix

Classes, as in the master prompt (§36): **1** public Android API, **2** notification or media integration,
**3** depends on the source app, **4** OEM-specific, **5** needs an extra permission, **6** unavailable to
ordinary apps.

Status: **Seen** = done and seen on a POCO X8 Pro (HyperOS 3). **Built** = done, built and JVM-tested, not seen
on a phone. **Not done**. **Not possible** (class 6). **In progress**.

| Feature | Class | Status |
|---|---|---|
| Cutout detection, pill round the camera | 1 | Seen |
| Manual calibration (left/right, up/down, camera room, height, end width), live on the real pill | 1 | Seen |
| Idle, compact, expanded, second activity, transient, hidden (screen off, locked) | 1 | Seen |
| Hidden while an app hides the status bar (video, game, photo, reader), restored after with what still goes on | 1 | Seen (a photo full screen, 5 quick in-and-outs: one window, no crash) |
| Full screen setting: calls and alarms only (default), nothing, everything | 1 | Built; the default seen |
| Hidden while any app uses a camera (camera app, scanner, video call) | 1 | Seen with the camera app; the flashlight does not count |
| Hidden whenever the screen is sideways (on by default: sideways the camera is at a side) | 1 | Seen in the emulator (pill stayed top middle before) |
| Per-app full screen rules, minimal indicator, gaming overlay, picture-in-picture and split screen as their own states | 1, 5 | Not done: Niro does not ask which app is in front (no usage access) |
| Screen recording or sharing by other apps | 6 | Not possible |
| Spring motion, interruptible, still when system animations are off | 1 | Seen |
| Gestures: tap, long press, double tap, swipes, outside tap | 1 | Seen |
| Haptics (long press, swipe, focus timer end, charge reminder), switch to turn off | 1 | Built |
| Music: cover, artist and album, seek, previous/play/next, cover colour, bars | 2 | Seen (controls shown only if the session says it can) |
| Messages: preview, quick reply (RemoteInput), smart buttons | 2, 3 | Seen |
| Message count on one card for a chat's re-posts | 2, 3 | Built |
| Notification content: everything, sender only, app only (global) | 2 | Built |
| Per-app preview modes | 2 | Not done |
| Codes masked, banks off until turned on, sums masked | 2 | Seen (codes); bank apps not seen |
| Calls: answer, decline, hang up from the call notification | 2, 3 | Built (no real call seen) |
| Navigation: next turn, distance, ETA, arrows (English, Indonesian) | 2, 3 | Seen with the sample; real Maps not seen |
| Delivery stages (Gojek, Grab, Shopee, Tokopedia, Lazada), promos off | 2, 3 | Seen with the sample |
| Delivery driver name, plate, avatar, ETA | 3 | Not done |
| Downloads and progress, completion tick | 2, 3 | Seen with the sample |
| Upload and network speed | 1 | Not done |
| Timers and stopwatches of other apps | 2, 3 | Seen with the sample |
| Quick Timer (5 min) through the clock app | 1, 3 | Seen; Xiaomi's clock opens its own screen despite SKIP_UI |
| Stopwatch: pause, resume, lap, reset | 1 | Seen |
| Focus timer (25/5) | 1 | Seen on the phone in an earlier session |
| Flashlight card with time on and Turn off | 1 | Seen |
| Quick actions on the empty pill: flashlight, timer, stopwatch, focus, camera, internet panel, Bluetooth | 1 | Seen |
| Charging: level, ≈ watts, temperature, progress round the edge | 1 | Seen (simulated with `dumpsys battery`) |
| Unplugged: level and what the charge gave | 1 | Seen (simulated) |
| Charge reminder at 80–100% | 1 | Built |
| Stopping the charge | 6 | Not possible |
| Low battery | 1 | Seen in an earlier session |
| Bluetooth connected and disconnected, flaps grouped | 1, 5 | Built (connect seen earlier) |
| Earbud left, right and case battery | 6 | Not possible: no public API |
| Ringer: silent, vibrate, ring | 1 | Seen in an earlier session |
| Do Not Disturb on and off | 1 | Seen; now off on HyperOS, whose island says it already |
| No internet, back online | 1 | Seen |
| Stepping aside for HyperOS's own islands (clock timer and other focus notifications) | 4 | Seen |
| Profiles: default, work, gaming, driving, sleep, privacy, battery saver | 1 | Seen in an earlier session |
| Gaming mode beyond the Gaming profile (session time, latency, per-game rules) | 1 | Not done |
| FPS, GPU and CPU temperatures of other apps | 6 | Not possible |
| Screen recording state of other apps | 6 | Not possible |
| Volume module, screenshot module | 1, 6 | Not done |
| Calendar, meetings, prayer times | 1, 5 | Not done |
| Weather | 1, 5 | Not done |
| Health Connect, workouts, wellness reminders | 5 | Not done |
| Neru pet (§23) | 1 | Not done |
| Status bar matching (§37): system font at the clock's size and weight, icons at status icon size, offsets, sliders with a live sample beside the clock | 1 | Seen: figures as tall as the clock's (33 px, rows 70 to 102 like the clock's), same stroke (5 px) |
| Closed pill geometry: centred on the camera, two side zones as wide as the wider's content, the camera's room between, figures centred by their outline, symbols normalized to what shows of them, figures in tabular widths | 1 | Seen, measured from screenshots: pill centre on the camera's (634 px), side zones and paddings equal to the pixel, pill 33 to 142 px like HyperOS's own island, symbols and figures centred within 1 px of the pill's middle, 1 % to 100 % and 00:01 to 59:59 without the pill moving |
| Geometry guides (debug builds): `adb shell am broadcast -a dev.niro.phone.dev.SAMPLE --ez guides true` | 1 | Seen |
| Open cards by kind: one large figure at the right (battery level, download share, route distance, a timer's or a call's time), a thin line for progress (the closed pill keeps the ring), order stages as points, round answer and decline buttons, a notification's app and time | 1 | Seen with samples: timer, call, route, download, charging, order; real calls and routes not yet |
| Icon stroke width at run time | 6 | Not possible: a vector drawable's stroke cannot be changed through a public API |
| Taps on the pill inside the status bar without the accessibility layer | 6 | Not possible: the status bar takes them |
| Settings screen | 1 | Seen |
| Compose, Hilt, Room, DataStore | — | Not used: the app keeps plain Views and no dependencies, by decision |

## Permissions

| Permission or access | What for | Without it |
|---|---|---|
| Notification access (`NotificationMirror`) | Notifications and media sessions, the island's whole input | No island at all |
| Display over other apps (`SYSTEM_ALERT_WINDOW`) | Niro's overlay window, and a 1 px see-through window that tells when an app hides the status bar | Only HyperOS's own island, on Xiaomi phones; elsewhere none. The island cannot tell full screen |
| Accessibility service `IslandOnTop` (optional) | A window layer above the status bar: the pill hides only the icons it covers and takes taps. Asks for no events and no screen content | The pill sits in the status bar and cannot be tapped (opened cards can), or under it with "Below the status bar" |
| `BLUETOOTH_CONNECT` | A Bluetooth device's name | The card says "Bluetooth device" |
| `SET_ALARM` (install time) | The quick Timer, through the clock app | — |
| `VIBRATE` (install time) | Taps at a focus timer's end and the charge reminder | — |
| `ACCESS_NETWORK_STATE` (install time) | No internet and back online | — |
| `WRITE_SECURE_SETTINGS` (optional, once over adb) | Hide the phone's own banner while the island shows it (`Quiet.kt`) | The banner shows as well |

The flashlight needs no camera permission. Nothing asks for location, the microphone or root.

## Build and install

```sh
cd android
cp ../../niro-control/android/local.properties .   # once, in a new worktree
JAVA_HOME=$HOME/.jdks/temurin-21 ./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The phones run the debug build (`dev.niro.phone.dev`), so `install -r` keeps their data. When another build
with a higher versionCode is on the phone, add `-d`.

HyperOS sets "Display over other apps" back to ignore a few seconds after each adb install. Wait, then:

```sh
adb shell appops set dev.niro.phone.dev SYSTEM_ALERT_WINDOW allow
```

## Known limits on HyperOS

- Android gives touches in the status bar to the bar: the closed pill there takes taps only with the
  accessibility layer on. With it the pill also stays over the notification shade.
- The accessibility layer's window is never told whether the status bar shows. A second, empty overlay window
  (1 px, alpha 0, never touchable) is, so full screen needs "Display over other apps" whichever layer draws.
  Changes settle for 150 ms, so a swipe that shows the bars for a moment or a video's controls do not flicker it.
- A window with `FLAG_NOT_TOUCHABLE` is drawn at 80% opacity, so the overlay always takes touches in its own
  frame and only changes size before and after a move.
- HyperOS stops apps it thinks idle. Turn on Autostart, set Battery saver to No restrictions and lock Niro in
  Recents (Island settings > If the island stops). The menus differ between HyperOS versions.
- HyperOS draws its own islands for some things: the clock's timer, Do Not Disturb, charging. Niro steps aside
  for focus notifications (the closed pill hides while one is up) and skips Do Not Disturb there. Its charging
  card (off by default) still shows next to the system's.
- Xiaomi's clock app opens its own screen for a timer started from the island.
- Android tells an app neither the status bar's font nor its icon sizes. The status bar matching defaults were
  measured on a POCO X8 Pro (520 dpi): clock figures 33 px tall with 5 px strokes (the system font, medium, 14 sp);
  status icons 40 to 47 px tall (Niro's symbols 17 dp). Its cutout is reported as tall as the whole bar (0 to
  156 px), so it says only where the camera is across; the pill is centred 2.75 dp below the bar's middle on
  HyperOS, where its clock and its own island are centred (measured). With
  airplane mode on, HyperOS moves everything in its bar 4 px up, so the figures are then 2 dp lower than the
  clock; an app cannot see that. Other phones may need the sliders.
- Not yet seen on a phone: real calls, real Maps, the lock screen, landscape, TalkBack, bank apps, real
  delivery-app notifications, a video or a game full screen (only a photo was), the pill's geometry after a
  rotation on the phone (landscape hides it; seen in the emulator only).
- Words in the closed pill wider than 42 dp ("Connected", a long name) are left out, not cut short, so the pill
  stays clear of the status bar's icons; clocks always fit.

## Tests

`android/app/src/test/java/dev/niro/phone/bridge/BridgeTest.kt`, 24 JVM tests, run by `testDebugUnitTest`:

- Smart actions: codes next to their keyword, a zip code is not a code, nothing read while off, links and
  phone numbers.
- Live notifications: a discount is not progress, kinds told apart, progress from the bar then the text, a
  route's distance and instruction, the turn arrow from English and Indonesian words.
- Masking: codes however spaced, a bank's sums and accounts, banks known and chats not.
- Activities: order by weight and newest, a swiped-to one leads but never over a call, swiping goes round.
- Profiles: none silences calls, each quiets what it says.
- Delivery: a stage from the words, offers told from orders, an order ranks between a timer and music.
- Charging: what a charge gave, the reminder says it once from below.
- Calibration: a broken stored value stays on screen.
- Status bar look: a broken stored value keeps the bar's scale.

Scenarios run on the phone are recorded in the pull request, not here.
