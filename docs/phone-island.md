# Phone island

The Niro phone app ([`android/`](../android)) draws a Dynamic Island round the front camera: what is going
on (a call, a song, a route, a timer, a download, an order) and what just happened (a message, a charger, a
device). Nothing it shows leaves the phone.

Two engines draw it:

- **Niro's overlay** (`IslandOverlay.kt`): a window of its own, a black pill round the camera that opens into a
  card below the status bar. Gestures, quick reply, seek bar, a second activity in a circle beside it, quick actions, calibration. With
  the optional accessibility layer (`IslandOnTop.kt`) the pill sits above the status bar and takes taps.
- **HyperOS's own island** (`HyperIsland.kt`): on Xiaomi phones, Niro posts a focus notification and the system
  draws it. No gestures, replies or second activity. Chosen in Island settings ("Use the phone's own island").

Where the code lives, under `android/app/src/main/java/dev/niro/phone/`:

| File | What |
|---|---|
| `Island.kt` | What to show and when: notifications, media sessions, calls, system broadcasts, the order of activities. |
| `IslandOverlay.kt` | Niro's window: shape, spring, gestures, compact and opened layouts. |
| `IslandGlass.kt` | The blurred window under an open card (Android 12 and later, when the system blurs). |
| `HyperIsland.kt` | The HyperOS focus notification. |
| `IslandSources.kt` | What the phone itself says, each off until turned on: network speed, volume, screenshots, the next meeting. |
| `IslandWellness.kt` | Prayer times, water and stand-up reminders, Health Connect steps: when each is due, and its cards. |
| `bridge/*.kt` | Pure logic with JVM tests: settings, calibration, look, activity order, live notification kinds, delivery stages, masking, the messages that wait (`Waiting.kt`), charge sums, speed, meeting links and the next event (`Sources.kt`), prayer times and reminder hours, rain (`Rain.kt`). |
| `IslandSettingsActivity.kt` | The Island tab: its settings and its "Try it" samples. |

![The phone app, light above and dark below: Home, Activity, Icons, Island and Account](images/niro-phone-screens.webp)

The app's other tabs are Home (`MainActivity.kt`: the computer, what Niro has, what waits), Icons
(`IconsActivity.kt`, [NOIR icons on the phone](phone-icons.md)) and Activity (`WorkActivity.kt`: agents, the meeting,
servers and files, going on and done). `NiroScreen.kt` holds what they share: the type, the spacing, the keys, cards and
sheets, and the colours of `res/values/colors.xml`, with their dark versions in `values-night`. The app is light or dark
as the phone is; the island and the NOIR icons are black in both.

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
| Full screen setting: calls and alarms only (default), nothing, everything, a dot only | 1 | Built; the default seen on the phone; all four seen in the emulator (Camera app full screen) |
| Hidden while any app uses a camera (camera app, scanner, video call) | 1 | Seen with the camera app; the flashlight does not count |
| Hidden whenever the screen is sideways (on by default: sideways the camera is at a side) | 1 | Seen in the emulator (pill stayed top middle before) |
| Per-app full screen rules (same as all apps, everything, calls and alarms only, nothing, a dot only). The app in front is asked once, when the 1 px window says full screen began: the last activity `UsageStatsManager.queryEvents` saw resumed and not paused (last hour). Needs Usage access; without it every app follows the rule for all apps | 1, 5 | Seen in the emulator: the Camera app's own rule (dot, everything) over the global one; with Usage access taken away its rule is ignored |
| Minimal indicator ("A dot only"): a 6 dp dot beside the camera in the colour of what matters most going on, nothing when nothing goes on; ringing calls, low battery and a focus timer's end still show in full. The dot's window takes no touch (the system then draws it at 80 %) | 1 | Seen in the emulator: focus timer (amber), route sample (blue), gone when the route ended, a ringing call took the full card and the dot came back after |
| Games: an app with `ApplicationInfo.category` `CATEGORY_GAME` and no rule of its own gets calls and alarms only. Time in front and full screen with the screen on is measured; when a session of 10 minutes or more ends (15 s out of full screen, or another game), a card says "Played N min" | 1, 5 | Built, JVM-tested; not seen: no game on the emulator or the phone checked |
| Picture-in-picture and split screen of other apps as their own states | 6 | Not possible: no public signal. Usage events say only which activities resumed; a window's mode is told to its own app, and otherwise only to an accessibility service that reads windows, which Niro does not ask for |
| Screen recording or sharing by other apps | 6 | Not possible |
| Spring motion, interruptible, still when system animations are off | 1 | Seen |
| Gestures: tap (answered at once; a second one pauses the song on the pill), long press (on the closed pill the quick actions, whatever goes on), swipes (also from a button), outside tap | 1 | Seen |
| A swipe down on the closed pill opens the notification shade, as anywhere on the status bar (through the accessibility service; under the status bar it opens the card) | 1 | Seen on HyperOS |
| What opens a card: news. An app's quiet update of what it said already (`FLAG_ONLY_ALERT_ONCE`) changes the card while it is up; older alerts do not come back by themselves ("+2" after the app's name, swipe sideways; messages wait on the pill); a new song opens one only where the pill takes no tap | 1 | Seen on HyperOS; quiet updates: unit test only |
| The phone's own banners, hidden while the island says what arrives, come back while a camera in use keeps it away (a video call; HyperOS's own Camera app uses a camera Android does not report) | 2 | Built; not yet seen on a phone |
| A notification's card: a tap opens its app (also in the half second it takes to close); a swipe down or a long press opens it whole, all its text, until it is put away (swipe up, a tap outside, the screen going off) | 1 | Seen on HyperOS with samples; another app's notification not tapped yet |
| Haptics (long press, swipe, focus timer end, charge reminder), switch to turn off | 1 | Built |
| Music: cover, artist and album, seek, previous/play/next, cover colour, bars | 2 | Seen (controls shown only if the session says it can) |
| Messages: preview, and one row to answer with: the reply's field, two short answers sent with one press, the app's "Mark as read". Opened whole, all the ready answers (the app's own, the phone's suggestions, then OK, 👍, 🙏, 😂). RemoteInput, also one kept for a watch; the keyboard's own Send key sends. A tick on the pill says the app took it. A reply left half-written is kept, and its message waits | 2, 3 | Seen with the settings' sample: typed, left, taken up again, sent. A real WhatsApp message with this build: not yet |
| Messages that wait: a message whose card closed before it was read stays on the closed pill (who wrote, or how many chats, five at most), also one that came with the screen off, in a call or in full screen. A tap opens it whole, a swipe sideways goes to the next, a swipe up puts it away; read, answered or dismissed elsewhere it goes by itself. Only where the pill takes taps | 2 | Seen with samples; one that came with the screen off, in a call or in full screen: not yet |
| Message count on one card for a chat's re-posts | 2, 3 | Built |
| Notification content: everything, sender only, app only (global) | 2 | Built |
| Per-app preview modes: touch and hold an app in Island settings > Apps (everything, who it is from, only the app, or as for all apps) | 1 | Built; not yet seen on a phone |
| Codes masked, banks off until turned on, sums masked | 2 | Seen (codes); bank apps not seen |
| Calls: answer, decline, hang up from the call notification | 2, 3 | Built (no real call seen) |
| Navigation: next turn, distance, ETA, arrows (English, Indonesian) | 2, 3 | Seen with the sample; real Maps not seen |
| Orders by stage (Gojek, Grab, Shopee, Tokopedia, Lazada, Kopi Kenangan), offers off: the app's words, the arrival time large, a line of steps with the picture of the one it is at; closed, the time and the ring | 2, 3 | Grab: seen with a real food order on the POCO X8 Pro while the shop was preparing it; the other stages with samples. Other apps, a Grab ride, and Kopi Kenangan: unit tests only, their words not seen yet |
| Delivery plate, picture and arrival (minutes or a time), when the app's words and picture carry them | 3 | Arrival seen with a real Grab order; plate unit-tested. The driver's name is not read: apps word it too many ways. A time is also read inside a sentence ("Arriving by 18:20"), in the closed form of the notification, in a countdown, in its long text and in a Live Update's chip; when an app stops saying one, its last stays as "Last estimate 18:20" until the driver arrives: unit tests only, no real order since |
| Orders an app draws itself (`Drawn.kt`): Grab sends no title or text, only its own layout, which is built off screen, its visible words read once and dropped; its offers under the order are left out. Words with no known stage still show, without the line of steps | 3 | Seen with the same Grab order |
| Downloads and progress with the app's own buttons, a tick once done (a paused or failed one just goes) | 2, 3 | Seen with the sample; paused and failed: unit tests only |
| Bluetooth devices coming and going (flaps grouped), with how full they are when they say so (one figure: left, right and case are for system apps only), a card at 20 %, and the level in the quick actions | 2 | Card seen with the sample; real earbuds not seen yet |
| Whatever an app asks Android 16 to keep in sight (a Live Update): its words, how far it is if it says so, and its chip's words in the pill. Services that only run stay off the island | 3 | Unit test only |
| Network speed (off by default): download or upload over about 200 KB/s for 4 s, from the phone's byte counters every 2 s while the screen is on, gone 6 s after it slows; the pill says "↓ 1.2 MB/s", or "↓1.2M" or "1.2M" where that does not fit | 1 | Seen in the emulator with a test download (1.5 and 12.4 MB/s, sampling stops with the screen off); the short forms beside a centred camera not seen |
| Timers and stopwatches of other apps | 2, 3 | Seen with the sample |
| Quick Timer (5 min) through the clock app | 1, 3 | Seen; Xiaomi's clock opens its own screen despite SKIP_UI |
| Stopwatch: pause, resume, lap, reset | 1 | Seen |
| Focus timer (25/5) | 1 | Seen on the phone in an earlier session |
| Flashlight card with time on and Turn off | 1 | Seen |
| Quick actions, on a tap on the empty pill or a long press on any: the day, the battery, what is worn and the steps, then, each with its name and in colour while on: flashlight, timer, stopwatch, focus, camera, internet panel, Bluetooth, screenshot (with the accessibility layer) | 1 | Seen; the screenshot not pressed |
| Charging: level, ≈ watts, temperature, progress round the edge | 1 | Seen (simulated with `dumpsys battery`) |
| Unplugged: level and what the charge gave | 1 | Seen (simulated) |
| Charge reminder at 80–100% | 1 | Built |
| Stopping the charge | 6 | Not possible |
| Low battery | 1 | Seen in an earlier session |
| Earbud left, right and case battery | 6 | Not possible: no public API |
| Ringer: silent, vibrate, ring | 1 | Seen in an earlier session |
| Do Not Disturb on and off | 1 | Seen; now off on HyperOS, whose island says it already |
| No internet, back online | 1 | Seen |
| Stepping aside for HyperOS's own islands (clock timer and other focus notifications) | 4 | Seen |
| Profiles: default, work, gaming, driving, sleep, privacy, battery saver | 1 | Seen in an earlier session |
| Game latency (ping) of other apps | 6 | Not possible: no public API gives another app's network latency |
| FPS, GPU load and CPU or GPU temperatures of other apps | 6 | Not possible: only private or system APIs give them, and Niro shows no figure it did not measure |
| Screen recording state of other apps | 6 | Not possible |
| Volume (off by default): media or ring volume as it changes, with a thin line; read from the audio service when the system settings change, no hidden broadcasts. The phone's own panel shows too | 1 | Seen in the emulator (volume keys) |
| Screenshots (off by default, asks for photo access when turned on): a new picture in a Screenshots folder, its thumbnail, Share and Open | 1, 5 | Seen in the emulator: Share opened the chooser with the picture, Open opened the gallery |
| Calendar, meetings | 1, 5 | Calendar and meetings (off by default, asks for calendar access when turned on): the next event within 10 minutes (not all day, declined or cancelled), its start, a countdown, Join for a Meet, Zoom or Teams link; checked at the next event's time, on calendar changes and when the screen comes on, never polled. Seen in the emulator with a local test calendar. |
| Prayer times, worked out on the phone (sun position; Kemenag: Fajr 20°, Isha 18°, Asr factor 1, ihtiyat; or MWL, Umm al-Qura): a countdown 10 minutes before each, a card at its time. Place from the coarse last known location (asked when turned on) or typed; kept on the phone only. Off by default | 1, 5 | Built; seen in the emulator: location asked and read, today's times for the emulator's test place equal Kemenag's table (Maghrib 1 minute later), countdown and the card at Fajr with the clock moved. JVM test against Kemenag's published times |
| Weather: "Rain soon" from Open-Meteo, off by default; when on, the place to about 1 km is sent when the screen comes on, at most every 30 minutes | 1 | Built; the request was checked against Open-Meteo with a public place; not yet seen on a phone |
| Drink water and stand up reminders: every 1 or 2 hours on the hour within waking hours (08:00 to 22:00 by default), Done and Later (15 min). Skipped, not kept, while the screen is off, in a call or in full screen. Off by default; off in the Gaming, Driving and Sleep profiles | 1 | Built; seen in the emulator with the clock moved: both at once, Done, Later, skipped with the screen off. Later's 15 minutes not waited for |
| Health Connect steps (Android 14 and up, the system's API, no library): today's steps toward a goal (8,000 by default) in the quick panel, a card once the goal is reached; read at most every 15 minutes while the screen is on. Hidden where Health Connect is not in the system | 5 | Built; seen in the emulator: permission screen, its privacy link, refusal (the row then says "Not allowed" and opens Health Connect, where App permissions allow it), "0 of 8,000 steps" read with no Niro screen open (the emulator has no steps). The goal card only as a sample. Health Connect reads only for apps in the foreground; the island's service passed on the emulator, a phone may refuse it (the last figure then stays) |
| Workouts | 5 | Not done: Health Connect gives finished exercise sessions, not a workout going on, so there is no live card to make (none is faked) |
| Neru pet (§23) | — | Left out, by the user's decision |
| Status bar matching (§37): system font at the clock's size and weight, icons at status icon size, offsets, sliders with a live sample beside the clock | 1 | Seen: figures as tall as the clock's (33 px, rows 70 to 102 like the clock's), same stroke (5 px) |
| Closed pill geometry: centred on the camera, two side zones as wide as the wider's content, the camera's room between, figures centred by their outline, symbols normalized to what shows of them, figures in tabular widths | 1 | Seen, measured from screenshots: pill centre on the camera's (634 px), side zones and paddings equal to the pixel, pill 33 to 142 px like HyperOS's own island, symbols and figures centred within 1 px of the pill's middle, 1 % to 100 % and 00:01 to 59:59 without the pill moving |
| Geometry guides (debug builds): `adb shell am broadcast -a dev.niro.phone.dev.SAMPLE --ez guides true` | 1 | Seen |
| Open cards, one layout for every kind: where it comes from, title and words, one large figure at the right (level, share, distance, arrival, speed, time), and one line that fills up to where it is, marked by the app's own symbol, an order's stage or a knob (`Track`); symbols of Niro's own stand in a square of the card's colour, the likeliest button takes that colour; buttons share the line under it evenly from edge to edge, the likeliest last, drawn 36 dp high but taking touches on 48; a song's stand in the middle | 1 | Seen with samples on the POCO X8 Pro: song, charging, order, download, route, timer, message, volume, meeting, call. A timer of another app has no line: its notification does not say how long it was set for |
| Glass icons (`ic_island_*`, `ic_set_*`, `ic_turn_*`): a known silhouette in two layers, a frosted part at 50 % and a solid one for what matters. Colours: ember for Niro, mint done, honey time and warnings, crimson errors, ice information (`IslandTokens`) | 1 | Seen on HyperOS |
| Frosted glass: an open card is a dark tint (`IslandTokens.GLASS`) over the system's own window blur, with a lit top and rim; the closed pill stays the camera's black. Solid when the system does not blur (before Android 12, blurs turned off, power saving). Words keep at least 4.5:1 over a white app (worked out from the colours, not measured on one) | 1 | Seen on HyperOS, with blurs on and off |
| Motion: one spring moves the shape, the glass, the words, the picture (which goes between pill and card) and the line, so a change halfway turns back from where it is; the last card fades out as the next comes in; all at once when the system's animations are off | 1 | Seen on HyperOS, frame by frame; under 0.5% late frames at 120 Hz while recording the screen; no frame drawn while a card stands still, unless it has a clock or a song's bars |
| A second activity in a circle (a ring shows how far it is): at the closed pill's left, where a tap swaps the two and the choice stays while it lasts, and under an open card, where a tap brings its card to the front. At the left because the status bar has more room there: on the POCO X8 Pro 135 px beside the pill, 107 px at the right. Two of a kind (two downloads) keep their order as they go on | 1 | Swap seen on HyperOS with the stopwatch and the focus timer; two downloads of real apps not seen |
| Movement: Full, or Calm (each change is there at once) | 1 | Switch tried on the emulator |
| Quiet at night: from 22:00 to 06:00 as the Sleep profile, whatever profile is chosen. Takes hold at the next thing shown or screen turned on | 1 | Unit-tested |
| The pill dragged to its place on the settings' picture, held at the middle | 1 | Seen on the emulator |
| Icon stroke width at run time | 6 | Not possible: a vector drawable's stroke cannot be changed through a public API |
| Taps on the pill inside the status bar without the accessibility layer | 6 | Not possible: the status bar takes them |
| Settings screen | 1 | Seen |
| Compose, Hilt, Room, DataStore | — | Not used: the app keeps plain Views and no dependencies, by decision |

## Permissions

| Permission or access | What for | Without it |
|---|---|---|
| Notification access (`NotificationMirror`) | Notifications and media sessions, the island's whole input | No island at all |
| `POST_NOTIFICATIONS` (Android 13 and later, asked when the app opens) | Niro's own notifications: the link to the computer, the settings' samples, and Xiaomi's island, which is one | None of them shows |
| Display over other apps (`SYSTEM_ALERT_WINDOW`) | Niro's overlay window, and a 1 px see-through window that tells when an app hides the status bar. That window is there only while a full-screen rule other than "Everything" is set: while any such app window is there, Android posts "displaying over other apps" again at each unlock and deletes its channel when the screen locks, so it cannot be turned off for good | Only HyperOS's own island, on Xiaomi phones; elsewhere none. The island cannot tell full screen |
| Accessibility service `IslandOnTop` (optional) | A window layer above the status bar: the pill hides only the icons it covers and takes taps. Asks for no events and no screen content | The pill sits in the status bar and cannot be tapped (opened cards can), or under it with "Below the status bar" |
| `BLUETOOTH_CONNECT` | A Bluetooth device's name | The card says "Bluetooth device" |
| `SET_ALARM` (install time) | The quick Timer, through the clock app | — |
| `VIBRATE` (install time) | Taps at a focus timer's end and the charge reminder | — |
| `ACCESS_NETWORK_STATE` (install time) | No internet and back online | — |
| `ACCESS_COARSE_LOCATION` (asked when "Rain soon" is turned on) | The place, rounded to about 1 km, sent to Open-Meteo for the next hours' rain | No rain card |
| Usage access (`PACKAGE_USAGE_STATS`, optional, given in the system's settings; Island settings > Apps in full screen asks) | Which app went full screen, asked at that moment only, for its own rule and a game's time. Nothing of it is logged or kept but the one package name, until full screen ends | Every app follows the rule for all apps; no game sessions |
| `WRITE_SECURE_SETTINGS` (optional, once over adb) | Hide the phone's own banner while the island shows it (`Quiet.kt`) | The banner shows as well |
| `READ_MEDIA_IMAGES` (`READ_EXTERNAL_STORAGE` on Android 11 and 12), asked when Screenshots is turned on | A new screenshot's thumbnail, Share and Open. The computer's photo setting grants and revokes the same permission | No screenshot card |
| `READ_CALENDAR`, asked when Calendar and meetings is turned on | The next event's title, start and meeting link, read on the phone | No meeting card |
| `ACCESS_COARSE_LOCATION` (asked when prayer times are turned on) | The place prayer times are worked out for: the last known one if under a day old, else one found then, kept to two decimals (about a kilometre) | The place is typed by hand |
| `health.READ_STEPS` (Health Connect's screen, when steps are turned on) | Today's total of steps | The row says "Not allowed"; nothing is read |

The flashlight needs no camera permission. Nothing asks for the microphone or root, or for location before prayer times are
turned on. The place and the steps stay on the phone: never sent, never logged. Health Connect's "privacy policy" link opens
Island settings with a line on what Niro does with the steps.

## Build and install

Each release from 1.22.0 on has the app as `Niro-Control.apk`. Android installs an update only when the same key signed it;
the certificate's SHA-256 (`apksigner verify --print-certs Niro-Control.apk`) is
`d58f8d7d000e6c388a0d7d5d1166536fce2346b99ec0acb85809d7d091e8acb5`. To build it yourself:

```sh
cd android
echo "sdk.dir=$HOME/Android/Sdk" > local.properties   # once, in a new clone
./gradlew testDebugUnitTest assembleDebug           # JDK 17 to 24 (JAVA_HOME)
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The debug build is an app of its own, "Niro Control Dev" (`dev.niro.phone.dev`), beside the released one: use the island of one of them. `install -r` keeps its data. When another build
with a higher versionCode is on the phone, add `-d`.

HyperOS sets "Display over other apps" back to ignore a few seconds after each adb install. Wait, then:

```sh
adb shell appops set dev.niro.phone.dev SYSTEM_ALERT_WINDOW allow
```

Debug builds draw a sample, labelled "Sample", for `adb shell am broadcast -a dev.niro.phone.dev.SAMPLE --es kind <kind>
--ez open true` (music, charging, call, message, timer, route, delivery, download, bluetooth, multi, prayer, water, stand,
steps).

## Known limits on HyperOS

- Android gives touches in the status bar to the bar: the closed pill there takes taps only with the
  accessibility layer on. With it the pill also stays over the notification shade.
- The accessibility layer's window is never told whether the status bar shows. A second, empty overlay window
  (1 px, alpha 0, never touchable) is, so full screen needs "Display over other apps" whichever layer draws.
  Changes settle for 150 ms, so a swipe that shows the bars for a moment or a video's controls do not flicker it.
- A window with `FLAG_NOT_TOUCHABLE` is drawn at 80% opacity, so the overlay always takes touches in its own
  frame and only changes size before and after a move.
- HyperOS stops apps it thinks idle. Turn on autostart, set Battery saver to No restrictions and lock Niro in
  Recents (Island > If the island stops). The menus differ between HyperOS versions.
- With Xiaomi's "Background autostart" (older: "Autostart") off, as it is for most new apps, the phone starts Niro
  neither after a reboot nor after an update. Android has no public way to read that switch. So Home asks the person to
  look, opens the page (`AutoStartManagementActivity` of the security app, else the app's own page) and lets them say
  that it is done, or put the question away; the permissions page keeps a row for it that never says "on".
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
- The app in front is asked only when full screen begins. An app that took the front while the bars stayed hidden
  keeps the first app's rule until full screen ends; an app resumed over an hour before it went full screen is not
  found and follows the rule for all apps.
- A game's session is measured only while it is full screen in front with the screen on; time in its menus with
  the status bar showing is not counted.
- Words in the closed pill wider than 42 dp ("Connected", a long name) are left out, not cut short, so the pill
  stays clear of the status bar's icons; clocks always fit.

## Tests

`android/app/src/test/java/dev/niro/phone/bridge/BridgeTest.kt` (24) and `WellnessTest.kt` (5), JVM tests run by
`testDebugUnitTest`:

- Smart actions: codes next to their keyword, a zip code is not a code, nothing read while off, links and
  phone numbers.
- Live notifications: a discount is not progress, kinds told apart, progress from the bar then the text, a
  route's distance and instruction, the turn arrow from English and Indonesian words.
- Masking: codes however spaced, a bank's sums and accounts, banks known and chats not.
- Activities: order by weight and newest, a swiped-to one leads but never over a call, swiping goes round.
- Profiles: none silences calls, each quiets what it says.
- Delivery: a stage from the words, offers told from orders, an order ranks between a timer and music.
- Orders drawn by their app: status, arrival and shop from Grab's views, offers left out; a shop's own app (picking up, "received" is not "delivered"); channels that carry only offers.
- Charging: what a charge gave, the reminder says it once from below.
- Prayer times (`WellnessTest.kt`): Makassar on 21 June and 21 December 2024 within 2 minutes of Kemenag's published times
  (they match to the minute), Umm al-Qura's Isha, after Isha comes tomorrow's Fajr, no Fajr where the sun never sinks that far.
- Reminders: on the hour grid from the waking hour, none outside the waking hours.
- Calibration: a broken stored value stays on screen.
- Status bar look: a broken stored value keeps the bar's scale.

`android/app/src/test/java/dev/niro/phone/bridge/FullscreenTest.kt`, 6 JVM tests: an app's own full-screen rule
wins, then a game's default, then the global one; the app in front from resumed and paused events; a game session
counts only its measured stretches, a short one is not said, another game ends the first, starting again changes
nothing.

Scenarios run on the phone are recorded in the pull request, not here.
