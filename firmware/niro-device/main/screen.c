#include "screen.h"

#include <math.h>
#include <stdio.h>
#include <string.h>
#include <time.h>

#include "cJSON.h"
#include "draw.h"

// On black, one colour for each page, so that it is known at a glance; HOT is kept for what needs the user.
static const rgb_t BLACK = {0, 0, 0}, PAPER = {255, 250, 240}, QUIET = {164, 168, 178}, FAINT = {50, 53, 60};
static const rgb_t EMBER = {255, 138, 76}, MINT = {92, 232, 178}, LIME = {190, 232, 96}, VIOLET = {178, 158, 255}, SKY = {98, 188, 255}, SUN = {255, 206, 84},
                   PINK = {255, 132, 178}, STEEL = {170, 188, 208}, HOT = {255, 84, 62};

#define MARGIN 14
#define WIDE (CANVAS_W - 2 * MARGIN)
#define TITLE_Y 9
#define TOP 38       // where a page's own begins
#define END 203      // and ends: below it are the dots, and the mascot on them
#define DOTS_Y 234.f
#define CLOCK_Y 36   // the clock's digits: their first row, and how tall they are
#define CLOCK_TALL 57
#define ROLL_MS 1100 // a new minute rolls in

static float clampf(float v, float lo, float hi) { return v < lo ? lo : v > hi ? hi : v; }

// ---- What the computer says -------------------------------------------------------------------------------------------------
static void copy_text(char *out, size_t cap, const cJSON *v) {
    const char *src = cJSON_IsString(v) ? v->valuestring : "";
    size_t n = strnlen(src, cap - 1);
    while (n && ((uint8_t)src[n] & 0xC0) == 0x80) n--;
    memcpy(out, src, n);
    out[n] = 0;
}
static void copy(char *out, size_t cap, const cJSON *from, const char *key) { copy_text(out, cap, cJSON_GetObjectItem(from, key)); }
static int number(const cJSON *from, const char *key) {
    const cJSON *v = cJSON_GetObjectItem(from, key);
    return cJSON_IsNumber(v) ? v->valueint : 0;
}

int64_t screen_clock_ms(const info_t *i, int64_t now_ms) { return i->local_ms + now_ms - i->at_ms; }

bool screen_info(info_t *out, const char *json, int64_t now_ms) {
    cJSON *msg = cJSON_Parse(json);
    const cJSON *now = msg ? cJSON_GetObjectItem(msg, "now") : NULL;
    if (!cJSON_IsNumber(now)) {
        cJSON_Delete(msg);
        return false;
    }
    info_t i = {.known = true, .at_ms = now_ms, .local_ms = (int64_t)now->valuedouble * 1000};
    // The computer sends whole seconds, so what it sends is late by up to one: the clock that runs here goes on, and may only fall back a little.
    int64_t runs = screen_clock_ms(out, now_ms) - 1;
    if (out->known && runs > i.local_ms && runs < i.local_ms + 2000) i.local_ms = runs;
    const cJSON *item;
    cJSON_ArrayForEach(item, cJSON_GetObjectItem(msg, "next")) {
        if (i.next_count == 3) break;
        copy(i.next[i.next_count].title, sizeof i.next[0].title, item, "title");
        copy(i.next[i.next_count++].when, sizeof i.next[0].when, item, "when");
    }
    cJSON_ArrayForEach(item, cJSON_GetObjectItem(msg, "ai")) {
        if (i.ai_count == 3) break;
        copy(i.ai[i.ai_count].name, sizeof i.ai[0].name, item, "name");
        i.ai[i.ai_count].percent = (int)clampf(number(item, "percent"), 0, 100);
        i.ai[i.ai_count++].resets_s = number(item, "resets");
    }
    const cJSON *music = cJSON_GetObjectItem(msg, "music"), *timer = cJSON_GetObjectItem(msg, "timer");
    if (cJSON_IsObject(music)) {
        i.music.there = true;
        i.music.playing = cJSON_IsTrue(cJSON_GetObjectItem(music, "playing"));
        i.music.position_s = number(music, "position");
        i.music.length_s = number(music, "length");
        copy(i.music.title, sizeof i.music.title, music, "title");
        copy(i.music.artist, sizeof i.music.artist, music, "artist");
    }
    if (cJSON_IsObject(timer)) {
        i.timer.there = true;
        i.timer.running = cJSON_IsTrue(cJSON_GetObjectItem(timer, "running"));
        i.timer.left_s = number(timer, "left");
        copy(i.timer.label, sizeof i.timer.label, timer, "label");
    }
    cJSON_Delete(msg);
    *out = i;
    return true;
}

bool screen_computer(computer_t *out, const char *json) {
    cJSON *msg = cJSON_Parse(json);
    const cJSON *rows = msg ? cJSON_GetObjectItem(msg, "rows") : NULL, *own = msg ? cJSON_GetObjectItem(msg, "own") : NULL, *item;
    if (!cJSON_IsArray(rows)) {
        cJSON_Delete(msg);
        return false;
    }
    computer_t c = {0};
    cJSON_ArrayForEach(item, rows) {
        if (c.count == 4) break;
        copy(c.rows[c.count].name, sizeof c.rows[0].name, item, "name");
        copy(c.rows[c.count].note, sizeof c.rows[0].note, item, "note");
        c.rows[c.count].percent = (int)clampf(number(item, "percent"), 0, 100);
        c.rows[c.count++].high = cJSON_IsTrue(cJSON_GetObjectItem(item, "high"));
    }
    copy(c.own.title, sizeof c.own.title, own, "title");
    copy(c.own.text, sizeof c.own.text, own, "text");
    copy(c.own.detail, sizeof c.own.detail, own, "detail");
    c.own.high = cJSON_IsTrue(cJSON_GetObjectItem(own, "high"));
    cJSON_Delete(msg);
    *out = c;
    return true;
}

/** The song's lines: the one sung is large, unless that leaves no room for the next, and those around it smaller. How many rows it takes, and
 * how high they are. */
static int verse_rows(const char *text, bool sung, const font_t **font, int *high) {
    *font = sung ? &FONT_TITLE : &FONT_BODY;
    *high = sung ? 27 : 22;
    int rows = draw_paragraph(NULL, 0, 0, WIDE, *high, 0, 0, false, TEXT_LEFT, *font, PAPER, 1.f, text);
    if (sung && rows > 3) {
        rows = verse_rows(text, false, font, high);
        if (rows * *high > 170) {
            *font = &FONT_SMALL;
            *high = 17;
            rows = draw_paragraph(NULL, 0, 0, WIDE, *high, 0, 0, false, TEXT_LEFT, *font, PAPER, 1.f, text);
        }
    }
    return rows;
}
#define VERSE_GAP 8
static int verse_top(int height) {
    int y = 106 - height / 2;
    return y < 24 ? 24 : y;
}

bool screen_lyric(lyric_t *out, const char *json, int64_t now_ms) {
    cJSON *msg = cJSON_Parse(json);
    const cJSON *lines = msg ? cJSON_GetObjectItem(msg, "lines") : NULL, *item;
    if (!cJSON_IsArray(lines)) {
        cJSON_Delete(msg);
        return false;
    }
    lyric_t l = {.at_ms = now_ms};
    cJSON_ArrayForEach(item, lines) {
        if (l.count == LYRIC_MAX) break;
        copy_text(l.lines[l.count++], sizeof l.lines[0], item);
    }
    l.at = (int)clampf(number(msg, "at"), 0, l.count ? l.count - 1 : 0);
    cJSON_Delete(msg);
    // The line after the one before it glides up into its place; after a jump in the song it is simply there.
    const char *was = out->lines[out->at], *is = l.lines[l.at];
    if (out->count && l.count && ((l.at && !strcmp(l.lines[l.at - 1], was)) || (out->at + 1 < out->count && !strcmp(is, out->lines[out->at + 1])))) {
        const font_t *font;
        int high, rows = verse_rows(was, true, &font, &high);
        int previous = rows * high;
        rows = verse_rows(is, true, &font, &high);
        l.rise = verse_top(previous) + previous + VERSE_GAP - verse_top(rows * high);
    }
    *out = l;
    return true;
}

// ---- Layout -------------------------------------------------------------------------------------------------------------------
static void box(uint16_t *px, int x, int y, int w, int h, int radius, rgb_t colour) {
    draw_round_rect(px, x + w * .5f, y + h * .5f, w * .5f, h * .5f, radius, colour, 1.f);
}

/** As full as its liquid stands now (screen_flow), which may be a little more or less than `part` while it swashes. */
static void bar(uint16_t *px, int x, int y, int w, float part, rgb_t colour) {
    box(px, x, y, w, 6, 3, FAINT);
    int fill = (int)(clampf(part, 0.f, 1.f) * w + .5f);
    if (fill) box(px, x, y, fill < 6 ? 6 : fill, 6, 3, colour);
}

static void label(uint16_t *px, int x, int y, int w, const font_t *font, rgb_t colour, const char *text) {
    draw_text(px, x, y, w, TEXT_LEFT, font, colour, 1.f, text);
}
static void right(uint16_t *px, int x, int y, int w, const font_t *font, rgb_t colour, const char *text) {
    draw_text(px, x, y, w, TEXT_RIGHT, font, colour, 1.f, text);
}
static void centred(uint16_t *px, int y, const font_t *font, rgb_t colour, const char *text) {
    draw_text(px, MARGIN, y, WIDE, TEXT_CENTER, font, colour, 1.f, text);
}

/** What the page is, in its colour, and a word more at its right. */
static void heading(uint16_t *px, rgb_t colour, const char *name, const char *more) {
    int aside = text_width(&FONT_SMALL, more);
    label(px, MARGIN, TITLE_Y, WIDE - (aside ? aside + 8 : 0), &FONT_BODY, colour, name);
    right(px, MARGIN, TITLE_Y + 2, WIDE, &FONT_SMALL, QUIET, more);
}

/** A button and what it does, from `x` on, or up to `x` when `from_right`. */
static void key(uint16_t *px, int x, int y, const char *button, const char *does, bool from_right) {
    int w = text_width(&FONT_SMALL, button) + 5, all = w + text_width(&FONT_SMALL, does);
    if (from_right) x -= all;
    label(px, x, y, w, &FONT_SMALL, PAPER, button);
    label(px, x + w, y, all - w + 1, &FONT_SMALL, QUIET, does);
}

static void clock_text(char *out, size_t cap, int seconds) {
    if (seconds < 0) seconds = 0;
    if (seconds >= 3600) snprintf(out, cap, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
    else snprintf(out, cap, "%d:%02d", seconds / 60, seconds % 60);
}

/** A percentage, large, with a small sign on the same line; returns its width. A NULL canvas only measures. */
static int percent(uint16_t *px, int x, int y, int value, rgb_t colour) {
    char digits[8];
    snprintf(digits, sizeof digits, "%d", value);
    int w = text_width(&FONT_NUMBER, digits), sign = text_width(&FONT_SMALL, "%");
    if (px) label(px, x, y, w, &FONT_NUMBER, colour, digits);
    if (px) label(px, x + w + 2, y + 21, sign, &FONT_SMALL, draw_mix(BLACK, colour, .8f), "%");
    return w + 2 + sign;
}

/** In the larger of two sizes when all of it fits, else as much as goes in the smaller one; returns the height it took. */
static int fitted(uint16_t *px, int x, int y, int width, int height, const font_t *big, int big_line, const font_t *small, int small_line,
                  rgb_t colour, const char *text) {
    const font_t *font = big;
    int line = big_line, lines = draw_paragraph(NULL, 0, 0, width, line, 0, 0, true, TEXT_LEFT, font, colour, 1.f, text);
    if (lines * line > height) {
        font = small;
        line = small_line;
        lines = draw_paragraph(NULL, 0, 0, width, line, 0, 0, true, TEXT_LEFT, font, colour, 1.f, text);
    }
    if (lines > height / line) lines = height / line;
    if (lines == 1) label(px, x, y, width, font, colour, text);
    else draw_paragraph(px, x, y, width, line, 0, lines, true, TEXT_LEFT, font, colour, 1.f, text);
    return lines * line;
}

static const char *or_text(const char *value, const char *fallback) { return value[0] ? value : fallback; }

// ---- Pages --------------------------------------------------------------------------------------------------------------------
/** Nothing to list: the mascot comes up in its place, and says so. */
static bool is_empty(const screen_t *s) {
    switch (s->page) {
    case PAGE_COMPUTER: return !s->computer.count;
    case PAGE_OWN: return !s->computer.own.text[0];
    case PAGE_SESSIONS: return !s->told_count;
    case PAGE_TODAY: return !s->info.next_count;
    case PAGE_AI: return !s->info.ai_count;
    case PAGE_MUSIC: return !s->info.music.there && !s->lyric.count;
    default: return false;
    }
}
static void empty(uint16_t *px, const char *message) { centred(px, 166, &FONT_BODY, PAPER, message); }

static void hours(char out[6], int64_t local_ms) {
    int at = (int)((local_ms / 60000 + 1440) % 1440), h = at / 60, m = at % 60;
    memcpy(out, (char[6]){(char)('0' + h / 10), (char)('0' + h % 10), ':', (char)('0' + m / 10), (char)('0' + m % 10)}, 6);
}
/** The clock. A digit that changes is pushed out at the top by the next one, from below, the last one first. */
static void clock_digits(uint16_t *px, int64_t local_ms) {
    char is[6], was[6];
    hours(is, local_ms);
    hours(was, local_ms - 60000);
    int into = (int)(local_ms % 60000), x = (CANVAS_W - text_width(&FONT_CLOCK, "00:00")) / 2, y = CLOCK_Y - 18;
    rows_t all = draw_within((rows_t){CLOCK_Y - 3, CLOCK_Y + CLOCK_TALL + 3});
    for (int i = 0; i < 5; i++) {
        char digit[2] = {is[i]}, before[2] = {was[i]};
        int w = text_width(&FONT_CLOCK, digit), step = CLOCK_TALL + 8;
        float part = *digit == *before || into > ROLL_MS ? 1.f : screen_settle((into - (4 - i) * 60) * .65f);
        if (part < 1.f) label(px, x, y - (int)(part * step), w, &FONT_CLOCK, PAPER, before);
        label(px, x, y + (int)((1.f - part) * step), w, &FONT_CLOCK, PAPER, digit);
        x += w;
    }
    draw_only(all);
}

/** The one thing that matters most at home now. */
typedef struct {
    rgb_t colour;
    bool counts;  // `value` is digits that run
    char about[64], value[64];  // no `about`: the value stands alone
} matter_t;
static matter_t matter(const screen_t *s, int passed_s) {
    const info_t *i = &s->info;
    matter_t m = {.colour = EMBER};
    if (s->heat >= HEAT_HOT) {
        m.colour = HOT;
        strcpy(m.about, "Too warm");
        strcpy(m.value, "Cooling down");
    } else if (i->timer.there) {
        m.colour = SUN;
        m.counts = true;
        snprintf(m.about, sizeof m.about, "%s%s", or_text(i->timer.label, "Timer"), i->timer.running ? "" : "  ·  Paused");
        clock_text(m.value, sizeof m.value, i->timer.left_s - (i->timer.running ? passed_s : 0));
    } else if (i->next_count) {
        m.colour = SKY;
        strcpy(m.about, or_text(i->next[0].when, "Next up"));
        strcpy(m.value, or_text(i->next[0].title, "Untitled event"));
    } else if (i->music.there && i->music.playing) {
        m.colour = PINK;
        strcpy(m.about, or_text(i->music.artist, "Now playing"));
        strcpy(m.value, or_text(i->music.title, "Unknown track"));
    } else if (s->wake) {
        strcpy(m.about, "Ask Niro");
        strcpy(m.value, "Say “Momo Niro”");
    } else {
        strcpy(m.value, "Ask Niro");
    }
    return m;
}

static void home(uint16_t *px, const screen_t *s, int64_t now_ms, int passed_s) {
    int64_t local_ms = screen_clock_ms(&s->info, now_ms);
    time_t now = (time_t)(local_ms / 1000);
    struct tm at;
    gmtime_r(&now, &at);
    char text[40], day[8], month[8];
    strftime(day, sizeof day, "%a", &at);
    strftime(month, sizeof month, "%b", &at);
    snprintf(text, sizeof text, "%s %d %s", day, at.tm_mday, month);
    label(px, MARGIN, TITLE_Y, 140, &FONT_BODY, QUIET, text);
    if (s->chip_c) {
        snprintf(text, sizeof text, "%d °C", s->chip_c);
        right(px, MARGIN, TITLE_Y + 2, WIDE, &FONT_SMALL, s->heat ? HOT : QUIET, text);
    }
    clock_digits(px, local_ms);
    if (!draw_due(170, DOTS_Y - 4)) return;
    matter_t m = matter(s, passed_s);
    centred(px, 172, &FONT_SMALL, m.colour, m.about);
    if (m.counts) draw_text(px, MARGIN, 185, WIDE, TEXT_CENTER, &FONT_NUMBER, PAPER, 1.f, m.value);
    else if (text_width(&FONT_TITLE, m.value) <= WIDE) centred(px, m.about[0] ? 189 : 180, &FONT_TITLE, PAPER, m.value);
    else draw_paragraph(px, MARGIN, 189, WIDE, 19, 0, 2, true, TEXT_CENTER, &FONT_BODY, PAPER, 1.f, m.value);
}

#define COMPUTER_Y 34
#define BAR_AT 55  // under a cell's name and number
static void computer(uint16_t *px, const screen_t *s) {
    const computer_t *c = &s->computer;
    heading(px, MINT, "Computer", "");
    if (is_empty(s)) empty(px, "No readings yet");
    for (int n = 0; n < c->count; n++) {
        const int w = 98, x = n & 1 ? CANVAS_W - MARGIN - w : MARGIN, y = COMPUTER_Y + n / 2 * 85;
        rgb_t strong = c->rows[n].high ? HOT : PAPER;
        label(px, x, y, w, &FONT_BODY, QUIET, or_text(c->rows[n].name, "Reading"));
        percent(px, x - 1, y + 13, c->rows[n].percent, strong);
        bar(px, x, y + BAR_AT, w, s->flow[n].at, c->rows[n].high ? HOT : MINT);
        label(px, x, y + 63, w, &FONT_SMALL, c->rows[n].high ? HOT : QUIET, c->rows[n].note);
    }
}

static void today(uint16_t *px, const screen_t *s) {
    const info_t *i = &s->info;
    heading(px, SKY, "Next up", "");
    if (is_empty(s)) empty(px, "Nothing planned");
    // The next one is large; those after it have a line each, and a second while there is room.
    int y = TOP, spare = 0;
    for (int n = 0; n < i->next_count; n++) {
        label(px, MARGIN, y, WIDE, n ? &FONT_SMALL : &FONT_BODY, n ? QUIET : SKY, or_text(i->next[n].when, "No time set"));
        y += n ? 17 : 21;
        const char *title = or_text(i->next[n].title, "Untitled event");
        if (n) {
            int used = fitted(px, MARGIN, y, WIDE, spare > 0 ? 38 : 19, &FONT_BODY, 19, &FONT_BODY, 19, PAPER, title);
            spare -= used / 19 - 1;
            y += used + 10;
        } else {
            y += fitted(px, MARGIN, y, WIDE, 54, &FONT_TITLE, 27, &FONT_BODY, 20, PAPER, title) + 11;
            spare = (END - y + 10 - (i->next_count - 1) * 46) / 19;
        }
    }
}

#define LIMIT_TALL 56
#define LIMIT_BAR 41
static void limits(uint16_t *px, const screen_t *s, int passed_s) {
    const info_t *i = &s->info;
    heading(px, SUN, "AI limits", "");
    if (is_empty(s)) empty(px, "No limits to show");
    for (int n = 0; n < i->ai_count; n++) {
        int y = TOP + n * LIMIT_TALL, left = i->ai[n].resets_s - passed_s;
        bool near = i->ai[n].percent >= 80;
        char text[40];
        int wide = percent(NULL, 0, 0, i->ai[n].percent, PAPER), room = WIDE - wide - 4;
        percent(px, MARGIN + WIDE - wide, y - 7, i->ai[n].percent, near ? HOT : PAPER);
        label(px, MARGIN, y, room, &FONT_BODY, PAPER, or_text(i->ai[n].name, "Unnamed limit"));
        if (left >= 86400) snprintf(text, sizeof text, "Resets in %d d %d h", left / 86400, left / 3600 % 24);
        else if (left >= 3600) snprintf(text, sizeof text, "Resets in %d h %d min", left / 3600, left / 60 % 60);
        else if (left > 0) snprintf(text, sizeof text, "Resets in %d min", left / 60 + 1);
        else snprintf(text, sizeof text, "Used so far");
        // Beside "100%" there is only room for the time itself.
        label(px, MARGIN, y + 19, room, &FONT_SMALL, QUIET, left > 0 && text_width(&FONT_SMALL, text) > room ? text + 7 : text);
        bar(px, MARGIN, y + LIMIT_BAR, WIDE, s->flow[n].at, near ? HOT : SUN);
    }
}

#define SONG_Y 151
static void music(uint16_t *px, const screen_t *s, int passed_s, float t) {
    const info_t *i = &s->info;
    heading(px, PINK, i->music.there && !i->music.playing ? "Paused" : "Now playing", "");
    if (is_empty(s)) {
        empty(px, "Nothing is playing");
        return;
    }
    if (draw_due(TOP, SONG_Y - 12)) {
        int y = TOP + fitted(px, MARGIN, TOP, WIDE, 54, &FONT_TITLE, 27, &FONT_BODY, 20, PAPER, or_text(i->music.title, "Unknown track")) + 4;
        fitted(px, MARGIN, y, WIDE, SONG_Y - 12 - y, &FONT_BODY, 20, &FONT_SMALL, 17, QUIET, or_text(i->music.artist, "Unknown artist"));
    }
    if (i->music.length_s > 0) {
        char text[16];
        int64_t elapsed = (int64_t)i->music.position_s + (i->music.playing ? passed_s : 0);
        int at = elapsed < 0 ? 0 : elapsed > i->music.length_s ? i->music.length_s : (int)elapsed;
        // What has been played is a wave that runs while the song does, and calms down to a line when it stops.
        float played = (WIDE - 10) * (at / (float)i->music.length_s);
        box(px, MARGIN + (int)played, SONG_Y - 2, WIDE - (int)played, 4, 2, FAINT);
        draw_wave(px, MARGIN, SONG_Y, played + 5.f, 4.f * s->flow[0].at * fminf(played / 40.f, 1.f), 26.f, -t * 5.f, 4.f, PINK);
        draw_circle(px, MARGIN + 5.f + played, SONG_Y, 5.5f, PAPER, 1.f);
        clock_text(text, sizeof text, at);
        label(px, MARGIN, SONG_Y + 11, WIDE / 2, &FONT_SMALL, QUIET, text);
        clock_text(text, sizeof text, i->music.length_s);
        right(px, MARGIN, SONG_Y + 11, WIDE, &FONT_SMALL, QUIET, text);
    }
    key(px, MARGIN, 184, "BOOT", i->music.playing ? "pause" : "play", false);
    key(px, CANVAS_W - MARGIN, 184, "VOL−", "next", true);
}

/** One line of the song from `y` down, whole rows only: near the page's ends they fade, past them they are left out. Returns its height. */
static int verse(uint16_t *px, int y, bool sung, float part, const char *text) {
    const font_t *font;
    int high, rows = verse_rows(text, sung, &font, &high);
    for (int n = 0; n < rows; n++) {
        int at = y + n * high, edge = at - 4 < END - at - high ? at - 4 : END - at - high;
        if (edge > 0) draw_paragraph(px, MARGIN, at, WIDE, high, n, 1, false, TEXT_LEFT, font, sung ? draw_mix(QUIET, PAPER, part) : QUIET, sung ? 1.f : .8f * clampf(edge / 14.f, 0.f, 1.f), text);
    }
    return rows * high;
}
/** The words of the song: the line sung now always in the same place, the ones before and after it around it, as many as fit. */
static void lyric(uint16_t *px, const lyric_t *l, int64_t now_ms) {
    if (!draw_due(0, END)) return;
    const font_t *font;
    int high, rows = verse_rows(l->lines[l->at], true, &font, &high);
    float part = l->rise ? screen_settle(now_ms - l->at_ms) : 1.f;
    int sung = verse_top(rows * high) + (int)lrintf(l->rise * (1.f - part)), y = sung;
    for (int n = l->at; n < l->count; n++) y += verse(px, y, n == l->at, part, l->lines[n]) + VERSE_GAP;
    y = sung;
    for (int n = l->at - 1; n >= 0; n--) {
        rows = verse_rows(l->lines[n], false, &font, &high);
        y -= VERSE_GAP + rows * high;
        verse(px, y, false, part, l->lines[n]);
    }
}

static void device(uint16_t *px, const screen_t *s) {
    heading(px, STEEL, or_text(s->name, "Device"), "");
    char rows[4][2][32] = {{"Wi-Fi"}, {"Power"}, {"Heat"}, {"Version"}};
    if (s->rssi == 0) snprintf(rows[0][1], 32, "Not connected");
    else snprintf(rows[0][1], 32, "%s, %d dBm", s->rssi > -60 ? "Strong" : s->rssi > -72 ? "Good" : "Weak", s->rssi);
    if (s->battery == 255) snprintf(rows[1][1], 32, "USB");
    else snprintf(rows[1][1], 32, "%d%%%s", s->battery, s->charging ? ", charging" : "");
    if (s->chip_c) snprintf(rows[2][1], 32, "%d °C, %s", s->chip_c, s->heat >= HEAT_HOT ? "hot" : s->heat ? "warm" : "normal");
    else snprintf(rows[2][1], 32, "No reading");
    snprintf(rows[3][1], 32, "%.*s", (int)strcspn(s->firmware, " "), s->firmware);
    for (int n = 0; n < 4; n++) {
        label(px, MARGIN, TOP + 8 + n * 40, 70, &FONT_BODY, QUIET, rows[n][0]);
        right(px, MARGIN + 64, TOP + 8 + n * 40, WIDE - 64, &FONT_BODY, n == 2 && s->heat ? HOT : PAPER, or_text(rows[n][1], "Unknown"));
    }
}

/** What it is about and what it says, from `y` down to `bottom`. */
static void report(uint16_t *px, const told_t *t, int y, int bottom) {
    if (!draw_due(y, bottom)) return;
    int used = fitted(px, MARGIN, y, WIDE, t->body[0] ? 54 : bottom - y, &FONT_TITLE, 27, &FONT_BODY, 21, PAPER, t->title);
    y += used + (used ? 5 : 0);
    fitted(px, MARGIN, y, WIDE, bottom - y, &FONT_BODY, 21, &FONT_SMALL, 18, QUIET, or_text(t->body, used ? "" : "No details"));
}

/** The AIs' sessions, one at a time: whose, what came of it, and when. */
static void sessions(uint16_t *px, const screen_t *s, int64_t now_ms) {
    const told_t *t = &s->told[s->told_at];
    char text[24] = "";
    if (s->told_count > 1) snprintf(text, sizeof text, "%d/%d", s->told_at + 1, s->told_count);
    bool none = is_empty(s);
    heading(px, VIOLET, "AI sessions", text);
    if (none) {
        empty(px, "No news yet");
        return;
    }
    label(px, MARGIN, TOP, WIDE, &FONT_SMALL, t->urgent ? HOT : QUIET, or_text(t->from, "AI"));
    report(px, t, TOP + 19, 180);
    int ago = (int)((now_ms - t->at_ms) / 60000);
    if (ago < 1) snprintf(text, sizeof text, "just now");
    else if (ago < 60) snprintf(text, sizeof text, "%d min ago", ago);
    else if (ago < 1440) snprintf(text, sizeof text, "%d h ago", ago / 60);
    else snprintf(text, sizeof text, "%d d ago", ago / 1440);
    label(px, MARGIN, 184, WIDE / 2, &FONT_SMALL, QUIET, text);
    if (s->told_count > 1) key(px, CANVAS_W - MARGIN, 184, "VOL−", "older", true);
}

/** What the user's own program says: its line large, then its details. */
static void own(uint16_t *px, const screen_t *s) {
    const computer_t *c = &s->computer;
    heading(px, LIME, or_text(c->own.title, "Your own line"), "");
    if (is_empty(s)) {
        empty(px, "Nothing to show");
        return;
    }
    int y = TOP + fitted(px, MARGIN, TOP, WIDE, c->own.detail[0] ? 81 : END - TOP, &FONT_TITLE, 27, &FONT_BODY, 21, c->own.high ? HOT : PAPER, c->own.text) + 8;
    fitted(px, MARGIN, y, WIDE, END - y, &FONT_BODY, 22, &FONT_SMALL, 18, QUIET, c->own.detail);
}

// ---- What takes the screen for a while --------------------------------------------------------------------------------------------
static bool is_sound(const screen_t *s) { return s->view == VIEW_FACE && !s->caption[0] && (face_get() == FACE_LISTENING || face_get() == FACE_SPEAKING); }
static void face(uint16_t *px, const screen_t *s, float t) {
    face_mood_t mood = face_get();
    if (s->caption[0]) {
        centred(px, 202, &FONT_BODY, PAPER, s->caption);
    } else if (is_sound(s)) {
        centred(px, 196, &FONT_BODY, PAPER, mood == FACE_LISTENING ? "Listening" : "Speaking");
        float high = mood == FACE_LISTENING ? 1.5f + 8.5f * clampf(s->level, 0.f, 1.f) : 3.f + 3.f * fabsf(sinf(t * 4.3f)) + 3.f * fabsf(sinf(t * 2.9f));
        draw_wave(px, MARGIN, 226, WIDE, high, 42.f, -t * 9.f, 4.f, screen_colour(s));
    }
}

/** Under a notification, an answer or a code: the mascot, which brought it, and beside it the buttons. */
#define KEYS_X 60
#define KEYS_Y 214

static void note(uint16_t *px, const screen_t *s) {
    const char *k = s->note.kind;
    const char *kind = !strcmp(k, "agent") ? "AI" : !strcmp(k, "reminder") ? "Reminder" : !strcmp(k, "meeting") ? "Meeting" : !strcmp(k, "battery") ? "Computer" : "Notification";
    heading(px, screen_colour(s), or_text(s->note.from, kind), "");
    report(px, &s->note, TOP - 2, 199);
    key(px, KEYS_X, KEYS_Y, "BOOT", "close", false);
}

#define ANSWER_LINES 7
#define ANSWER_STEP 22
int screen_answer_pages(const char *text) {
    int lines = draw_paragraph(NULL, 0, 0, WIDE, ANSWER_STEP, 0, 0, false, TEXT_LEFT, &FONT_BODY, PAPER, 1.f, text);
    return lines ? (lines + ANSWER_LINES - 1) / ANSWER_LINES : 1;
}
static void answer(uint16_t *px, const screen_t *s) {
    int pages = screen_answer_pages(s->answer);
    char text[32] = "";
    if (pages > 1) snprintf(text, sizeof text, "%d/%d", s->answer_page + 1, pages);
    heading(px, EMBER, "Niro", text);
    // Line by line: a page does not end in an ellipsis, the rest is on the next one.
    for (int n = 0; n < ANSWER_LINES; n++)
        if (draw_due(TOP + n * ANSWER_STEP, TOP + (n + 1) * ANSWER_STEP))
            draw_paragraph(px, MARGIN, TOP + n * ANSWER_STEP, WIDE, ANSWER_STEP, s->answer_page * ANSWER_LINES + n, 1, false, TEXT_LEFT, &FONT_BODY, PAPER, 1.f, s->answer);
    key(px, KEYS_X, KEYS_Y, "BOOT", "close", false);
    if (pages > 1) key(px, CANVAS_W - MARGIN, KEYS_Y, "VOL−", "more", true);
}

#define DIAL_MS 260
static void code(uint16_t *px, const screen_t *s, int64_t now_ms) {
    heading(px, EMBER, "Pair device", "");
    label(px, MARGIN, TOP, WIDE, &FONT_BODY, PAPER, "Code from your PC");
    const int w = WIDE / 6, y = 64;
    float part = screen_settle(now_ms - s->dialled.at_ms);
    rows_t all = draw_within((rows_t){y + 2, y + 44});
    for (int i = 0; i < 6; i++) {
        char digit[2] = {(char)('0' + s->digits[i])}, was[2] = {(char)('0' + s->dialled.was)};
        rgb_t colour = i == s->cursor ? PAPER : i < s->cursor ? QUIET : draw_mix(BLACK, QUIET, .55f);
        // The digit turns like a dial, up or down as the button says.
        int step = s->dialled.up ? 44 : -44, off = i == s->dialled.digit && part < 1.f ? (int)((1.f - part) * step) : 0;
        if (off) draw_text(px, MARGIN + i * w, y + off - step, w, TEXT_CENTER, &FONT_NUMBER, colour, 1.f, was);
        draw_text(px, MARGIN + i * w, y + off, w, TEXT_CENTER, &FONT_NUMBER, colour, 1.f, digit);
    }
    draw_only(all);
    float under = s->dialled.cursor + (s->cursor - s->dialled.cursor) * part;
    draw_round_rect(px, MARGIN + (under + .5f) * w, y + 50, 12.f, 2.f, 2.f, EMBER, 1.f);
    key(px, MARGIN, 132, "VOL+", "one up", false);
    key(px, MARGIN, 153, "VOL−", "one down", false);
    key(px, MARGIN, 174, "BOOT", s->cursor == 5 ? "finish" : "next digit", false);
    key(px, KEYS_X, KEYS_Y, "Hold BOOT", "cancel", false);
}

// ---- The screen --------------------------------------------------------------------------------------------------------------------
/** Where a page stands among those there are. */
static int place(const screen_t *s, page_t page) { return page - (page > PAGE_OWN && !s->computer.own.text[0]); }
static float dot_x(const screen_t *s, page_t page) { return CANVAS_W / 2.f + (place(s, page) - (place(s, PAGE_COUNT) - 1) / 2.f) * 17.f; }

page_t screen_next(const screen_t *s) {
    page_t next = (page_t)((s->page + 1) % PAGE_COUNT);
    return next == PAGE_OWN && !s->computer.own.text[0] ? (page_t)(next + 1) : next;
}

void screen_dots(uint16_t *px, const screen_t *s) {
    if (s->view != VIEW_PAGES) return;
    for (int p = 0; p < PAGE_COUNT; p++)
        if (p != PAGE_OWN || s->computer.own.text[0]) draw_circle(px, dot_x(s, (page_t)p), DOTS_Y, 2.2f, p == (int)s->page ? screen_colour(s) : FAINT, 1.f);
}

spot_t screen_spot(const screen_t *s) {
    if (s->view == VIEW_FACE) return (spot_t){120.f, 182.f, .86f};
    if (s->view != VIEW_PAGES) return (spot_t){34.f, 230.f, .22f};
    if (s->page == PAGE_HOME) return (spot_t){120.f, 166.f, .44f};
    return is_empty(s) ? (spot_t){120.f, 150.f, .56f} : (spot_t){dot_x(s, s->page), DOTS_Y - 5.f, .17f};
}

rgb_t screen_colour(const screen_t *s) {
    static const rgb_t MOODS[FACE_COUNT] = {EMBER, EMBER, SKY, VIOLET, MINT, HOT, EMBER, SKY, SUN, EMBER, STEEL, PINK};  // in the order of face_mood_t
    static const rgb_t PAGES[PAGE_COUNT] = {EMBER, MINT, LIME, VIOLET, SKY, SUN, PINK, STEEL};
    switch (s->view) {
    case VIEW_FACE: return MOODS[face_get()];
    case VIEW_NOTE: {
        const char *k = s->note.kind;
        return s->note.urgent ? HOT : !strcmp(k, "agent") ? VIOLET : !strcmp(k, "battery") ? MINT : SKY;
    }
    case VIEW_PAGES: return s->page == PAGE_HOME ? matter(s, 0).colour : PAGES[s->page];
    default: return EMBER;
    }
}

int screen_live(const screen_t *s, int64_t now_ms, bool flowing, rows_t out[3]) {
    int n = 0;
    if (is_sound(s)) out[n++] = (rows_t){212, CANVAS_H};
    if (s->view == VIEW_CODE && now_ms - s->dialled.at_ms < SCREEN_SLIDE_MS) out[n++] = (rows_t){62, 120};
    if (s->view != VIEW_PAGES) return n;
    const info_t *i = &s->info;
    switch (s->page) {
    case PAGE_HOME:
        if (screen_clock_ms(&s->info, now_ms) % 60000 <= ROLL_MS) out[n++] = (rows_t){CLOCK_Y - 3, CLOCK_Y + CLOCK_TALL + 3};
        break;
    case PAGE_COMPUTER:
        for (; flowing && n < (s->computer.count + 1) / 2; n++) out[n] = (rows_t){COMPUTER_Y + BAR_AT + n * 85, COMPUTER_Y + BAR_AT + 6 + n * 85};
        break;
    case PAGE_AI:
        for (; flowing && n < s->info.ai_count; n++) out[n] = (rows_t){TOP + LIMIT_BAR + n * LIMIT_TALL, TOP + LIMIT_BAR + 6 + n * LIMIT_TALL};
        break;
    case PAGE_MUSIC:
        if (s->lyric.count) {
            if (s->lyric.rise && now_ms - s->lyric.at_ms < 560) out[n++] = (rows_t){0, END};
        } else if (i->music.there && i->music.length_s > 0 && (i->music.playing || flowing)) out[n++] = (rows_t){SONG_Y - 8, SONG_Y + 9};
        break;
    default: break;
    }
    return n;
}

int64_t screen_tick(const screen_t *s, int64_t now_ms) {
    if (s->view != VIEW_PAGES) return 0;
    int64_t passed_s = (now_ms - s->info.at_ms) / 1000, sum = 0;
    switch (s->page) {
    case PAGE_HOME: return s->info.timer.there && s->info.timer.running ? passed_s : screen_clock_ms(&s->info, now_ms) / 60000;
    case PAGE_MUSIC: return s->info.music.playing && !s->lyric.count ? passed_s : 0;
    case PAGE_SESSIONS: return (now_ms - s->told[s->told_at].at_ms) / 60000;
    case PAGE_AI:
        for (int n = 0; n < s->info.ai_count; n++) sum += (s->info.ai[n].resets_s - passed_s) / 60;
        return sum;
    default: return 0;
    }
}

void screen_draw(uint16_t *px, const screen_t *s, int64_t now_ms, float t) {
    int passed_s = (int)((now_ms - s->info.at_ms) / 1000);
    draw_clear(px);
    switch (s->view) {
    case VIEW_FACE: face(px, s, t); break;
    case VIEW_NOTE: note(px, s); break;
    case VIEW_ANSWER: answer(px, s); break;
    case VIEW_CODE: code(px, s, now_ms); break;
    case VIEW_PAGES:
        switch (s->page) {
        case PAGE_COMPUTER: computer(px, s); break;
        case PAGE_OWN: own(px, s); break;
        case PAGE_SESSIONS: sessions(px, s, now_ms); break;
        case PAGE_TODAY: today(px, s); break;
        case PAGE_AI: limits(px, s, passed_s); break;
        case PAGE_MUSIC:
            if (s->lyric.count) lyric(px, &s->lyric, now_ms);
            else music(px, s, passed_s, t);
            break;
        case PAGE_DEVICE: device(px, s); break;
        default: home(px, s, now_ms, passed_s); break;
        }
        break;
    }
}

// ---- What is in the bars ---------------------------------------------------------------------------------------------------------
static float flow_to(const screen_t *s, int n) {
    if (s->view != VIEW_PAGES) return 0.f;
    if (s->page == PAGE_COMPUTER) return n < s->computer.count ? s->computer.rows[n].percent / 100.f : 0.f;
    if (s->page == PAGE_AI) return n < s->info.ai_count ? s->info.ai[n].percent / 100.f : 0.f;
    return s->page == PAGE_MUSIC && n == 0 && s->info.music.playing;  // how high its wave stands
}
void screen_fill(screen_t *s) {
    for (int n = 0; n < 4; n++) {
        s->flow[n].at = flow_to(s, n);
        s->flow[n].v = 0.f;
    }
}
void screen_swash(screen_t *s) {
    for (int n = 0; n < 4; n++) s->flow[n].v -= (1.7f - .2f * n) * s->flow[n].at;
}
bool screen_flow(screen_t *s, int dt_ms) {
    bool moving = false;
    float dt = (dt_ms > 40 ? 40 : dt_ms) / 1000.f;
    for (int n = 0; n < 4; n++) {
        float off = flow_to(s, n) - s->flow[n].at;
        if (fabsf(off) < .002f && fabsf(s->flow[n].v) < .03f) {
            s->flow[n].at += off;
            s->flow[n].v = 0.f;
            continue;
        }
        s->flow[n].v += (190.f * off - 11.f * s->flow[n].v) * dt;
        s->flow[n].at = clampf(s->flow[n].at + s->flow[n].v * dt, 0.f, 1.f);
        moving = true;
    }
    return moving;
}

// ---- From one picture to the next --------------------------------------------------------------------------------------------------
float screen_settle(float ms) {
    if (ms <= 0.f) return 0.f;
    if (ms >= 560.f) return 1.f;
    float t = ms / 1000.f;
    return 1.f - expf(-14.3f * t) * (cosf(12.f * t) + 1.19f * sinf(12.f * t));
}

turn_t screen_turn(const screen_t *was, const screen_t *is) {
    static const int OVER[] = {[VIEW_FACE] = 0, [VIEW_PAGES] = 1, [VIEW_NOTE] = 2, [VIEW_ANSWER] = 2, [VIEW_CODE] = 2};  // what lies on what
    turn_t whole = {TURN_SLIDE, {0, CANVAS_H}, false}, body = {TURN_SLIDE, {TOP - 4, END + 1}, false}, none = {TURN_NONE, {0, 0}, false};
    if (was->view != is->view) return (turn_t){OVER[is->view] < OVER[was->view] ? TURN_CLOSE : TURN_OPEN, whole.rows, false};
    if (is->view == VIEW_ANSWER && (is->answer_page != was->answer_page || strcmp(is->answer, was->answer))) {
        body.back = is->answer_page < was->answer_page;
        return body;
    }
    if (is->view != VIEW_PAGES) return none;
    if (is->page != was->page) {
        whole.back = is->page < was->page && is->page != screen_next(was);
        return whole;
    }
    switch (is->page) {
    case PAGE_HOME: {
        matter_t a = matter(was, 0), b = matter(is, 0);
        bool same = a.counts == b.counts && !strcmp(a.about, b.about) && (b.counts || !strcmp(a.value, b.value));
        return same ? none : (turn_t){TURN_SLIDE, {171, 231}, false};
    }
    case PAGE_SESSIONS:
        body.back = is->told_at == 0;
        if (was->told_count && is->told_count) return was->told[was->told_at].id != is->told[is->told_at].id ? body : none;
        break;
    case PAGE_MUSIC:
        if (!was->lyric.count != !is->lyric.count) return whole;
        if (is->lyric.count) return none;
        if (was->info.music.there && is->info.music.there) return strcmp(was->info.music.title, is->info.music.title) ? body : none;
        break;
    default: break;
    }
    return is_empty(was) != is_empty(is) ? body : none;
}

#define LAG_MS 90.f  // from the first row that goes to the last, over the whole height
/** When a row goes, 0 first and 1 last. `v` is its height, 0 at the top and 1 at the bottom. */
static float turn_of_row(int wave, float v) {
    switch (wave) {
    case 0: return 1.f - v;                          // the bottom pulls the page along
    case 1: return v;                                // the top does
    case 2: return fabsf(2.f * v - 1.f);             // the middle
    case 3: return 1.f - fabsf(2.f * v - 1.f);       // both ends
    default: return .5f + .5f * sinf(v * 6.2832f);   // like a flag
    }
}

void screen_slide(uint16_t *px, const uint16_t *from, const uint16_t *to, rows_t rows, int ms, int wave, bool back) {
    float moved[18];
    float lag = LAG_MS / 16.f * (rows.to - rows.from) / CANVAS_H;
    for (int i = 0; i < 18; i++) moved[i] = CANVAS_W * screen_settle(ms - i * lag);
    px += rows.from * CANVAS_W;
    from += rows.from * CANVAS_W;
    to += rows.from * CANVAS_W;
    for (int y = rows.from; y < rows.to; y++, px += CANVAS_W, from += CANVAS_W, to += CANVAS_W) {
        if (!draw_due(y, y + 1)) continue;
        float turn = 16.f * turn_of_row(wave, (y - rows.from) / (float)(rows.to - rows.from));
        int i = (int)turn, by = (int)(moved[i] + (moved[i + 1] - moved[i]) * (turn - i) + .5f);
        if (by <= CANVAS_W) {
            memcpy(back ? px + by : px, back ? from : from + by, (CANVAS_W - by) * sizeof *px);
            memcpy(back ? px : px + CANVAS_W - by, back ? to + CANVAS_W - by : to, by * sizeof *px);
        } else {  // a little too far, before it comes back
            int past = by - CANVAS_W;
            memcpy(back ? px + past : px, back ? to : to + past, (CANVAS_W - past) * sizeof *px);
            memset(back ? px : px + CANVAS_W - past, 0, past * sizeof *px);
        }
    }
}

static int column(float x) { return x < 0.f ? 0 : x > CANVAS_W ? CANVAS_W : (int)x; }
void screen_iris(uint16_t *px, const uint16_t *in, const uint16_t *out, float x, float y, float radius, rgb_t rim) {
    uint16_t edge = rgb565(rim);
    for (int row = 0; row < CANVAS_H; row++, px += CANVAS_W, in += CANVAS_W, out += CANVAS_W) {
        if (!draw_due(row, row + 1)) continue;
        float away = row + .5f - y, wide = radius + 3.f;
        float inner = radius > 0.f ? radius * radius - away * away : 0.f, outer = radius > 0.f ? wide * wide - away * away : 0.f;
        inner = inner > 0.f ? sqrtf(inner) : 0.f;
        outer = outer > 0.f ? sqrtf(outer) : 0.f;
        int a = column(x - outer), b = column(x - inner), c = column(x + inner), d = column(x + outer);
        memcpy(px, out, a * sizeof *px);
        for (int i = a; i < b; i++) px[i] = edge;
        memcpy(px + b, in + b, (c - b) * sizeof *px);
        for (int i = c; i < d; i++) px[i] = edge;
        memcpy(px + d, out + d, (CANVAS_W - d) * sizeof *px);
    }
}
