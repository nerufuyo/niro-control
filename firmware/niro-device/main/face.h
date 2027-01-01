// Niro, a drop of frosted glass with a glowing ember in it, two shiny eyes and a small mouth. An expression is a pose, a few numbers;
// the body is a spring, so it squashes, stretches and wobbles, the ember in it sways like water, and the face eases toward each pose,
// blinks, looks about and now and then does something of its own, never the same as just before. Between those it is still, so
// that nothing needs drawing. Pure arithmetic and drawing: it runs on the PC too (test/host/screen_preview.c).
#pragma once
#include <stdint.h>

#include "draw.h"

typedef enum {
    FACE_IDLE,       // calm; blinks, looks about, now and then does something of its own (face_act_t)
    FACE_HAPPY,      // smiling eyes, a wide smile, a blush, hops, sparkles
    FACE_LISTENING,  // taller, eyes wide, a small round mouth, sound arcs
    FACE_THINKING,   // looks up and away, a brow, three dots
    FACE_SPEAKING,   // the mouth opens and closes
    FACE_ALERT,      // tall and flushed, wide eyes, a shiver, an exclamation mark
    FACE_WAKING,     // rises from a puddle and opens its eyes (boot)
    FACE_SEARCHING,  // looks left and right, a signal that fills in (no network)
    FACE_CURIOUS,    // one brow up, a small smile, a question mark (not paired)
    FACE_SLEEPY,     // melts low, eyes shut, a bubble at the nose, Zs
    FACE_SAD,        // droops, brows up, a tear (offline)
    FACE_LOVE,       // hearts for eyes
    FACE_COUNT
} face_mood_t;

/** What it does of its own while calm. */
typedef enum {
    ACT_NONE,
    ACT_YAWN,
    ACT_WINK_LEFT,
    ACT_WINK_RIGHT,
    ACT_LOOK,        // looks left and right
    ACT_GRIN,        // a grin and a hop
    ACT_BUBBLE,      // blown at the mouth, and it pops
    ACT_SWAY,
    ACT_PEEK,        // stands on its toes to see what is above it
    ACT_MELT,        // flows out flat, then jumps back into shape
    ACT_HICCUP,      // three of them
    ACT_SPARK,       // a drop of its ember jumps out, and it catches it
    ACT_SNEEZE,
    ACT_COUNT
} face_act_t;

void face_init(uint32_t seed);
/** Changes the expression; the face eases there. */
void face_set(face_mood_t mood);
face_mood_t face_get(void);
/** Something happened: a sleepy face wakes, and the idle clock starts over. */
void face_poke(void);
/** Starts an act now, in the idle mood only. Returns how long it lasts, in seconds. */
float face_act(face_act_t act);
/** What hour of the day it is, 0 to 23: it yawns at night and stretches in the morning. */
void face_hour(int hour);
/** With `seldom` it does something of its own only now and then: nobody is looking. */
void face_calm(bool seldom);

// Whoever carries it about says so here, and the body follows: it leans, stretches, lands and looks.
/** On its way: `lean` -1..1 is the side it goes to, `stretch` 0..1 how fast it rises or falls, `aloft` 0..1 how far it is from the ground. */
void face_fly(float lean, float stretch, float aloft);
/** It lands or is nudged: `hard` (0..1) squashes it, and the ember in it sways by `sway` (-1..1). */
void face_land(float hard, float sway);
/** A hop on the spot, `high` in the face's own units (its body is 133 of them tall). */
void face_hop(float high);
/** It looks there for so many seconds: -12..12 across, -9..9 down. */
void face_look(float x, float y, float seconds);
/** The ember's colour, and how high it stands (0..1, or below 0 for as high as the mood has it). It flows there. */
void face_ember(rgb_t colour, float level);

/** Moves the animation on by `dt_ms`. */
void face_step(int dt_ms);
/** Draws it with its feet at `ground` and its middle at `x`; at a scale of 1 it is 164 pixels wide and stands on row 208. */
void face_draw(uint16_t *px, float x, float ground, float scale);
/** The rows of the picture that it is drawn on there; none (`from` >= `to`) when it is out of it. */
rows_t face_rows(float ground, float scale);
/** A number that changes when the face, drawn at this scale, would look another way than before. */
uint32_t face_looks(float scale);

const char *face_name(face_mood_t mood);
/** The mood a protocol name means ("idle", "happy", ...), or -1. */
int face_from_name(const char *name);
