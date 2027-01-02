#include "ui.h"

#include <math.h>
#include <string.h>

#include "draw.h"
#include "esp_heap_caps.h"
#include "esp_pm.h"
#include "esp_sleep.h"
#include "esp_log.h"
#include "esp_random.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"
#include "freertos/task.h"
#include "gfx.h"
#include "hw.h"
#include "screen.h"

#define CALM_AFTER_MS 120000
#define REST_US (5 * 60 * 1000000LL)
#define DANGER_READS 10  // one a second
#define OPEN_MS 480      // a screen opens out of the mascot, or goes back into it
#define KNOCK_HIGH 44.f  // its hop under the clock, in its own units: so high that its head meets the digit
#define KNOCK_MS 313     // and how long it takes to get there

static const char *TAG = "ui";
static const rows_t ALL = {0, CANVAS_H};
static SemaphoreHandle_t lock;  // held while a frame is drawn and sent, and while `screen` or the face changes
static screen_t screen = {.progress = -1, .battery = 255, .dialled.digit = -1};
static screen_t before;         // what the display shows: `screen` when it was last drawn
static uint16_t *slide[2];      // the picture that leaves and the one that comes, each drawn once and then only moved
static turn_t turn;             // from the one to the other; TURN_NONE when none is on
static int64_t turn_at;
static int wave;
static spot_t niro;             // where the mascot is: always one, that goes along from screen to screen
static struct { spot_t from, to; int64_t at; int ms; float high; } leap;  // `at` is 0 when it stands
static bool at_clock;           // it waits under the clock's last digit
static bool changed;
static int64_t page_at;
static volatile int draw_ms, frames_a_second;
// Set for every 20 ms of sound, so without the lock: a wait for the frame being drawn would leave gaps in it.
static volatile float heard;
static volatile bool poked, pressed;
static volatile heat_t heat;
static int64_t active_at;       // when something last happened
static int wanted = 80;         // the brightness the user set
static int dim_after_s = 120, dim_to = 40, page_s = 30;  // see ui_idle

static int64_t now_ms(void) { return esp_timer_get_time() / 1000; }
static void take(void) { xSemaphoreTake(lock, portMAX_DELAY); }
static void give(void) { changed = true; xSemaphoreGive(lock); }

/** Where the screen rests: on the words while a song is sung, else at home. */
static page_t rest(void) { return screen.lyric.count ? PAGE_MUSIC : PAGE_HOME; }
static void go(page_t page) {
    screen.page = page;
    screen.told_at = 0;
}

// ---- The mascot's own way -----------------------------------------------------------------------------------------------------
/** It jumps there from wherever it is. Between two pages it now and then jumps high, or dives out of the picture and comes up at the other one. */
static void set_out(spot_t to, int64_t now) {
    float far = hypotf(to.x - niro.x, to.ground - niro.ground), side = to.x < niro.x ? -1.f : 1.f;
    bool small = niro.scale < .2f && to.scale < .2f;
    uint32_t dice = esp_random() % 8;
    leap.from = niro;
    leap.to = to;
    leap.at = now;
    leap.ms = (int)fminf(300.f + far * .8f, 420.f);
    leap.high = small && dice == 0 ? -34.f : small && dice < 3 ? 40.f : to.scale == niro.scale && !small ? 10.f : 16.f + far * .14f;  // below the clock
    face_land(.4f, -.4f * side);
    face_look(9.f * side, leap.high < 0.f ? 6.f : -3.f, .5f);
}

static void carry(int64_t now) {
    spot_t to = screen_spot(&screen);
    if (at_clock) to.x = CLOCK_LAST_X;
    if (to.x != leap.to.x || to.ground != leap.to.ground || to.scale != leap.to.scale) set_out(to, now);
    if (!leap.at) return;
    float u = (now - leap.at) / (float)leap.ms, side = leap.to.x < leap.from.x ? -1.f : 1.f;
    if (u >= 1.f) {
        niro = leap.to;
        leap.at = 0;
        face_fly(0.f, 0.f, 0.f);
        face_land(.7f, .5f * side);
        return;
    }
    float part = u * u * (3.f - 2.f * u), arc = 4.f * u * (1.f - u);
    niro.x = leap.from.x + (leap.to.x - leap.from.x) * part;
    niro.ground = leap.from.ground + (leap.to.ground - leap.from.ground) * part - leap.high * arc;
    niro.scale = leap.from.scale + (leap.to.scale - leap.from.scale) * part;
    face_fly(side * arc, 1.f - arc, fminf(3.f * arc, 1.f));
}

/** The minute at home: most times it walks under the clock's last digit and knocks the new one in with its head, else it looks up at it. */
static void keep_minute(int64_t now) {
    int64_t local = screen_clock_ms(&screen.info, now);
    int into = (int)(local % 60000);
    bool there = screen.view == VIEW_PAGES && screen.page == PAGE_HOME && face_get() == FACE_IDLE && !heat;
    if (!there || (into > 1500 && into < 58200)) at_clock = false;
    else if (into >= 58200 && into < 59000 && ((uint32_t)(local / 60000) * 2654435761u) >> 29 > 1) at_clock = true;
    if (!there || into < 60000 - KNOCK_MS) return;
    if (!at_clock) face_look(9.f, -9.f, 1.2f);
    else if (!leap.at) face_hop(KNOCK_HIGH);
}

/** What it does because of what is going on, beyond its mood. */
static void live(int64_t now) {
    static int64_t beat_at;
    face_ember(screen_colour(&screen), screen.view != VIEW_FACE ? -1.f : screen.progress >= 0 ? screen.progress / 100.f
                                       : face_get() == FACE_LISTENING ? .2f + .6f * screen.level : -1.f);
    if (pressed && !leap.at) face_land(.5f, esp_random() & 1 ? .4f : -.4f);
    pressed = false;
    keep_minute(now);
    carry(now);
    bool dances = screen.view == VIEW_PAGES && screen.page == PAGE_MUSIC && screen.info.music.playing && !screen.lyric.count && !heat;
    if (dances && !leap.at && now - beat_at >= 640) {
        face_hop(30.f);
        beat_at = now;
    }
}

// ---- Pictures ----------------------------------------------------------------------------------------------------------------------
static rows_t join(rows_t a, rows_t b) { return a.from >= a.to ? b : b.from >= b.to ? a : (rows_t){a.from < b.from ? a.from : b.from, a.to > b.to ? a.to : b.to}; }

/** Words lie over everything else now, to be read: the mascot, which brought them, waits beside them and is calm. */
static void lay_over(view_t view) {
    screen.view = view;
    face_set(FACE_IDLE);
}

/** What `what` says, on those rows of `canvas`; while a turn is on, as far as it has come. */
static void words(uint16_t *canvas, const screen_t *what, rows_t rows, int64_t now) {
    draw_only(rows);
    if (!turn.kind || rows.from < turn.rows.from || rows.to > turn.rows.to) screen_draw(canvas, what, now, now / 1000.f);
    int ms = (int)(now - turn_at);
    // A circle around its middle, from nothing to past the corner that is furthest away.
    float u = fminf(ms / (float)OPEN_MS, 1.f), y = niro.ground - 60.f * niro.scale, far = hypotf(fmaxf(niro.x, CANVAS_W - niro.x), fmaxf(y, CANVAS_H - y)) + 4.f;
    if (turn.kind == TURN_SLIDE) screen_slide(canvas, slide[0], slide[1], turn.rows, ms, wave, turn.back);
    if (turn.kind == TURN_OPEN) screen_iris(canvas, slide[1], slide[0], niro.x, y, far * u * (2.f - u), screen_colour(what));
    if (turn.kind == TURN_CLOSE) screen_iris(canvas, slide[0], slide[1], niro.x, y, far * (1.f - u * u), screen_colour(what));
    // The dots stay where they are while the pages over them go.
    if (turn.kind != TURN_OPEN && turn.kind != TURN_CLOSE) screen_dots(canvas, what);
}

static void picture(uint16_t *canvas, const screen_t *what, turn_t for_turn, int64_t now) {
    draw_only(for_turn.rows);
    screen_draw(canvas, what, now, now / 1000.f);
    if (for_turn.kind != TURN_SLIDE) screen_dots(canvas, what);
}

/** What the display shows gives way to what it is to show, at once or in a turn. False while it waits for the end of a turn that reaches further. */
static bool give_way(int64_t now) {
    turn_t next = screen_turn(&before, &screen);
    if (turn.kind && (!next.kind || next.rows.from > turn.rows.from || next.rows.to < turn.rows.to)) return false;
    changed = false;
    if (next.kind) {
        // In the middle of another turn it goes on from there.
        if (turn.kind) {
            words(gfx_canvas(), &before, ALL, now);
            memcpy(slide[0], gfx_canvas(), CANVAS_W * CANVAS_H * sizeof *slide[0]);
        } else picture(slide[0], &before, next, now);
        if (before.view != screen.view || before.page != screen.page) screen_fill(&screen);
        picture(slide[1], &screen, next, now);
        turn = next;
        turn_at = now_ms();
        wave = (wave + 1 + esp_random() % (SCREEN_WAVES - 1)) % SCREEN_WAVES;  // never the same twice in a row
    }
    before = screen;
    return true;
}

/** The clock slows down by itself when nothing runs, and its top speed comes down with the heat. */
static void speed(void) {
    esp_pm_config_t pm = {.max_freq_mhz = heat >= HEAT_HOT ? 80 : heat == HEAT_WARM ? 160 : 240, .min_freq_mhz = 80, .light_sleep_enable = false};
    if (esp_pm_configure(&pm) != ESP_OK) ESP_LOGW(TAG, "the clock keeps its speed");
}

/** Reads the thermometer and does what heat.h says. The lock is held. */
static void watch_heat(void) {
    float c = hw_chip_c();
    if (c <= 0.f) return;
    if (screen.chip_c != (int)(c + .5f)) changed = true;
    screen.chip_c = (int)(c + .5f);
    heat_t next = heat_next(heat, c);
    // Sleep only when it stays that hot: one wrong reading must not switch the device off.
    static int danger;
    danger = next == HEAT_DANGER ? danger + 1 : 0;
    if (danger && danger < DANGER_READS) next = HEAT_HOT;
    if (next == heat) return;
    ESP_LOGW(TAG, "%.0f C: heat %d, was %d", c, next, heat);
    heat = screen.heat = next;
    changed = true;
    speed();
    if (next < HEAT_DANGER) return;
    // Nothing that was left on cools it: everything off for a while, then it starts anew.
    gfx_off();
    esp_deep_sleep(REST_US);
}

/** How long from one frame to the next while something moves: smooth while it matters, seldom while nobody looks or it is warm. */
static int frame_gap(int64_t idle) {
    if (turn.kind || leap.at) return 0;
    if (heat >= HEAT_HOT) return 1000;
    if (heat == HEAT_WARM || face_get() == FACE_SLEEPY) return 125;
    return idle > CALM_AFTER_MS ? 40 : 20;
}

/** Fades the backlight toward what it should be now: the user's, less when nothing happens or it is warm. */
static void dim(int64_t idle) {
    static float now = 100.f;
    static int set = -1;
    float part = face_get() == FACE_SLEEPY ? .15f : dim_after_s && idle / 1000 >= dim_after_s ? dim_to / 100.f : 1.f;
    if (heat && part > (heat == HEAT_WARM ? .5f : .15f)) part = heat == HEAT_WARM ? .5f : .15f;
    float to = wanted * part;
    if (wanted > 0 && to < 4.f) to = 4.f;
    now += fminf(fmaxf(to - now, -1.f), 4.f);  // up at once, down gently
    if ((int)now != set) gfx_backlight(set = (int)now);
}

/** Moves everything on and draws what then looks another way than on the display, and no more: while all is still, nothing. Returns how many
 * milliseconds to leave until the next time. */
static int frame(void) {
    static int64_t stepped, drawn, second, tick;
    static int frames, longest;
    static uint32_t looks;  // how the mascot looks on the display
    static rows_t stood;    // and the rows it is on there
    static bool all = true, lively;
    take();
    int64_t now = now_ms();
    int dt = (int)(now - stepped);
    stepped = now;
    if (poked) {
        face_poke();
        active_at = now;
    }
    poked = false;
    int64_t idle = now - active_at;
    if (!changed) before = screen;  // what flows in it has gone on
    screen.level += (heard - screen.level) * .3f;
    if (screen.view == VIEW_PAGES && screen.page != rest() && !turn.kind && page_s && (now - page_at) / 1000 >= page_s) {
        go(rest());
        changed = true;
    }
    dim(idle);
    bool flowing = screen_flow(&screen, dt);
    face_calm(idle > CALM_AFTER_MS);
    live(now);
    face_step(dt);

    if (turn.kind && now - turn_at >= (turn.kind == TURN_SLIDE ? SCREEN_SLIDE_MS : OPEN_MS)) {
        if (turn.kind == TURN_CLOSE) face_land(.8f, 0.f);
        else if (turn.rows.to == CANVAS_H) screen_swash(&screen);
        turn.kind = TURN_NONE;
        all = true;
    }
    if (changed && give_way(now)) all = true;
    if (!turn.kind && screen_tick(&screen, now) != tick) all = true;
    tick = screen_tick(&screen, now);

    rows_t bands[5], stands = face_rows(niro.ground, niro.scale);
    int n = 0;
    if (turn.kind || all || now - drawn >= frame_gap(idle)) {
        now = now_ms();
        if (!turn.kind) n = screen_live(&screen, now, flowing, bands);
        if (lively && !n) all = true;  // what moved has come to rest: once more, as it stays
        lively = n;
        uint32_t as = face_looks(niro.scale) * 31u + (uint32_t)lrintf(niro.x * 8.f) * 7919u + (uint32_t)lrintf(niro.ground * 8.f);
        bool anew = all || turn.kind || as != looks;
        stood = join(stood, stands);
        if (turn.kind) bands[n++] = join(turn.rows, stood);
        else if (anew) bands[n++] = stood;
        if (all) bands[0] = ALL, n = 1;
        if (anew) {
            looks = as;
            stood = stands;
        }
        if (n) {
            drawn = now;
            all = false;
            frames++;
        }
    }
    int64_t spent = 0;
    for (int i = 0; i < n; i++) {
        int64_t from = esp_timer_get_time();
        words(gfx_canvas(), &screen, bands[i], now);
        if (draw_due(stands.from, stands.to)) face_draw(gfx_canvas(), niro.x, niro.ground, niro.scale);
        spent += esp_timer_get_time() - from;
        gfx_flush(bands[i].from, bands[i].to);
    }
    draw_only(ALL);
    if (spent / 1000 > longest) longest = (int)(spent / 1000);
    if (now - second >= 1000) {
        frames_a_second = (int)(frames * 1000 / (now - second));
        draw_ms = longest;
        frames = longest = 0;
        second = now;
        watch_heat();
        if (screen.info.known) face_hour((int)(screen_clock_ms(&screen.info, now) / 3600000 % 24));
    }
    xSemaphoreGive(lock);
    return turn.kind || leap.at ? 1 : 12;
}

static void task(void *arg) {
    for (;;) vTaskDelay(pdMS_TO_TICKS(frame()));
}

void ui_start(const char *name, const char *firmware) {
    lock = xSemaphoreCreateMutex();
    strlcpy(screen.name, name, sizeof screen.name);
    strlcpy(screen.firmware, firmware, sizeof screen.firmware);
    for (int i = 0; i < 2; i++) {
        slide[i] = heap_caps_malloc(CANVAS_W * CANVAS_H * sizeof *slide[i], MALLOC_CAP_SPIRAM);
        if (!slide[i]) {
            ESP_LOGE(TAG, "no memory for the pictures");
            abort();
        }
    }
    before = screen;
    niro = leap.to = screen_spot(&screen);
    face_init(esp_random());
    active_at = now_ms();
    speed();
    xTaskCreatePinnedToCore(task, "ui", 8192, NULL, 4, NULL, 1);  // away from Wi-Fi, which runs on the first core
}

void ui_mood(face_mood_t mood, const char *caption) {
    take();
    if (mood != face_get() || caption) active_at = now_ms();
    face_set(mood);
    strlcpy(screen.caption, caption ? caption : "", sizeof screen.caption);
    screen.progress = -1;
    bool calm = (mood == FACE_IDLE || mood == FACE_SLEEPY) && !screen.caption[0];
    if (calm && screen.info.known && screen.view != VIEW_PAGES) go(rest());
    screen.view = calm && screen.info.known ? VIEW_PAGES : VIEW_FACE;
    give();
}

void ui_update(int percent) {
    char caption[24];
    snprintf(caption, sizeof caption, "Updating %d%%", percent);
    ui_mood(FACE_THINKING, caption);
    take();
    screen.progress = percent;
    give();
}

void ui_poke(void) { poked = true; }
void ui_press(void) { pressed = true; }

void ui_code_entry(const uint8_t digits[6], int cursor) {
    take();
    screen.dialled.at_ms = screen.view == VIEW_CODE ? now_ms() : 0;
    screen.dialled.digit = -1;
    screen.dialled.cursor = screen.cursor;
    for (int i = 0; i < 6; i++) {
        if (digits[i] == screen.digits[i]) continue;
        screen.dialled.digit = i;
        screen.dialled.was = screen.digits[i];
        screen.dialled.up = digits[i] == (screen.digits[i] + 1) % 10;
    }
    memcpy(screen.digits, digits, sizeof screen.digits);
    screen.cursor = cursor;
    lay_over(VIEW_CODE);
    give();
}

void ui_notification(const told_t *note) {
    take();
    active_at = now_ms();
    screen.note = *note;
    lay_over(VIEW_NOTE);
    give();
}

void ui_told(const told_t *report) {
    take();
    told_t *t = screen.told;
    int at = 0;
    while (at < screen.told_count && t[at].id != report->id) at++;
    if (at == TOLD_MAX) at--;                      // full: the oldest goes
    else if (at == screen.told_count) screen.told_count++;
    memmove(t + 1, t, at * sizeof *t);
    t[0] = *report;
    screen.told_at = 0;
    give();
}

bool ui_older(void) {
    take();
    bool on = screen.view == VIEW_PAGES && screen.page == PAGE_SESSIONS && screen.told_count > 1;
    if (on) {
        screen.told_at = (screen.told_at + 1) % screen.told_count;
        page_at = active_at = now_ms();
    }
    give();
    return on;
}

int ui_answer(const char *text) {
    take();
    active_at = now_ms();
    strlcpy(screen.answer, text, sizeof screen.answer);
    screen.answer_page = 0;
    lay_over(VIEW_ANSWER);
    int pages = screen_answer_pages(screen.answer);
    give();
    return pages;
}

void ui_answer_page(int page) {
    take();
    screen.answer_page = page;
    give();
}

void ui_info(const char *json) {
    take();
    bool first = !screen.info.known;
    if (screen_info(&screen.info, json, now_ms()) && first && screen.view == VIEW_FACE && face_get() == FACE_IDLE && !screen.caption[0]) {
        go(rest());
        screen.view = VIEW_PAGES;
    }
    give();
}

void ui_computer(const char *json) {
    take();
    if (screen_computer(&screen.computer, json) && screen.page == PAGE_OWN && !screen.computer.own.text[0]) go(PAGE_HOME);
    give();
}

void ui_lyric(const char *json) {
    take();
    int64_t now = now_ms();
    bool had = screen.lyric.count;
    if (screen_lyric(&screen.lyric, json, now)) {
        if (screen.lyric.count) poked = true;  // somebody may be reading: no dimming
        else if (had) page_at = now;           // paused, or between two songs: the player has the page for a while
        if (screen.lyric.count && !had && screen.view == VIEW_PAGES && screen.page == PAGE_HOME) go(PAGE_MUSIC);
    }
    give();
}

void ui_next_page(void) {
    take();
    if (screen.view == VIEW_PAGES) {
        go(screen_next(&screen));
        page_at = active_at = now_ms();
        face_poke();
    }
    give();
}

void ui_status(int rssi, uint8_t battery, bool charging, bool wake) {
    take();
    screen.rssi = rssi;
    screen.battery = battery;
    screen.charging = charging;
    screen.wake = wake;
    give();
}

void ui_level(float level) { heard = fminf(fmaxf(level, 0.f), 1.f); }

void ui_speed(int *ms, int *fps) {
    *ms = draw_ms;
    *fps = frames_a_second;
}

void ui_brightness(int percent) { wanted = percent < 0 ? 0 : percent > 100 ? 100 : percent; }

void ui_idle(int after_s, int percent, int home_s) {
    dim_after_s = after_s;
    dim_to = percent;
    page_s = home_s;
}

void ui_turn(int turn_to) {
    take();  // no frame is on its way
    gfx_turn(turn_to);
    give();
}

heat_t ui_heat(void) { return heat; }
