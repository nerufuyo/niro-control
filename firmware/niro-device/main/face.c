#include "face.h"

#include <math.h>
#include <string.h>

#include "draw.h"

static const rgb_t INK = {21, 22, 27};
static const rgb_t WHITE = {255, 255, 255};
static const rgb_t BLACK = {0, 0, 0};
static const rgb_t RED = {255, 78, 60};
static const rgb_t BLUSH = {255, 120, 110};

#define GROUND 208.f
#define BODY_RX 82.f
#define BODY_RY 58.f

// ---- The pose: everything an expression is. --------------------------------------------------------------------------
typedef struct {
    float sq;               // body: + wide and low, - tall and narrow
    float tip;              // 0..1 the peak
    float tip_dx;           // where it leans
    float eye_gap, eye_dy;  // from the middle, and from the body's centre (up is negative)
    float eye_rx, eye_ry;
    float arch;             // 0 oval .. 1 a smiling eye (^)
    float shut;             // 0 open .. 1 a closed line
    float lid;              // 0..1 of the eye taken away from the top
    float tilt;             // brows: -1 sad .. +1 angry
    float brow_l, brow_r;   // a raised brow on one side alone
    float mouth_hw, mouth_dy, curve, open;
    float blush;
    float level;            // 0..1 how high the ember stands
    float dim;              // 0..1 duller
} pose_t;

static pose_t pose_for(face_mood_t m) {
    pose_t p = {.tip = .75f, .eye_gap = 30, .eye_dy = -4, .eye_rx = 9.5f, .eye_ry = 13.5f, .mouth_hw = 8, .mouth_dy = 24, .curve = .55f, .level = .3f};
    switch (m) {
    case FACE_IDLE: break;
    case FACE_HAPPY:
        p.sq = .05f; p.arch = 1; p.eye_rx = 11; p.mouth_hw = 19; p.curve = 1.1f; p.open = 0; p.blush = 1; p.mouth_dy = 23; p.tip = 1.f; p.level = .42f;
        break;
    case FACE_LISTENING:
        p.sq = -.1f; p.eye_rx = 11.5f; p.eye_ry = 17.f; p.eye_dy = -6; p.mouth_hw = 6; p.curve = 0; p.open = .45f; p.mouth_dy = 26; p.tip = 1.f;
        break;
    case FACE_THINKING:
        p.eye_ry = 12; p.lid = .1f; p.mouth_hw = 7; p.curve = -.1f; p.brow_l = .8f; p.tip_dx = 9; p.mouth_dy = 25;
        break;
    case FACE_SPEAKING:
        p.mouth_hw = 13; p.curve = .3f; p.open = .3f; p.eye_rx = 10; p.tip = .85f;
        break;
    case FACE_ALERT:
        p.sq = -.16f; p.eye_rx = 12; p.eye_ry = 18; p.eye_dy = -8; p.tilt = -.4f; p.mouth_hw = 11; p.curve = -.7f; p.open = .25f; p.mouth_dy = 28;
        p.level = .86f; p.tip = 1.f;
        break;
    case FACE_WAKING:
        p.sq = .04f; p.shut = 1; p.curve = .1f; p.tip = .55f; p.dim = .12f; p.mouth_hw = 6; p.level = .04f;
        break;
    case FACE_SEARCHING:
        p.eye_ry = 12.5f; p.mouth_hw = 6; p.curve = -.15f; p.tip = .6f; p.mouth_dy = 25; p.dim = .1f; p.level = .16f;
        break;
    case FACE_CURIOUS:
        p.tip_dx = -10; p.brow_r = .9f; p.tilt = -.1f; p.mouth_hw = 7; p.curve = .5f; p.eye_ry = 14.5f; p.tip = 1.f;
        break;
    case FACE_SLEEPY:
        p.sq = .03f; p.shut = 1; p.mouth_hw = 5; p.curve = 0; p.tip = .5f; p.dim = .3f; p.eye_dy = 1; p.level = .2f;
        break;
    case FACE_SAD:
        p.sq = .04f; p.eye_ry = 12.5f; p.tilt = -.85f; p.mouth_hw = 9; p.curve = -.6f; p.mouth_dy = 26; p.tip = .5f; p.tip_dx = -3; p.dim = .22f; p.eye_dy = 1; p.level = .08f;
        break;
    case FACE_LOVE:
        p.sq = .03f; p.blush = 1; p.mouth_hw = 15; p.curve = 1.f; p.mouth_dy = 23; p.tip = 1.f; p.level = .55f;
        break;
    default: break;
    }
    return p;
}

// ---- The animation state. ---------------------------------------------------------------------------------------------
static struct {
    face_mood_t mood;
    pose_t pose, target;
    float t, mood_age, idle_age;
    float sq, sqv;              // the body's spring
    float hy, hv;               // a hop: height and speed
    float hop_wait;             // seconds to the next hop in a hopping mood
    float shear;                // a sway
    float blink, blink_phase, next_blink;
    int double_blink;
    float gx, gy, gtx, gty, next_look;
    float talk;
    face_act_t act, acts_before[3];
    float act_t, next_act;
    int hiccups;
    float bubble;               // a bubble at the mouth, 0..1 grown
    float shiver;
    float lean, stretch, aloft; // while it is carried
    float ember[3], ember_to[3], level, level_to;
    float bright, vivid;        // the ember's strongest part, and how far its colour is from grey (0..1)
    float tilt, tiltv;          // the ember's surface: how far it stands out of level, in the face's own units
    int part_of_day;            // 0 day, 1 morning, 2 night
    bool seldom;
    uint32_t rng;
} F;

static const float ACT_S[ACT_COUNT] = {[ACT_YAWN] = 2.8f, [ACT_WINK_LEFT] = 1.1f, [ACT_WINK_RIGHT] = 1.1f, [ACT_LOOK] = 2.6f, [ACT_GRIN] = 1.8f, [ACT_BUBBLE] = 3.2f,
                                       [ACT_SWAY] = 2.4f, [ACT_PEEK] = 2.6f, [ACT_MELT] = 3.f, [ACT_HICCUP] = 2.3f, [ACT_SPARK] = 1.7f, [ACT_SNEEZE] = 1.9f};

static float rnd(void) {
    F.rng ^= F.rng << 13; F.rng ^= F.rng >> 17; F.rng ^= F.rng << 5;
    return (F.rng & 0xFFFFFF) / (float)0x1000000;
}
static float between(float a, float b) { return a + (b - a) * rnd(); }
static float clampf(float v, float lo, float hi) { return v < lo ? lo : v > hi ? hi : v; }

void face_init(uint32_t seed) {
    memset(&F, 0, sizeof F);
    F.rng = seed ? seed : 2463534242u;
    F.mood = FACE_WAKING;
    F.target = F.pose = pose_for(FACE_WAKING);
    F.sq = F.pose.sq;
    F.level_to = -1.f;
    F.blink_phase = -1; F.next_blink = 2.5f; F.next_look = 1.5f; F.next_act = 6.f;
}

face_mood_t face_get(void) { return F.mood; }

/** The body is knocked a little: the spring is struck. */
static void jolt(float v) { F.sqv += v; }

#define GRAVITY 900.f
static void launch(float v) {
    if (F.hy <= .5f) F.hv = v;
}
void face_hop(float high) { launch(sqrtf(2.f * GRAVITY * high)); }

float face_act(face_act_t act) {
    if (F.mood != FACE_IDLE || act <= ACT_NONE || act >= ACT_COUNT) return 0.f;
    F.act = act;
    F.act_t = 0;
    F.hiccups = 0;
    F.acts_before[2] = F.acts_before[1]; F.acts_before[1] = F.acts_before[0]; F.acts_before[0] = act;
    if (act == ACT_GRIN) launch(210.f);
    return ACT_S[act];
}

/** One of its own acts, by the time of day, and none of the last three. */
static face_act_t choose_act(void) {
    //                                     yawn wink wink look grin bubble sway peek melt hiccup spark sneeze
    static const uint8_t OFTEN[3][ACT_COUNT] = {{0, 1, 2, 2, 2, 3, 3, 3, 3, 2, 2, 4, 2}, {0, 3, 2, 2, 2, 3, 2, 2, 6, 2, 1, 4, 2}, {0, 7, 1, 1, 2, 1, 4, 3, 1, 5, 1, 1, 1}};
    int often[ACT_COUNT], all = 0;
    for (int i = 0; i < ACT_COUNT; i++) often[i] = OFTEN[F.part_of_day][i];
    for (int i = 0; i < 3; i++) often[F.acts_before[i]] = 0;
    for (int i = 0; i < ACT_COUNT; i++) all += often[i];
    int act = 0;
    for (int left = (int)(rnd() * all); (left -= often[act]) >= 0;) act++;
    return (face_act_t)act;
}

void face_hour(int hour) { F.part_of_day = hour >= 5 && hour < 10 ? 1 : hour >= 21 || hour < 5 ? 2 : 0; }
void face_calm(bool seldom) { F.seldom = seldom; }

void face_set(face_mood_t mood) {
    if (mood >= FACE_COUNT) return;
    if (mood != F.mood) {
        F.mood_age = 0;
        jolt(mood == FACE_ALERT ? -7.f : mood == FACE_HAPPY ? 5.f : 3.f);
        F.tiltv += rnd() < .5f ? -90.f : 90.f;
    }
    F.mood = mood;
    F.target = pose_for(mood);
    F.idle_age = 0;
    F.act = ACT_NONE;
    F.hop_wait = .2f;
}

void face_poke(void) {
    F.idle_age = 0;
    if (F.mood == FACE_SLEEPY) face_set(FACE_IDLE);
}

void face_fly(float lean, float stretch, float aloft) { F.lean = lean; F.stretch = stretch; F.aloft = aloft; }

void face_land(float hard, float sway) {
    jolt(7.5f * hard);
    F.tiltv += 210.f * sway;
}

void face_look(float x, float y, float seconds) {
    F.gtx = x;
    F.gty = y;
    F.next_look = seconds;
}

static float most(const float c[3]) { return fmaxf(fmaxf(c[0], c[1]), c[2]); }
static float least(const float c[3]) { return fminf(fminf(c[0], c[1]), c[2]); }
/** The ember's colour now. On its way between two it would be grey halfway: it keeps as bright and as far from grey as they are. */
static rgb_t ember_now(void) {
    float hi = most(F.ember), gap = hi - least(F.ember), k = gap > 1.f ? fmaxf(F.vivid * hi / gap, 1.f) : 1.f, c[3];
    for (int i = 0; i < 3; i++) c[i] = (hi - (hi - F.ember[i]) * k) * F.bright / (hi + .01f);
    return (rgb_t){(uint8_t)clampf(c[0], 0.f, 255.f), (uint8_t)clampf(c[1], 0.f, 255.f), (uint8_t)clampf(c[2], 0.f, 255.f)};
}

void face_ember(rgb_t colour, float level) {
    F.ember_to[0] = colour.r; F.ember_to[1] = colour.g; F.ember_to[2] = colour.b;
    F.level_to = level;
    if (most(F.ember) > 0.f) return;
    memcpy(F.ember, F.ember_to, sizeof F.ember);  // the first one is simply there
    F.bright = most(F.ember);
    F.vivid = 1.f - least(F.ember) / F.bright;
}

static void ease(float *cur, float to, float k) { *cur += (to - *cur) * k; }

static void ease_pose(pose_t *c, const pose_t *t, float k) {
    float *a = (float *)c; const float *b = (const float *)t;
    for (size_t i = 0; i < sizeof(pose_t) / sizeof(float); i++) ease(&a[i], b[i], k);
}

static void steer_gaze(float dt) {
    F.next_look -= dt;
    switch (F.mood) {
    case FACE_THINKING: F.gtx = -5; F.gty = -9; break;
    case FACE_LISTENING: case FACE_ALERT: F.gtx = 0; F.gty = 0; break;
    case FACE_SEARCHING: F.gtx = 12 * sinf(F.mood_age * 1.9f); F.gty = -1; break;
    case FACE_SLEEPY: case FACE_WAKING: F.gtx = 0; F.gty = 0; break;
    case FACE_SAD: F.gtx = 0; F.gty = 4; break;
    default:
        if (F.next_look <= 0) {
            float r = rnd();
            if (r < .4f) { F.gtx = 0; F.gty = 0; }
            else if (r < .8f) { F.gtx = between(-11, 11); F.gty = between(-2, 3); }
            else { F.gtx = between(-6, 6); F.gty = between(-8, -3); }
            F.next_look = between(1.6f, 5.f);
        }
    }
}

/** 0 to 1 and back to 0 over `u` 0..1, quick at both ends and steady between. */
static float held(float u) { return clampf(u * 5.f, 0.f, 1.f) * clampf((1.f - u) * 5.f, 0.f, 1.f); }

/** What an act does to the body as it goes on; returns how it bends the spring's rest. */
static float play_act(float dt) {
    float u = F.act_t / ACT_S[F.act];
    F.act_t += dt;
    float now = F.act_t / ACT_S[F.act];
#define PASSES(at) (u < (at) && now >= (at))
    switch (F.act) {
    case ACT_YAWN: return -.09f * held(now);
    case ACT_PEEK: face_look(5.f * sinf(now * 9.f), -9.f, .4f); return -.24f * held(now);
    case ACT_MELT:
        if (PASSES(.84f)) launch(230.f);
        return now < .84f ? .3f * held(now * 1.1f) : 0.f;
    case ACT_HICCUP:
        if (now >= .08f + .3f * F.hiccups && F.hiccups < 3) { launch(130.f); F.tiltv += F.hiccups & 1 ? -90.f : 90.f; F.hiccups++; }
        break;
    case ACT_SPARK:
        face_look(2.f, -9.f * sinf(clampf(now / .8f, 0.f, 1.f) * 3.1416f), .3f);
        if (PASSES(.8f)) face_land(.5f, .5f);
        break;
    case ACT_SNEEZE:
        if (PASSES(.55f)) face_land(1.f, -.9f);
        return now < .55f ? -.16f * now / .55f : 0.f;
    default: break;
    }
#undef PASSES
    return 0.f;
}

void face_step(int dt_ms) {
    float dt = dt_ms / 1000.f;
    if (dt <= 0.f) return;
    if (dt > .1f) dt = .1f;
    F.t += dt; F.mood_age += dt; F.idle_age += dt;
    ease_pose(&F.pose, &F.target, 1.f - expf(-dt * 8.f));

    // Its own acts, while it is calm.
    float bend = 0.f;
    if (F.mood != FACE_IDLE) F.act = ACT_NONE;
    else if (F.act) {
        bend = play_act(dt);
        if (F.act_t >= ACT_S[F.act]) F.act = ACT_NONE;
    } else if ((F.next_act -= dt) <= 0) {
        face_act(choose_act());
        F.next_act = F.seldom ? between(25.f, 60.f) : between(9.f, 20.f);
    }
    if (F.mood == FACE_IDLE && F.idle_age > 600.f) face_set(FACE_SLEEPY);

    steer_gaze(dt);
    ease(&F.gx, F.gtx, 1.f - expf(-dt * (F.mood == FACE_SEARCHING ? 16.f : 10.f)));
    ease(&F.gy, F.gty, 1.f - expf(-dt * 10.f));

    // Hops: a happy slime keeps bouncing, a loving one bobs, the rest hop for a reason.
    if (F.mood == FACE_HAPPY || F.mood == FACE_LOVE) {
        F.hop_wait -= dt;
        if (F.hop_wait <= 0 && F.hy <= .5f) { launch(F.mood == FACE_HAPPY ? 270.f : 170.f); F.hop_wait = F.mood == FACE_HAPPY ? 1.05f : 1.4f; }
    }
    float launched_v = F.hv;
    F.hv -= GRAVITY * dt;
    F.hy += F.hv * dt;
    if (F.hy <= 0.f) {
        if (launched_v < -40.f) face_land(fminf(1.f, -launched_v / 300.f), rnd() < .5f ? -.35f : .35f);  // flat for a moment
        F.hy = 0.f; if (F.hv < 0) F.hv = 0;
    }

    // The body's spring: it rests on the pose's squash, stretches going up and wobbles after a knock.
    float rest = F.pose.sq + bend - .15f * clampf(fabsf(F.hv) / 300.f, 0.f, 1.f) * (F.hy > .5f ? 1.f : 0.f) - .2f * F.stretch;
    if (F.mood == FACE_SPEAKING) rest += .035f * sinf(F.talk);
    F.sqv += (-170.f * (F.sq - rest) - 10.f * F.sqv) * dt;
    F.sq = clampf(F.sq + F.sqv * dt, -.35f, .34f);
    F.shiver = F.mood == FACE_ALERT ? sinf(F.t * 38.f) * 1.8f : 0.f;

    // The ember in it: it flows to its level and colour, and sways on after every move, longer than the body wobbles.
    ease(&F.level, F.level_to >= 0.f ? F.level_to : F.pose.level, 1.f - expf(-dt * 5.f));
    float k = 1.f - expf(-dt * 8.f), bright = most(F.ember_to);
    for (int i = 0; i < 3; i++) ease(&F.ember[i], F.ember_to[i], k);
    ease(&F.bright, bright, k);
    ease(&F.vivid, 1.f - least(F.ember_to) / (bright + .01f), k);
    if (F.mood == FACE_SEARCHING) F.tiltv += 40.f * cosf(F.mood_age * 1.9f) * dt * 8.f;
    if (F.mood == FACE_SPEAKING) F.tiltv += 260.f * sinf(F.talk * .5f) * dt * 4.f;
    F.tiltv += (-190.f * (F.tilt + 16.f * F.lean) - 3.4f * F.tiltv) * dt;
    F.tilt = clampf(F.tilt + F.tiltv * dt, -26.f, 26.f);
    if (fabsf(F.tilt) < .25f && fabsf(F.tiltv) < 3.f) F.tilt = F.tiltv = 0.f;

    // Blinks.
    if (F.blink_phase < 0) {
        F.next_blink -= dt;
        if (F.next_blink <= 0 && F.pose.shut < .5f && F.mood != FACE_LOVE) F.blink_phase = 0;
    } else {
        F.blink_phase += dt / .17f;
        F.blink = F.blink_phase < .5f ? F.blink_phase * 2.f : fmaxf(0.f, 2.f - F.blink_phase * 2.f);
        if (F.blink_phase >= 1.f) {
            F.blink = 0; F.blink_phase = -1;
            if (F.double_blink) { F.double_blink = 0; F.next_blink = between(1.8f, 5.f); }
            else { F.double_blink = rnd() < .2f; F.next_blink = F.double_blink ? .08f : between(1.6f, 5.2f); }
        }
    }
    if (F.mood == FACE_SPEAKING) F.talk += dt * 11.f;

    // A sway: the top leans one way and the other, in an act, a little when curious, and behind when it is carried.
    float sway = -14.f * F.lean;
    if (F.act == ACT_SWAY) sway = 15.f * sinf(F.act_t / ACT_S[ACT_SWAY] * 12.566f) * sinf(F.act_t / ACT_S[ACT_SWAY] * 3.1416f);
    if (F.mood == FACE_CURIOUS) sway = 5.f * sinf(F.t * 1.6f);
    if (F.mood == FACE_SEARCHING) sway = 4.f * sinf(F.mood_age * 1.9f);
    ease(&F.shear, sway, 1.f - expf(-dt * 12.f));
    // A bubble at the mouth: blown up and popped.
    if (F.mood == FACE_SLEEPY) F.bubble = .5f + .5f * sinf(F.t * .9f);
    else if (F.act == ACT_BUBBLE) { float u = F.act_t / ACT_S[ACT_BUBBLE]; F.bubble = u < .8f ? u / .8f : 0.f; }
    else F.bubble = 0.f;
}

/** How high its waves stand: as much as the surface is on the move. */
static float ripple(void) { float r = fabsf(F.tiltv) * .018f; return r < .3f ? 0.f : fminf(r, 4.f); }
static float body_height(void) { return 2.f * BODY_RY / (1.f + F.sq * .85f) + 8.f + 12.f * F.pose.tip; }

uint32_t face_looks(float scale) {
    uint32_t h = 2166136261u;
#define SEEN(v, steps) (h = (h ^ (uint32_t)(int32_t)lrintf((v) * (steps))) * 16777619u)
    const float *pose = (const float *)&F.pose;
    for (size_t i = 0; i < sizeof(pose_t) / sizeof(float); i++) SEEN(pose[i], 10.f);
    const float moved[] = {F.sq * 90.f, F.hy, F.shear, F.gx, F.gy, F.tilt, ripple(), F.level * 130.f, F.shiver, F.aloft * 20.f};
    for (size_t i = 0; i < sizeof moved / sizeof *moved; i++) SEEN(moved[i], 4.f * scale);
    rgb_t ember = ember_now();
    SEEN(ember.r >> 2, 1.f); SEEN(ember.g >> 2, 1.f); SEEN(ember.b >> 2, 1.f);
    SEEN(F.blink, 8.f);
    SEEN(F.bubble, 40.f);
    SEEN(F.mood, 1.f);
    SEEN(F.act ? F.act_t : 0.f, 60.f);
    // Dots, waves, hearts and the like around it never rest.
    if (F.mood != FACE_IDLE && F.mood != FACE_WAKING) SEEN(F.t, 60.f);
#undef SEEN
    return h;
}

rows_t face_rows(float ground, float scale) {
    float over = F.mood != FACE_IDLE ? GROUND - body_height() : F.act == ACT_SPARK ? 64.f : 4.f;  // what is above its head
    float tall = F.hy + body_height() + over;
    int from = (int)floorf(ground - tall * scale) - 3, to = (int)ceilf(ground + 13.f * scale) + 3;
    return (rows_t){from < 0 ? 0 : from, to > CANVAS_H ? CANVAS_H : to};
}

// ---- Drawing ----------------------------------------------------------------------------------------------------------
static void heart(uint16_t *px, float cx, float cy, float s, rgb_t c, float a) {
    draw_circle(px, cx, cy + s * .25f, s * .5f, c, a);
    draw_circle(px, cx - s * .5f, cy - s * .25f, s * .56f, c, a);
    draw_circle(px, cx + s * .5f, cy - s * .25f, s * .56f, c, a);
    draw_line(px, cx - s * .9f, cy + s * .05f, cx, cy + s * 1.1f, s * .42f, c, a);
    draw_line(px, cx + s * .9f, cy + s * .05f, cx, cy + s * 1.1f, s * .42f, c, a);
}

static void sparkle(uint16_t *px, float cx, float cy, float s, rgb_t c, float a) {
    draw_line(px, cx, cy - s, cx, cy + s, s * .28f, c, a);
    draw_line(px, cx - s, cy, cx + s, cy, s * .28f, c, a);
}

static void question(uint16_t *px, float x, float y, float s, rgb_t c, float a) {
    draw_arc_stroke(px, x - 8 * s, x + 8 * s, y, -9 * s, 4.2f * s, c, a);
    draw_line(px, x + 8 * s, y, x + 7 * s, y + 8 * s, 4.2f * s, c, a);
    draw_line(px, x + 7 * s, y + 8 * s, x, y + 13 * s, 4.2f * s, c, a);
    draw_line(px, x, y + 13 * s, x, y + 16 * s, 4.2f * s, c, a);
    draw_circle(px, x, y + 25 * s, 2.8f * s, c, a);
}

static void zee(uint16_t *px, float x, float y, float s, rgb_t c, float a) {
    draw_line(px, x - s, y - s, x + s, y - s, s * .38f, c, a);
    draw_line(px, x + s, y - s, x - s, y + s, s * .38f, c, a);
    draw_line(px, x - s, y + s, x + s, y + s, s * .38f, c, a);
}

/** Sound waves on one side of the body: arcs of a circle, brighter as the wave goes out. */
static void waves(uint16_t *px, float x, float y, int side, rgb_t glow) {
    for (int i = 0; i < 3; i++) {
        float r = 11.f + i * 10.f;
        // A darker colour, not a thinner one: thin strokes would show where they overlap.
        rgb_t c = draw_mix(BLACK, glow, .2f + .8f * (.5f + .5f * sinf(F.t * 6.f - i * 1.1f)));
        for (int k = -3; k < 3; k++) {
            float a0 = k * .2f, a1 = (k + 1) * .2f;
            draw_line(px, x + side * r * cosf(a0), y + r * sinf(a0), x + side * r * cosf(a1), y + r * sinf(a1), 3.2f, c, 1.f);
        }
    }
}

void face_draw(uint16_t *px, float x, float ground_at, float scale) {
    const pose_t *p = &F.pose;
    draw_view(x - 120.f * scale, ground_at - GROUND * scale, scale);

    // Acts bend the pose a little on top of it.
    float shut = p->shut, arch_l = p->arch, arch_r = p->arch, curve = p->curve, open = p->open, lid_l = p->lid, lid_r = p->lid;
    float at = F.act ? clampf(F.act_t / ACT_S[F.act], 0.f, 1.f) : 0.f, swell = sinf(at * 3.14159f);
    float gx = F.gx, gy = F.gy;
    switch (F.act) {
    case ACT_YAWN: shut = fmaxf(shut, swell); open = fmaxf(open, .9f * swell); curve = 0; break;
    case ACT_WINK_LEFT: lid_l = arch_l = swell; curve = fmaxf(curve, .9f * swell); break;
    case ACT_WINK_RIGHT: lid_r = arch_r = swell; curve = fmaxf(curve, .9f * swell); break;
    case ACT_LOOK: gx = 12 * sinf(at * 6.2832f); gy = -1; break;
    case ACT_GRIN: curve = 1.2f; arch_l = arch_r = .85f * swell; break;
    case ACT_PEEK: open = fmaxf(open, .22f * held(at)); break;
    case ACT_MELT: lid_l = lid_r = at < .84f ? .5f * held(at * 1.1f) : 0.f; break;
    case ACT_SNEEZE: shut = at < .6f ? at * 1.6f : 0.f; open = fmaxf(open, at > .5f && at < .72f ? .7f : .2f * swell); break;
    default: break;
    }
    if (F.mood == FACE_SPEAKING) open = p->open + .6f * fabsf(sinf(F.talk)) * (.6f + .4f * sinf(F.talk * .37f));

    // The body, on the light its ember throws on the ground: less of it as it leaves the ground.
    float sq = F.sq, rx = BODY_RX * (1.f + sq), ry = BODY_RY / (1.f + sq * .85f), height = body_height();
    float ground = GROUND - F.hy, cx = 120.f + F.shiver, cy = ground - ry, scale_x = rx / BODY_RX;
    float lift = clampf(F.hy / 70.f + F.aloft, 0.f, 1.f);
    rgb_t ember = ember_now(), glow = draw_mix(ember, WHITE, .45f);
    for (int i = 0; i < 3; i++) draw_ellipse(px, 120, GROUND + 4, (rx + 10 - 14 * i) * (1.f - .35f * lift), (8.f - 2.f * i) * (1.f - .4f * lift), ember, .15f * (1.f - lift) * (1.f - p->dim));
    draw_glass(px, &(glass_t){.cx = cx, .ground = ground, .rx = rx, .height = height, .lean = F.shear + p->tip_dx, .dim = p->dim, .ember = ember, .level = F.level, .tilt = F.tilt, .ripple = ripple(), .phase = F.t * 9.f});

    // The face sits on the body and moves with it: its spacing follows the width, its height the squash. Small, its eyes are larger.
    float near = scale < .3f ? 1.35f : 1.f;
    float face_cy = cy + p->eye_dy * (ry / BODY_RY) + F.shear * .25f;
    float gap = p->eye_gap * scale_x;
    float erx = near * p->eye_rx * (1.f + (scale_x - 1.f) * .4f), ery = near * p->eye_ry * (ry / BODY_RY);

    for (int side = -1; side <= 1; side += 2) {
        float ex = cx + F.shear * .3f + side * gap + gx, ey = face_cy + gy;
        float lid = clampf(side < 0 ? lid_l : lid_r, 0.f, 1.f), arch = side < 0 ? arch_l : arch_r;
        if (F.mood == FACE_LOVE) {
            heart(px, ex, ey - 4, 11.f + 1.5f * sinf(F.t * 5.f), RED, 1.f);
        } else if (arch > .5f && shut < .5f) {
            // A smiling eye: an arch.
            draw_arc_stroke(px, ex - erx * 1.05f, ex + erx * 1.05f, ey + ery * .45f, -erx * .95f, 5.2f * near, INK, 1.f);
        } else if (shut > .5f || F.blink > .9f) {
            draw_line(px, ex - erx, ey + 2, ex + erx, ey + 2, 4.6f * near, INK, 1.f);   // a closed eye
        } else {
            float h = ery * (1.f - .93f * F.blink) * (1.f - .8f * shut) * (1.f - lid * .95f), shift = ery * lid * .9f;  // an eye that is half shut sinks
            draw_ellipse(px, ex, ey + shift, erx, fmaxf(1.8f, h), INK, 1.f);
            if (h > 5.f) {
                draw_ellipse(px, ex - erx * .32f, ey + shift - h * .38f, erx * .34f, h * .2f, WHITE, .95f);   // the shine in the eye
                draw_circle(px, ex + erx * .35f, ey + shift + h * .38f, erx * .13f, WHITE, .6f);
            }
        }
        // Brows: angry down at the middle, sad down at the sides; one raised alone for a thinking or curious look.
        float tilt = p->tilt, br = side < 0 ? p->brow_l : p->brow_r;
        if (fabsf(tilt) > .12f) {
            float in_y = ey - ery * 1.3f + tilt * 7.f, out_y = ey - ery * 1.3f - tilt * 7.f;
            draw_line(px, ex - side * erx * 1.25f, in_y, ex + side * erx * 1.25f, out_y, 4.2f, INK, 1.f);
        }
        if (br > .1f && F.mood != FACE_LOVE) draw_line(px, ex - erx * 1.1f, ey - ery * 1.45f - 3.f * br, ex + erx * 1.1f, ey - ery * 1.45f - 7.f * br, 4.2f, INK, 1.f);
        // Blush.
        if (p->blush > .02f) draw_ellipse(px, ex + side * 15.f, ey + ery + 9.f, 10.5f, 6.2f, BLUSH, .55f * p->blush);
    }

    // The mouth.
    float mw = p->mouth_hw * (1.f + (scale_x - 1.f) * .5f);
    float mx = cx + F.shear * .3f + gx * .35f, my = face_cy + (p->mouth_dy + 4.f) * (ry / BODY_RY) + gy * .3f;
    if (open > .08f && F.mood != FACE_LOVE) {
        float h = 3.5f + open * 15.f, w = mw * (.6f + .4f * (1.f - open * .4f));
        if (F.mood == FACE_LISTENING) w = 6.f + open * 3.f;
        draw_ellipse(px, mx, my + h * .35f, w, h, INK, 1.f);
        if (h > 8.f) draw_ellipse(px, mx, my + h * .75f, w * .6f, h * .35f, RED, .9f);
    } else {
        draw_arc_stroke(px, mx - mw, mx + mw, my, curve * mw * .7f, 3.6f, INK, 1.f);
    }
    // A bubble at the mouth.
    if (F.bubble > .02f) {
        float r = 3.f + F.bubble * 19.f;
        draw_circle(px, mx + 14.f + r * .5f, my - 2.f, r, F.act ? BLUSH : glow, .7f);  // of gum, or asleep at its nose
        draw_ellipse(px, mx + 14.f + r * .5f - r * .35f, my - 2.f - r * .35f, r * .22f, r * .14f, WHITE, .9f);
    }
    // Drops of its ember: one that it throws up and catches, and what a sneeze lets go.
    if (F.act == ACT_SPARK && at < .8f) draw_circle(px, cx + 2.f, ground - height + 8.f - 62.f * sinf(at / .8f * 3.1416f), 7.f, glow, 1.f);
    if (F.act == ACT_SNEEZE && at > .55f) {
        float u = (at - .55f) / .45f;
        for (int i = 0; i < 3; i++) draw_circle(px, mx + 14.f + u * (50.f + 22.f * i), fminf(my - 6.f - 26.f * i * u + (60.f + 12.f * i) * u * u, GROUND), 4.5f - i, glow, 1.f - u);
    }

    // What the mood adds, above and around the slime.
    switch (F.mood) {
    case FACE_THINKING:
        for (int i = 0; i < 3; i++) draw_circle(px, 176 + i * 15, 40 - fmaxf(0.f, sinf(F.t * 5.f - i * .9f)) * 7.f, 4.5f, glow, .95f);
        break;
    case FACE_LISTENING:
        waves(px, cx - rx - 2.f, cy - 6.f, -1, glow);
        waves(px, cx + rx + 2.f, cy - 6.f, 1, glow);
        break;
    case FACE_ALERT: {
        float pulse = .75f + .25f * sinf(F.t * 9.f);
        draw_round_rect(px, 120, 24, 4.8f, 12.f, 3.f, glow, pulse);
        draw_circle(px, 120, 47, 4.8f, glow, pulse);
        break;
    }
    case FACE_CURIOUS:
        question(px, 182, 16 + sinf(F.t * 3.f) * 2.f, .8f, glow, .95f);
        break;
    case FACE_SLEEPY:
        for (int i = 0; i < 3; i++) {
            float ph = fmodf(F.t * .45f + i * .33f, 1.f);
            zee(px, 168 + ph * 26, 96 - ph * 66, 4.5f + i * 1.8f, glow, (1.f - ph) * .9f);
        }
        break;
    case FACE_HAPPY:
        sparkle(px, 194, 66, 8.f + 2.f * sinf(F.t * 4.f), glow, .9f);
        sparkle(px, 48, 82, 5.f + 1.5f * sinf(F.t * 4.f + 1.f), glow, .8f);
        break;
    case FACE_SEARCHING:
        for (int i = 0; i < 3; i++) {
            float on = fmodf(F.t * 1.3f, 3.f) > i ? 1.f : .25f, r = 9.f + i * 8.f;
            draw_arc_stroke(px, 120 - r, 120 + r, 38 - r * .6f + 18, -r * .55f, 3.f, glow, on);
        }
        draw_circle(px, 120, 56, 3.2f, glow, 1.f);
        break;
    case FACE_SAD:
        if (fmodf(F.t, 6.f) < 2.4f) {
            float f = fmodf(F.t, 6.f) / 2.4f;
            draw_ellipse(px, cx - gap - 10, face_cy + ery + 4 + f * 36, 3.2f, 4.6f, glow, 1.f - f);
        }
        break;
    case FACE_LOVE:
        for (int i = 0; i < 3; i++) {
            float ph = fmodf(F.t * .6f + i * .33f, 1.f);
            heart(px, 70 + i * 50, 70 - ph * 50, 5.f, glow, 1.f - ph * .6f);
        }
        break;
    default: break;
    }
    draw_view(0.f, 0.f, 1.f);
}

const char *face_name(face_mood_t m) {
    static const char *names[FACE_COUNT] = {"idle", "happy", "listening", "thinking", "speaking", "alert", "waking", "searching",
                                            "curious", "sleepy", "sad", "love"};
    return m < FACE_COUNT ? names[m] : "?";
}

int face_from_name(const char *name) {
    for (int i = 0; i < FACE_COUNT; i++)
        if (!strcmp(name, face_name((face_mood_t)i))) return i;
    return -1;
}
