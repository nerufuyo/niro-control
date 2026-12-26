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

static const char *TAG = "ui";
static SemaphoreHandle_t lock;  // held while a frame is drawn and sent, and while `screen` or the face changes
static screen_t screen = {.progress = -1, .battery = 255};
static uint16_t *backdrop[2];   // sharp and soft: they never change, so they are drawn once
static uint16_t *slide[2];      // the page that leaves and the one that comes, each drawn once and then only moved
static screen_t before;         // what the slide leaves
static bool going_back;
static int64_t slide_at;        // when the slide began; 0 when none is on
static bool changed;
static int64_t page_at;
static volatile int draw_ms, frames_a_second;
// Set for every 20 ms of sound, so without the lock: a wait for the frame being drawn would leave gaps in it.
static volatile float heard;
static volatile bool poked;
static volatile heat_t heat;
static int64_t active_at;       // when something last happened
static int wanted = 80;         // the brightness the user set
static int dim_after_s = 120, dim_to = 40, page_s = 30;  // see ui_idle

static int64_t now_ms(void) { return esp_timer_get_time() / 1000; }
static void take(void) { xSemaphoreTake(lock, portMAX_DELAY); }
static void give(void) { changed = true; xSemaphoreGive(lock); }

/** One picture: the backdrop and the screen on it. */
static void picture(uint16_t *canvas, const screen_t *what, int64_t now) {
    memcpy(canvas, backdrop[screen_soft(what)], CANVAS_W * CANVAS_H * 2);
    screen_draw(canvas, what, now, now / 1000.f);
}

/** Where the screen rests: on the words while a song is sung, else at home. */
static page_t rest(void) { return screen.lyric.count ? PAGE_MUSIC : PAGE_HOME; }

/** Slides from what is shown to `page`, or to session `told_at` of that page. The lock is held. */
static void go(page_t page, int told_at, bool back) {
    before = screen;
    screen.page = page;
    screen.told_at = told_at;
    going_back = back;
    slide_at = -1;  // the task draws both pages and starts the clock
}

static void draw(int64_t now) {
    static int slid;  // frames of the slide so far
    uint16_t *canvas = gfx_canvas();
    if (screen.view != VIEW_PAGES) slide_at = 0;
    if (slide_at < 0) {
        picture(slide[0], &before, now);
        picture(slide[1], &screen, now);
        slide_at = now = now_ms();
        slid = 0;
    }
    float part = slide_at ? screen_slide_part((int)(now - slide_at)) : 1.f;
    if (part < 1.f) {
        screen_slide(canvas, slide[0], slide[1], part, going_back);
        slid++;
    } else {
        if (slide_at) ESP_LOGI(TAG, "slid to page %d: %d frames in %d ms", screen.page, slid, (int)(now - slide_at));
        slide_at = 0;
        picture(canvas, &screen, now);
    }
    if (screen.view != VIEW_PAGES) return;
    screen_dots(canvas, &screen, before.page, part, going_back);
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
    screen.chip_c = (int)(c + .5f);
    heat_t next = heat_next(heat, c);
    // Sleep only when it stays that hot: one wrong reading must not switch the device off.
    static int danger;
    danger = next == HEAT_DANGER ? danger + 1 : 0;
    if (danger && danger < DANGER_READS) next = HEAT_HOT;
    if (next == heat) return;
    ESP_LOGW(TAG, "%.0f C: heat %d, was %d", c, next, heat);
    heat = screen.heat = next;
    speed();
    if (next < HEAT_DANGER) return;
    // Nothing that was left on cools it: everything off for a while, then it starts anew.
    gfx_off();
    esp_deep_sleep(REST_US);
}

/** How long until the next frame of something that moves: smooth while it matters, seldom while nobody looks or it is warm. */
static int frame_gap(int64_t idle) {
    if (slide_at) return 0;
    if (heat >= HEAT_HOT) return 1000;
    if (heat == HEAT_WARM || face_get() == FACE_SLEEPY) return 125;
    if (idle > CALM_AFTER_MS) return 100;
    return face_get() == FACE_IDLE ? 50 : 33;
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

static void task(void *arg) {
    int64_t stepped = now_ms(), drawn = 0, second = stepped;
    int frames = 0;
    for (;;) {
        xSemaphoreTake(lock, portMAX_DELAY);
        int64_t now = now_ms();
        if (poked) {
            face_poke();
            active_at = now;
        }
        poked = false;
        int64_t idle = now - active_at;
        screen.level += (heard - screen.level) * .3f;
        face_step((int)(now - stepped));
        stepped = now;
        if (screen.view == VIEW_PAGES && screen.page != rest() && !slide_at && page_s && (now - page_at) / 1000 >= page_s) go(rest(), 0, rest() < screen.page);
        dim(idle);
        // A screen of words is drawn when it changes, and twice a second for its clocks.
        if (changed || slide_at || screen_glides(&screen, now) || now - drawn >= (screen_moves(&screen) ? frame_gap(idle) : 500)) {
            changed = false;
            drawn = now;
            int64_t from = esp_timer_get_time();
            draw(now);
            draw_ms = (int)((esp_timer_get_time() - from) / 1000);
            gfx_flush();
            frames++;
        }
        if (now - second >= 1000) {
            frames_a_second = (int)(frames * 1000 / (now - second));
            frames = 0;
            second = now;
            watch_heat();
        }
        xSemaphoreGive(lock);
        vTaskDelay(pdMS_TO_TICKS(slide_at ? 1 : 12));
    }
}

void ui_start(const char *name, const char *firmware) {
    lock = xSemaphoreCreateMutex();
    strlcpy(screen.name, name, sizeof screen.name);
    strlcpy(screen.firmware, firmware, sizeof screen.firmware);
    for (int soft = 0; soft < 2; soft++) {
        backdrop[soft] = heap_caps_malloc(CANVAS_W * CANVAS_H * 2, MALLOC_CAP_SPIRAM);
        slide[soft] = heap_caps_malloc(CANVAS_W * CANVAS_H * 2, MALLOC_CAP_SPIRAM);
        if (!backdrop[soft] || !slide[soft]) {
            ESP_LOGE(TAG, "no memory for the pictures");
            abort();
        }
        draw_backdrop(backdrop[soft], soft);
    }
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
    if (calm && screen.info.known && screen.view != VIEW_PAGES) screen.page = rest();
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

void ui_code_entry(const uint8_t digits[6], int cursor) {
    take();
    memcpy(screen.digits, digits, sizeof screen.digits);
    screen.cursor = cursor;
    screen.view = VIEW_CODE;
    give();
}

void ui_notification(const told_t *note) {
    take();
    active_at = now_ms();
    screen.note = *note;
    screen.view = VIEW_NOTE;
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
        go(PAGE_SESSIONS, (screen.told_at + 1) % screen.told_count, false);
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
    screen.view = VIEW_ANSWER;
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
        screen.page = rest();
        screen.view = VIEW_PAGES;
    }
    give();
}

void ui_computer(const char *json) {
    take();
    if (screen_computer(&screen.computer, json) && screen.page == PAGE_OWN && !screen.computer.own.text[0]) {
        screen.page = PAGE_HOME;
        slide_at = 0;
    }
    give();
}

void ui_lyric(const char *json) {
    take();
    int64_t now = now_ms();
    bool had = screen.lyric.count;
    if (screen_lyric(&screen.lyric, json, now)) {
        if (screen.lyric.count) poked = true;  // somebody may be reading: no dimming
        else if (had) page_at = now;           // paused, or between two songs: the player has the page for a while
        if (screen.lyric.count && !had && screen.view == VIEW_PAGES && screen.page == PAGE_HOME) go(PAGE_MUSIC, 0, false);
    }
    give();
}

void ui_next_page(void) {
    take();
    if (screen.view == VIEW_PAGES) {
        go(screen_next(&screen), 0, false);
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

void ui_turn(int turn) {
    take();  // no frame is on its way
    gfx_turn(turn);
    give();
}

heat_t ui_heat(void) { return heat; }
