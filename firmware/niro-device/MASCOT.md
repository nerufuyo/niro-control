# Niro, the mascot

A little drop of frosted glass with a glowing ember in it, that lives on the device's screen and feels what the device is doing. It is drawn in code, not from
pictures, so it can squash, stretch and wobble like jelly, change its face smoothly, and do something of its own now and then:
the same character every time, never quite the same moment.

![The moods](../../docs/images/niro-mascot-moods.png)

The look is Niro's own frosted glass: a milky drop, two shiny black eyes and a small mouth, on black. The ember in it has the colour of what the screen is about
(each page has its own, and red is for what needs you), lights the glass above it and the ground below, and sways like water when Niro moves. It rises as the
microphone hears more, and with an update that arrives.

## Moods

An expression is a *pose*: a few numbers (how wide and tall the body is, how big the eyes are, how the brows tilt, how the
mouth curves). The face eases toward a new pose, so a change is a transition, never a cut.

| Mood | When the device shows it | What it looks like |
|---|---|---|
| `idle` | connected and calm | blinks, looks about, now and then acts (below) |
| `happy` | connected; paired; a message | smiling eyes, a wide smile, a blush, hops, sparkles |
| `listening` | the daemon says so | taller, wide eyes, a small round mouth, sound waves |
| `thinking` | waiting for you to allow it; the daemon says so | looks up, a raised brow, three dots |
| `speaking` | the daemon says so | the mouth opens and closes, a little bounce |
| `alert` | an urgent notification | tall, wide eyes, worried brows, full of red, a shiver, a `!` |
| `curious` | not paired yet | head leans, one brow up, a `?` |
| `sad` | offline; a wrong code; refused | droops, brows up, a tear |
| `sleepy` | left alone for ten minutes | melts low, eyes shut, a bubble at the nose, Zs |
| `love` | the daemon says so | hearts for eyes, a blush, a gentle bob |
| `waking` | boot | rises from a puddle and opens its eyes |
| `searching` | looking for Wi-Fi or for your PC | eyes sweep left and right, a signal that fills in |

The daemon can set `idle`, `listening`, `thinking`, `speaking`, `happy`, `alert`, `sleepy`, `sad`, `curious` and `love` by name
(`Devices1.Face`, or a `face` message); `waking` and `searching` are the device's own.

## Alive

- **Jelly body.** The body is a spring: it squashes when it lands, stretches going up, wobbles after a knock, and keeps its volume
  (wider means lower). The ember in it is another one, slower. The light that it throws on the ground fades as it leaves it.
- **Blinks** at random, now and then twice. **Looks about** by itself while calm.
- **Idle acts**, one every 9 to 20 seconds (seldom once nobody has touched the device for two minutes), never one of the last three: a yawn, a wink with either
  eye, a look around, a grin with a hop, a gum bubble, a sway, a look up on its toes, melting flat and jumping back, hiccups, a spark of its ember that it throws up
  and catches, a sneeze. It yawns most at night and stretches most in the morning.
- **Goes along.** There is one Niro on the device: it jumps from where it is to its place on the next screen, now and then high, or diving out at the bottom and up
  again. At home it knocks the new minute into the clock, and on the player it dances.
- **Between those it is still**, so that nothing has to be drawn.
- **Dozes off** after ten minutes with nothing happening, and wakes when anything does.
- It reacts first to a notification (alert for an urgent one, happy for another), then shows its words.

## How it is made

`main/draw.c` draws every shape as a signed distance field and blends the pixels on its edge by how much of them the shape covers,
so the edges are smooth on a 240 × 240 screen. `main/face.c` holds the poses, the spring and the idle behaviour, and `main/screen.c` places
it: large by itself, smaller on Home and on a page with nothing to list, and on the page's dot everywhere else. `main/ui.c` carries it about. All of it runs on the
PC; how to look at it and test it there is in the [README](README.md#to-change-it).

## To add a mood

Add it to `face_mood_t` in `face.h`, give it a pose in `pose_for` in `face.c` (and anything extra it draws in the `switch` at the end of
`face_draw`), add its name to `face_name`, and look at it with `screen_preview sheet`. To send it from the daemon, add the name to the `Face`
enum in `crates/island-daemon/src/device/proto.rs`.

## In the island

The same slime lives in the island, drawn with Cairo (`shell/island/src/slime.ts`, `slimeDraw.ts`, `slimeView.ts`), with the poses, the spring and the clear glass
that the device had before firmware 0.8.0. It follows the island's own rule for its characters, to cost nothing while it is still:

- **On the Niro Device page** it sits beside the list and shows what is paired: curious with no device, listening while a code is open, alert
  (red) while a device asks to be allowed, in love for a moment when one is paired, happy when one comes online, sad when they are all away,
  sleepy when a battery is low, calm otherwise. Poke it and it boings.
- **As a look for the assistant**: Settings → Assistant → Shape → *Slime* (with the colour *Sky* it is Niro's blue). The bot then wears it wherever
  it appears, with the island's own gestures.

It draws only while it moves: a calm slime is asleep between its blinks and acts, one that is not on screen (the page is not shown, the island is
closed) draws nothing and wakes no timer, and with animations off in GNOME it holds still. Measured in a headless GNOME Shell: with the page open
and the slime calm, about 9 frames a second at 0.9 ms each (under 1% of one core); with the island closed, no frames and no wake-ups.

## What is not known yet

- How it **looks in a real session**: the island was seen in a headless GNOME Shell, not on your screen. The picture above is drawn on the PC by the board's own code.
- How the new look and motion (firmware 0.8.0) **run on the board**: they were tested on the PC only. Its speed there is an estimate.
