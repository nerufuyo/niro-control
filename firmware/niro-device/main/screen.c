#include "screen.h"

#include <math.h>
#include <stdio.h>
#include <string.h>
#include <time.h>

#include "cJSON.h"
#include "draw.h"

static const rgb_t INK = {21, 22, 27}, WHITE = {255, 255, 255}, EMBER = {232, 71, 43};

// One set of measures for every screen: the same margin on all four sides, the same step between cards.
#define MARGIN 14
#define WIDE (CANVAS_W - 2 * MARGIN)
#define TOP 44      // where the cards begin, under the title
#define ROW 52      // a card in a list of three
#define GAP 6
#define PAD 14
#define MUTED .66f

static float clampf(float v, float lo, float hi) { return v < lo ? lo : v > hi ? hi : v; }

// ---- What the computer says -------------------------------------------------------------------------------------------------
static void copy_text(char *out, size_t cap, const cJSON *v) {
    snprintf(out, cap, "%s", cJSON_IsString(v) ? v->valuestring : "");
    // A text cut inside a character ends before it.
    size_t n = strlen(out);
    if (n == cap - 1) {
        size_t i = n;
        while (i && ((uint8_t)out[i - 1] & 0xC0) == 0x80) i--;
        if (i && (uint8_t)out[i - 1] >= 0xC0) out[i - 1] = 0;
    }
}
static void copy(char *out, size_t cap, const cJSON *from, const char *key) { copy_text(out, cap, cJSON_GetObjectItem(from, key)); }
static int number(const cJSON *from, const char *key) {
    const cJSON *v = cJSON_GetObjectItem(from, key);
    return cJSON_IsNumber(v) ? v->valueint : 0;
}

bool screen_info(info_t *out, const char *json, int64_t now_ms) {
    cJSON *msg = cJSON_Parse(json);
    const cJSON *now = msg ? cJSON_GetObjectItem(msg, "now") : NULL;
    if (!cJSON_IsNumber(now)) {
        cJSON_Delete(msg);
        return false;
    }
    info_t i = {.known = true, .at_ms = now_ms, .local_s = (int64_t)now->valuedouble};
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
    int rows = draw_paragraph(NULL, 0, 0, WIDE - 2 * PAD, *high, 0, 0, TEXT_LEFT, *font, INK, 1.f, text);
    return sung && rows > 3 ? verse_rows(text, false, font, high) : rows;
}
#define VERSE_GAP 8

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
        l.rise = rows * high + VERSE_GAP;
    }
    *out = l;
    return true;
}

// ---- Pieces --------------------------------------------------------------------------------------------------------------------
static void card(uint16_t *px, int y, int h) {
    draw_round_rect(px, CANVAS_W / 2.f, y + h / 2.f, WIDE / 2.f, h / 2.f, 16.f, WHITE, .62f);
}
static void bar(uint16_t *px, int x, int y, int width, float part, rgb_t colour) {
    draw_round_rect(px, x + width / 2.f, y, width / 2.f, 2.5f, 2.5f, INK, .16f);
    float w = clampf(part, 0.f, 1.f) * width;
    if (w > 0.f) draw_round_rect(px, x + fmaxf(w, 5.f) / 2.f, y, fmaxf(w, 5.f) / 2.f, 2.5f, 2.5f, colour, 1.f);
}
static void title(uint16_t *px, const char *text) { draw_text(px, MARGIN, 13, WIDE, TEXT_CENTER, &FONT_BODY, INK, 1.f, text); }

/** The mascot, small, its feet at `ground`. */
static void small_face(uint16_t *px, float ground, float scale) {
    draw_view(120.f - 120.f * scale, ground - 208.f * scale, scale);
    face_draw(px);
    draw_view(0.f, 0.f, 1.f);
}
static void empty(uint16_t *px, const char *text) {
    small_face(px, 160.f, .55f);
    draw_text(px, MARGIN, 176, WIDE, TEXT_CENTER, &FONT_BODY, INK, 1.f, text);
}
static void clock_text(char *out, size_t cap, int seconds) {
    if (seconds < 0) seconds = 0;
    if (seconds >= 3600) snprintf(out, cap, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
    else snprintf(out, cap, "%d:%02d", seconds / 60, seconds % 60);
}

// ---- Pages ---------------------------------------------------------------------------------------------------------------------
static void home(uint16_t *px, const screen_t *s, int passed_s) {
    time_t now = (time_t)(s->info.local_s + passed_s);
    struct tm at;
    gmtime_r(&now, &at);
    char text[80];
    char day[8], month[8], warmth[16] = "";
    strftime(day, sizeof day, "%a", &at);
    strftime(month, sizeof month, "%b", &at);
    snprintf(text, sizeof text, "%s %d %s", day, at.tm_mday, month);
    if (s->chip_c) snprintf(warmth, sizeof warmth, "  %d °C", s->chip_c);
    // The two are one line, centred together; the device's own temperature turns orange when it runs warm.
    int wide = text_width(&FONT_BODY, text), x = (CANVAS_W - wide - text_width(&FONT_BODY, warmth)) / 2;
    draw_text(px, x, 13, CANVAS_W, TEXT_LEFT, &FONT_BODY, INK, 1.f, text);
    draw_text(px, x + wide, 13, CANVAS_W, TEXT_LEFT, &FONT_BODY, s->heat ? EMBER : INK, s->heat ? 1.f : MUTED, warmth);
    strftime(text, sizeof text, "%H:%M", &at);
    draw_text(px, 0, 26, CANVAS_W, TEXT_CENTER, &FONT_CLOCK, INK, 1.f, text);
    // One line: what matters most now.
    const info_t *i = &s->info;
    char left[16];
    text[0] = 0;
    if (s->heat >= HEAT_HOT) {
        snprintf(text, sizeof text, "Too warm, cooling down");
    } else if (i->timer.there) {
        clock_text(left, sizeof left, i->timer.left_s - (i->timer.running ? passed_s : 0));
        snprintf(text, sizeof text, "%s %s%s", i->timer.label, left, i->timer.running ? "" : " paused");
    } else if (i->next_count) {
        snprintf(text, sizeof text, "%s  %s", i->next[0].when, i->next[0].title);
    } else if (i->music.there && i->music.playing) {
        snprintf(text, sizeof text, "%s", i->music.title);
    } else if (s->wake) {
        snprintf(text, sizeof text, "Say “Momo Niro”");
    }
    draw_text(px, MARGIN, 100, WIDE, TEXT_CENTER, &FONT_SMALL, INK, 1.f, text);
    small_face(px, 214.f, .56f);
}

static void computer(uint16_t *px, const computer_t *c) {
    title(px, "Computer");
    if (!c->count) {
        empty(px, "No readings yet");
        return;
    }
    const int h = 3 * ROW + 2 * GAP, inner = WIDE - 2 * PAD, step = (h - 2 * 9) / c->count;
    card(px, TOP, h);
    for (int n = 0; n < c->count; n++) {
        int y = TOP + 9 + n * step + (step - 29) / 2;
        int name = text_width(&FONT_BODY, c->rows[n].name) + 8;
        rgb_t colour = c->rows[n].high ? EMBER : INK;
        char text[8];
        snprintf(text, sizeof text, "%d%%", c->rows[n].percent);
        draw_text(px, MARGIN + PAD, y, inner - 48, TEXT_LEFT, &FONT_BODY, INK, 1.f, c->rows[n].name);
        if (name < inner - 48) draw_text(px, MARGIN + PAD + name, y + 3, inner - name - 48, TEXT_RIGHT, &FONT_SMALL, colour, c->rows[n].high ? 1.f : MUTED, c->rows[n].note);
        draw_text(px, MARGIN + PAD, y, inner, TEXT_RIGHT, &FONT_BODY, colour, 1.f, text);
        bar(px, MARGIN + PAD, y + 26, inner, c->rows[n].percent / 100.f, colour);
    }
}

static void today(uint16_t *px, const info_t *i) {
    title(px, "Next up");
    if (!i->next_count) empty(px, "Nothing planned");
    for (int n = 0; n < i->next_count; n++) {
        int y = TOP + n * (ROW + GAP);
        card(px, y, ROW);
        draw_text(px, MARGIN + PAD, y + 6, WIDE - 2 * PAD, TEXT_LEFT, &FONT_BODY, INK, 1.f, i->next[n].title);
        draw_text(px, MARGIN + PAD, y + 27, WIDE - 2 * PAD, TEXT_LEFT, &FONT_SMALL, INK, MUTED, i->next[n].when);
    }
}

static void ai(uint16_t *px, const info_t *i, int passed_s) {
    title(px, "AI limits");
    if (!i->ai_count) empty(px, "No limits to show");
    for (int n = 0; n < i->ai_count; n++) {
        int y = TOP + n * (ROW + GAP), inner = WIDE - 2 * PAD, left = i->ai[n].resets_s - passed_s;
        bool near = i->ai[n].percent >= 80;
        char text[40];
        card(px, y, ROW);
        draw_text(px, MARGIN + PAD, y + 4, inner - 50, TEXT_LEFT, &FONT_BODY, INK, 1.f, i->ai[n].name);
        snprintf(text, sizeof text, "%d%%", i->ai[n].percent);
        draw_text(px, MARGIN + PAD, y + 4, inner, TEXT_RIGHT, &FONT_BODY, near ? EMBER : INK, 1.f, text);
        if (left >= 86400) snprintf(text, sizeof text, "Resets in %d d %d h", left / 86400, left / 3600 % 24);
        else if (left >= 3600) snprintf(text, sizeof text, "Resets in %d h %d min", left / 3600, left / 60 % 60);
        else if (left > 0) snprintf(text, sizeof text, "Resets in %d min", left / 60 + 1);
        else snprintf(text, sizeof text, "Used so far");
        draw_text(px, MARGIN + PAD, y + 23, inner, TEXT_LEFT, &FONT_SMALL, INK, MUTED, text);
        bar(px, MARGIN + PAD, y + 45, inner, i->ai[n].percent / 100.f, near ? EMBER : INK);
    }
}

static void music(uint16_t *px, const info_t *i, int passed_s) {
    title(px, i->music.there && !i->music.playing ? "Paused" : "Now playing");
    if (!i->music.there) {
        empty(px, "Nothing is playing");
        return;
    }
    const int h = 3 * ROW + 2 * GAP, inner = WIDE - 2 * PAD;
    card(px, TOP, h);
    int lines = draw_paragraph(NULL, 0, 0, inner, 27, 0, 2, TEXT_CENTER, &FONT_TITLE, INK, 1.f, i->music.title);
    int y = TOP + (lines > 1 ? 10 : 22);
    draw_paragraph(px, MARGIN + PAD, y, inner, 27, 0, 2, TEXT_CENTER, &FONT_TITLE, INK, 1.f, i->music.title);
    y += (lines > 1 ? 2 : 1) * 27 + 4;
    draw_text(px, MARGIN + PAD, y, inner, TEXT_CENTER, &FONT_BODY, INK, MUTED, i->music.artist);
    int at = i->music.position_s + (i->music.playing ? passed_s : 0);
    if (i->music.length_s > 0) {
        char text[16];
        if (at > i->music.length_s) at = i->music.length_s;
        bar(px, MARGIN + PAD, TOP + 106, inner, at / (float)i->music.length_s, EMBER);
        clock_text(text, sizeof text, at);
        draw_text(px, MARGIN + PAD, TOP + 112, inner, TEXT_LEFT, &FONT_SMALL, INK, MUTED, text);
        clock_text(text, sizeof text, i->music.length_s);
        draw_text(px, MARGIN + PAD, TOP + 112, inner, TEXT_RIGHT, &FONT_SMALL, INK, MUTED, text);
    }
    draw_text(px, MARGIN + PAD, TOP + h - 28, inner, TEXT_LEFT, &FONT_SMALL, INK, 1.f, i->music.playing ? "BOOT pause" : "BOOT play");
    draw_text(px, MARGIN + PAD, TOP + h - 28, inner, TEXT_RIGHT, &FONT_SMALL, INK, 1.f, "VOL− next");
}

/** One line of the song from `y` down, whole rows only: near the card's edge they fade, past it they are left out. Returns its height. */
static int verse(uint16_t *px, int y, int bottom, bool sung, float alpha, const char *text) {
    const font_t *font;
    int high, rows = verse_rows(text, sung, &font, &high);
    for (int n = 0; n < rows; n++) {
        int at = y + n * high, room = at - (MARGIN + PAD) < bottom - PAD - at - high ? at - (MARGIN + PAD) : bottom - PAD - at - high;
        if (room > -8) draw_paragraph(px, MARGIN + PAD, at, WIDE - 2 * PAD, high, n, 1, TEXT_LEFT, font, INK, alpha * fminf((room + 8) / 16.f, 1.f), text);
    }
    return rows * high;
}
/** The words of the song: the line sung now always in the same place, the ones before and after it around it, as many as fit. */
static void lyric(uint16_t *px, const lyric_t *l, int64_t now_ms) {
    const int bottom = TOP + 3 * ROW + 2 * GAP;
    float part = l->rise ? screen_slide_part((int)(now_ms - l->at_ms)) : 1.f;
    int sung = MARGIN + PAD + 2 * (22 + VERSE_GAP) + (int)(l->rise * (1.f - part) + .5f), y = sung;
    card(px, MARGIN, bottom - MARGIN);
    for (int n = l->at; n < l->count; n++) y += verse(px, y, bottom, n == l->at, n == l->at ? MUTED + (1.f - MUTED) * part : MUTED, l->lines[n]) + VERSE_GAP;
    y = sung;
    for (int n = l->at - 1; n >= 0; n--) {
        const font_t *font;
        int high, rows = verse_rows(l->lines[n], false, &font, &high);
        y -= VERSE_GAP + rows * high;
        verse(px, y, bottom, false, MUTED, l->lines[n]);
    }
}

static void device(uint16_t *px, const screen_t *s) {
    title(px, s->name);
    char rows[4][2][32] = {{"Wi-Fi"}, {"Power"}, {"Heat"}, {"Version"}};
    if (s->rssi == 0) snprintf(rows[0][1], 32, "Not connected");
    else snprintf(rows[0][1], 32, "%s, %d dBm", s->rssi > -60 ? "Strong" : s->rssi > -72 ? "Good" : "Weak", s->rssi);
    if (s->battery == 255) snprintf(rows[1][1], 32, "USB");
    else snprintf(rows[1][1], 32, "%d%%%s", s->battery, s->charging ? ", charging" : "");
    snprintf(rows[2][1], 32, "%d °C, %s", s->chip_c, s->heat >= HEAT_HOT ? "hot" : s->heat ? "warm" : "normal");
    snprintf(rows[3][1], 32, "%.*s", (int)strcspn(s->firmware, " "), s->firmware);
    const int h = 3 * ROW + 2 * GAP, inner = WIDE - 2 * PAD, step = (h - 2 * 9) / 4;
    card(px, TOP, h);
    for (int n = 0; n < 4; n++) {
        int y = TOP + 9 + n * step + (step - 22) / 2;
        draw_text(px, MARGIN + PAD, y, inner, TEXT_LEFT, &FONT_BODY, INK, MUTED, rows[n][0]);
        draw_text(px, MARGIN + PAD, y, inner, TEXT_RIGHT, &FONT_BODY, INK, 1.f, rows[n][1]);
    }
}

/** Where a page stands among those there are. */
static int place(const screen_t *s, page_t page) { return page - (page > PAGE_OWN && !s->computer.own.text[0]); }

page_t screen_next(const screen_t *s) {
    page_t next = (page_t)((s->page + 1) % PAGE_COUNT);
    return next == PAGE_OWN && !s->computer.own.text[0] ? (page_t)(next + 1) : next;
}

void screen_dots(uint16_t *px, const screen_t *s, page_t from, float part, bool back) {
    int count = place(s, PAGE_COUNT);
    float at = place(s, s->page);
    if (part < 1.f) {
        float step = at - place(s, from);
        if (!back && step < 0.f) step += count;  // from the last on to the first
        at = fmodf(place(s, from) + step * part, count);
    }
    for (int i = 0; i < count; i++) {
        float away = fabsf(at - i);
        away = fminf(fminf(away, count - away), 1.f);  // the last and the first are neighbours
        draw_circle(px, 120.f + (i - (count - 1) / 2.f) * 12.f, 228.f, 3.2f - .8f * away, WHITE, 1.f - .45f * away);
    }
}

#define SLIDE_MS 380.f
float screen_slide_part(int ms) {
    float left = 1.f - clampf(ms / SLIDE_MS, 0.f, 1.f);
    return 1.f - left * left * left;
}

void screen_slide(uint16_t *px, const uint16_t *from, const uint16_t *to, float part, bool back) {
    int moved = (int)(clampf(part, 0.f, 1.f) * CANVAS_W + .5f), stays = CANVAS_W - moved;
    for (int y = 0; y < CANVAS_H; y++, px += CANVAS_W, from += CANVAS_W, to += CANVAS_W) {
        memcpy(back ? px + moved : px, back ? from : from + moved, stays * sizeof *px);
        memcpy(back ? px : px + stays, back ? to + stays : to, moved * sizeof *px);
    }
}

// ---- What takes the screen for a while --------------------------------------------------------------------------------------------
static void face(uint16_t *px, const screen_t *s, float t) {
    // A little higher than on the PC, so its words fit under it on the sun.
    draw_view(6.f, 6.f, .95f);
    face_draw(px);
    draw_view(0.f, 0.f, 1.f);
    if (s->progress >= 0) bar(px, MARGIN + 40, 24, WIDE - 80, s->progress / 100.f, EMBER);
    face_mood_t mood = face_get();
    if (s->caption[0]) {
        draw_text(px, 20, 211, CANVAS_W - 40, TEXT_CENTER, &FONT_BODY, WHITE, 1.f, s->caption);
    } else if (mood == FACE_LISTENING || mood == FACE_SPEAKING) {
        for (int i = 0; i < 13; i++) {
            float middle = 1.f - fabsf(i - 6.f) / 7.f;  // the middle rises most
            float v = mood == FACE_LISTENING ? .1f + s->level * 1.1f * middle + .06f * (.5f + .5f * sinf(t * 7.f + i * .9f))
                                             : .2f + .55f * middle * (.5f + .5f * sinf(t * 9.f + i * 1.3f));
            draw_round_rect(px, 120.f + (i - 6) * 9.f, 222.f, 2.1f, 2.5f + clampf(v, 0.f, 1.f) * 8.f, 2.1f, WHITE, .95f);
        }
    }
}

/** A text in the first of two fonts in which all of it fits the height, else as much as goes in the second; returns the height it took. */
static int fitted(uint16_t *px, int x, int y, int width, int height, const font_t *big, int big_line, const font_t *small, int small_line, rgb_t colour,
                  const char *text) {
    int lines = draw_paragraph(NULL, 0, 0, width, big_line, 0, 0, TEXT_LEFT, big, INK, 1.f, text), line = big_line;
    if (lines * line > height) {
        big = small;
        line = small_line;
        lines = draw_paragraph(NULL, 0, 0, width, line, 0, 0, TEXT_LEFT, big, INK, 1.f, text);
    }
    if (lines > height / line) lines = height / line;
    draw_paragraph(px, x, y, width, line, 0, lines, TEXT_LEFT, big, colour, 1.f, text);
    return lines * line;
}

/** Who, what it is about and what it says, on a card from the top margin down to `bottom`. */
static void told_card(uint16_t *px, const told_t *t, int bottom, const char *from, const char *right, const char *foot) {
    const int inner = WIDE - 2 * PAD, x = MARGIN + PAD;
    card(px, MARGIN, bottom - MARGIN);
    draw_circle(px, x + 4.f, MARGIN + PAD + 9.f, 4.f, t->urgent ? EMBER : INK, 1.f);
    int aside = text_width(&FONT_SMALL, right);
    draw_text(px, x + 16, MARGIN + PAD, inner - 16 - (aside ? aside + 8 : 0), TEXT_LEFT, &FONT_SMALL, t->urgent ? EMBER : INK, 1.f, from);
    draw_text(px, x, MARGIN + PAD, inner, TEXT_RIGHT, &FONT_SMALL, INK, MUTED, right);
    int y = MARGIN + PAD + 22, end = bottom - PAD - (foot[0] ? 22 : 0);
    y += fitted(px, x, y, inner, 54, &FONT_TITLE, 27, &FONT_BODY, 22, INK, t->title) + 4;
    fitted(px, x, y, inner, end - y, &FONT_BODY, 22, &FONT_SMALL, 18, INK, t->body);
    draw_text(px, x, bottom - PAD - 17, inner, TEXT_LEFT, &FONT_SMALL, INK, MUTED, foot);
}

static void note(uint16_t *px, const screen_t *s) {
    const char *k = s->note.kind;
    const char *kind = s->note.from[0] ? s->note.from : !strcmp(k, "agent") ? "AI" : !strcmp(k, "reminder") ? "Reminder" : !strcmp(k, "meeting") ? "Meeting"
                       : !strcmp(k, "battery") ? "Computer" : "Notification";
    told_card(px, &s->note, CANVAS_H - MARGIN, kind, "", "BOOT close");
}

/** The AIs' sessions, one at a time: which one, and what came of it. */
static void sessions(uint16_t *px, const screen_t *s, int64_t now_ms) {
    if (!s->told_count) {
        title(px, "AI sessions");
        empty(px, "No news yet");
        return;
    }
    const told_t *t = &s->told[s->told_at];
    int ago = (int)((now_ms - t->at_ms) / 60000);
    char when[24], foot[48] = "";
    if (ago < 1) snprintf(when, sizeof when, "now");
    else if (ago < 60) snprintf(when, sizeof when, "%d min", ago);
    else if (ago < 1440) snprintf(when, sizeof when, "%d h", ago / 60);
    else snprintf(when, sizeof when, "%d d", ago / 1440);
    if (s->told_count > 1) snprintf(foot, sizeof foot, "VOL− older  %d/%d", s->told_at + 1, s->told_count);
    told_card(px, t, TOP + 3 * ROW + 2 * GAP, t->from[0] ? t->from : "AI", when, foot);
}

/** What the user's own program says: its line large, then its details. */
static void own(uint16_t *px, const computer_t *c) {
    if (!c->own.text[0]) {
        title(px, "Your own line");
        empty(px, "Nothing to show");
        return;
    }
    const int h = 3 * ROW + 2 * GAP, inner = WIDE - 2 * PAD, x = MARGIN + PAD;
    title(px, c->own.title);
    card(px, TOP, h);
    int y = TOP + PAD;
    y += fitted(px, x, y, inner, 54, &FONT_TITLE, 27, &FONT_BODY, 22, c->own.high ? EMBER : INK, c->own.text) + 6;
    fitted(px, x, y, inner, TOP + h - PAD - y, &FONT_BODY, 22, &FONT_SMALL, 18, INK, c->own.detail);
}

#define ANSWER_LINES 6
int screen_answer_pages(const char *text) {
    int lines = draw_paragraph(NULL, 0, 0, WIDE - 2 * PAD, 22, 0, 0, TEXT_LEFT, &FONT_BODY, INK, 1.f, text);
    return lines ? (lines + ANSWER_LINES - 1) / ANSWER_LINES : 1;
}
static void answer(uint16_t *px, const screen_t *s) {
    const int inner = WIDE - 2 * PAD, x = MARGIN + PAD, foot = CANVAS_H - MARGIN - PAD - 17;
    int pages = screen_answer_pages(s->answer);
    card(px, MARGIN, CANVAS_H - 2 * MARGIN);
    draw_text(px, x, MARGIN + PAD, inner, TEXT_LEFT, &FONT_SMALL, INK, 1.f, "Niro");
    // Line by line: a page does not end in an ellipsis, the rest is on the next one.
    for (int n = 0; n < ANSWER_LINES; n++)
        draw_paragraph(px, x, MARGIN + 38 + n * 22, inner, 22, s->answer_page * ANSWER_LINES + n, 1, TEXT_LEFT, &FONT_BODY, INK, 1.f, s->answer);
    draw_text(px, x, foot, inner, TEXT_LEFT, &FONT_SMALL, INK, MUTED, "BOOT close");
    if (pages > 1) {
        char text[32];
        snprintf(text, sizeof text, "%d/%d", s->answer_page + 1, pages);
        draw_text(px, x, MARGIN + PAD, inner, TEXT_RIGHT, &FONT_SMALL, INK, MUTED, text);
        draw_text(px, x, foot, inner, TEXT_RIGHT, &FONT_SMALL, INK, MUTED, "VOL− more");
    }
}

static void code(uint16_t *px, const screen_t *s) {
    draw_text(px, MARGIN, 26, WIDE, TEXT_CENTER, &FONT_TITLE, INK, 1.f, "Enter the code");
    draw_text(px, MARGIN, 58, WIDE, TEXT_CENTER, &FONT_SMALL, INK, MUTED, "It is on your computer’s screen");
    const float w = 30.f, gap = 6.f, x0 = (CANVAS_W - 6 * w - 5 * gap) / 2.f;
    for (int i = 0; i < 6; i++) {
        float x = x0 + i * (w + gap);
        bool on = i == s->cursor;
        draw_round_rect(px, x + w / 2.f, 118.f, w / 2.f, 23.f, 9.f, on ? INK : WHITE, on ? 1.f : .62f);
        char digit[2] = {(char)('0' + s->digits[i]), 0};
        draw_text(px, (int)x, 104, (int)w, TEXT_CENTER, &FONT_TITLE, on ? WHITE : INK, 1.f, digit);
    }
    draw_text(px, MARGIN, 162, WIDE, TEXT_CENTER, &FONT_SMALL, INK, 1.f, "VOL+ and VOL− change it");
    draw_text(px, MARGIN, 182, WIDE, TEXT_CENTER, &FONT_SMALL, INK, 1.f, s->cursor == 5 ? "BOOT finishes" : "BOOT goes on");
}

// ---- The screen --------------------------------------------------------------------------------------------------------------------
/** A page that has nothing to list shows the mascot. */
static bool page_with_face(const screen_t *s) {
    return s->page == PAGE_HOME || (s->page == PAGE_COMPUTER && !s->computer.count) || (s->page == PAGE_OWN && !s->computer.own.text[0]) || (s->page == PAGE_SESSIONS && !s->told_count) || (s->page == PAGE_TODAY && !s->info.next_count) || (s->page == PAGE_AI && !s->info.ai_count) ||
           (s->page == PAGE_MUSIC && !s->info.music.there && !s->lyric.count);
}
bool screen_soft(const screen_t *s) { return !(s->view == VIEW_FACE || (s->view == VIEW_PAGES && s->page == PAGE_HOME)); }
bool screen_moves(const screen_t *s) { return s->view == VIEW_FACE || (s->view == VIEW_PAGES && page_with_face(s)); }
bool screen_glides(const screen_t *s, int64_t now_ms) {
    return s->view == VIEW_PAGES && s->page == PAGE_MUSIC && s->lyric.rise && now_ms - s->lyric.at_ms < SLIDE_MS + 100;  // with one frame at its end
}

void screen_draw(uint16_t *px, const screen_t *s, int64_t now_ms, float t) {
    int passed_s = (int)((now_ms - s->info.at_ms) / 1000);
    switch (s->view) {
    case VIEW_FACE: face(px, s, t); break;
    case VIEW_NOTE: note(px, s); break;
    case VIEW_ANSWER: answer(px, s); break;
    case VIEW_CODE: code(px, s); break;
    case VIEW_PAGES:
        switch (s->page) {
        case PAGE_COMPUTER: computer(px, &s->computer); break;
        case PAGE_OWN: own(px, &s->computer); break;
        case PAGE_SESSIONS: sessions(px, s, now_ms); break;
        case PAGE_TODAY: today(px, &s->info); break;
        case PAGE_AI: ai(px, &s->info, passed_s); break;
        case PAGE_MUSIC:
            if (s->lyric.count) lyric(px, &s->lyric, now_ms);
            else music(px, &s->info, passed_s);
            break;
        case PAGE_DEVICE: device(px, s); break;
        default: home(px, s, passed_s); break;
        }
        break;
    }
}
