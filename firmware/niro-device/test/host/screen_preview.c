// Draws the device's screens on the PC with the firmware's own code, to look at them and to test them. How they move is in ui_test.c.
//   screen_preview sheet OUT_DIR    a frame of every screen and mood, as OUT_DIR/<n>_<name>.ppm (screen_sheet.py makes one picture of them)
//   screen_preview test             every screen and mood over time, with the longest and the oddest texts, in a buffer with guard words around it
//   screen_preview bench            how long a frame takes here (relative, not the board's speed)
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "draw.h"
#include "screen.h"

#define PIXELS (CANVAS_W * CANVAS_H)
static uint16_t arena[PIXELS + 128], *const px = arena + 64;
static int made;

static const char *INFO =
    "{\"t\":\"info\",\"now\":1798238460,\"next\":[{\"title\":\"Design review\",\"when\":\"Today 23:30\"},{\"title\":\"Call the workshop about the board\",\"when\":\"Tomorrow "
    "09:00\"},{\"title\":\"Year-end backup\",\"when\":\"Mon 28 Dec\"}],\"ai\":[{\"name\":\"Claude 5 h\",\"percent\":42,\"resets\":7980},{\"name\":\"Claude "
    "week\",\"percent\":86,\"resets\":190800},{\"name\":\"Codex 5 h\",\"percent\":12,\"resets\":15000}],\"music\":{\"title\":\"Glass Hours\",\"artist\":\"Nightfall "
    "Collective\",\"playing\":true,\"position\":79,\"length\":213}}";

// Five lines of a made-up song, the third one sung.
static const char *LYRIC = "{\"t\":\"lyric\",\"lines\":[\"The city hums below the glass\",\"We count the hours as they pass\",\"And every light turns into gold\",\"Stay "
                           "until the night is old\",\"Stay with me\",\"Oh, stay\"],\"at\":2}";

static const char *COMPUTER =
    "{\"t\":\"computer\",\"rows\":[{\"name\":\"CPU\",\"note\":\"71 °C\",\"percent\":12,\"high\":false},{\"name\":\"GPU\",\"note\":\"91 °C\",\"percent\":97,"
    "\"high\":true},{\"name\":\"RAM\",\"note\":\"17 GB free\",\"percent\":46},{\"name\":\"Disk\",\"note\":\"1284 GB free\",\"percent\":64}],\"own\":{\"title\":\"My "
    "shop\",\"text\":\"Packing the orders (+3)\",\"detail\":\"158 sent\\n80 waiting\\n12 need you\",\"high\":false}}";

/** A whole frame, with the mascot standing where it belongs. */
static void draw(const screen_t *s, int64_t now_ms, float t) {
    spot_t at = screen_spot(s);
    screen_draw(px, s, now_ms, t);
    screen_dots(px, s);
    face_draw(px, at.x, at.ground, at.scale);
}
static void save(const char *dir, const char *name) {
    char path[512];
    snprintf(path, sizeof path, "%s/%02d_%s.ppm", dir, made++, name);
    FILE *f = fopen(path, "wb");
    if (!f) exit(1);
    fprintf(f, "P6 240 240 255\n");
    for (int i = 0; i < PIXELS; i++) {
        uint16_t p = px[i];
        uint8_t c[3] = {(uint8_t)((p >> 11) * 255 / 31), (uint8_t)((p >> 5 & 63) * 255 / 63), (uint8_t)((p & 31) * 255 / 31)};
        fwrite(c, 1, 3, f);
    }
    fclose(f);
}
static void dump(const char *dir, const char *name, screen_t *s) {
    screen_fill(s);
    face_ember(screen_colour(s), s->progress >= 0 ? s->progress / 100.f : -1.f);
    for (int i = 0; i < 90; i++) face_step(33);
    draw(s, 1000, 1.f);
    save(dir, name);
}
static void settle(face_mood_t mood) {
    face_init(7 + (uint32_t)mood);
    face_set(mood);
    for (int i = 0; i < 70; i++) face_step(33);
}
static screen_t fresh(void) {
    screen_t s = {.progress = -1, .dialled.digit = -1, .rssi = -39, .chip_c = 46, .battery = 255, .name = "Niro Device 9D34", .firmware = "0.8.0 preview"};
    if (!screen_info(&s.info, INFO, 0) || !screen_computer(&s.computer, COMPUTER)) exit(1);
    s.told[0] = (told_t){1, -4 * 60000, false, "agent", "Claude · niro-control", "Update over Wi-Fi", "The new firmware runs on the board, sent without a cable. The slide between the pages is in too."};
    s.told[1] = (told_t){2, -31 * 60000, true, "agent", "ChatGPT · website", "Fix the checkout page", "May I run npm install?"};
    s.told[2] = (told_t){3, -200 * 60000, false, "agent", "DeepSeek · docs", "Tidy the docs", "All 14 links work now."};
    s.told_count = 3;
    return s;
}

static int sheet(const char *dir) {
    screen_t s = fresh();
    settle(FACE_IDLE);
    s.view = VIEW_PAGES;
    static const char *PAGES[] = {"Home", "Computer", "Your own line", "AI sessions", "Next up", "AI limits", "Music", "Device"};
    for (int p = 0; p < PAGE_COUNT; p++) { s.page = (page_t)p; dump(dir, PAGES[p], &s); }
    s.page = PAGE_MUSIC; screen_lyric(&s.lyric, LYRIC, 0); dump(dir, "Lyrics", &s);
    s.info = (info_t){.known = true, .local_ms = 1798238460000};
    s.page = PAGE_TODAY; dump(dir, "Nothing planned", &s);
    s = fresh(); s.view = VIEW_PAGES; s.page = PAGE_SESSIONS; s.told_at = 1; dump(dir, "AI needs you", &s);
    s.page = PAGE_HOME; s.chip_c = 84; s.heat = HEAT_HOT; dump(dir, "Too warm", &s);
    s = fresh();
    s.view = VIEW_NOTE; s.note = s.told[0];
    dump(dir, "Notification", &s);
    s.view = VIEW_ANSWER;
    strcpy(s.answer, "Besok cerah berawan, 24 sampai 31 °C, dengan hujan ringan menjelang sore. Bawa payung kalau pulang setelah jam lima. Rapat pertama jam sembilan pagi, jadi berangkat sekitar jam delapan sudah cukup.");
    dump(dir, "Answer", &s);
    s.view = VIEW_CODE; memcpy(s.digits, "\4\7\1\0\0\0", 6); s.cursor = 3; dump(dir, "Pairing", &s);
    s.view = VIEW_FACE; settle(FACE_THINKING); s.progress = 45; strcpy(s.caption, "Updating 45%"); dump(dir, "Update", &s);
    s.progress = -1; s.level = .7f;
    static const char *CAPTION[FACE_COUNT] = {"", "Connected", "", "Thinking", "", "Reminder", "", "Joining Wi-Fi", "Press BOOT to pair", "", "Computer is away", ""};
    for (int m = 0; m < FACE_COUNT; m++) {
        settle((face_mood_t)m);
        strcpy(s.caption, CAPTION[m]);
        dump(dir, face_name((face_mood_t)m), &s);
    }
    settle(FACE_IDLE);
    s = fresh();
    s.view = VIEW_PAGES;
    s.info.timer.there = true;
    s.info.timer.left_s = 1498;
    strcpy(s.info.timer.label, "Deep work");
    dump(dir, "Paused focus timer", &s);
    s.page = PAGE_MUSIC;
    s.info.music.playing = false;
    strcpy(s.info.music.title, "Lanterns at the end of the evening");
    strcpy(s.info.music.artist, "The Small Hours Recording Ensemble");
    dump(dir, "Paused track", &s);
    s.page = PAGE_DEVICE;
    s.rssi = 0; s.chip_c = 0; s.battery = 100; s.charging = true;
    dump(dir, "Charging offline", &s);
    s.page = PAGE_COMPUTER;
    strcpy(s.computer.rows[3].name, "Archive storage");
    strcpy(s.computer.rows[3].note, "1284.5 GB available");
    s.computer.rows[3].percent = 100; s.computer.rows[3].high = true;
    dump(dir, "Long readings", &s);
    s = (screen_t){.view = VIEW_PAGES, .progress = -1};
    s.page = PAGE_COMPUTER; dump(dir, "No readings", &s);
    s.page = PAGE_SESSIONS; dump(dir, "No sessions", &s);
    s.page = PAGE_AI; dump(dir, "No limits", &s);
    s.page = PAGE_MUSIC; dump(dir, "No music", &s);
    s.page = PAGE_HOME; dump(dir, "Nothing on", &s);
    s.wake = true; dump(dir, "Waits for its name", &s);
    s = fresh(); s.view = VIEW_PAGES; s.page = PAGE_OWN;
    s.computer.own.high = true;
    strcpy(s.computer.own.text, "Dispatch queue needs attention");
    dump(dir, "Custom warning", &s);
    s.view = VIEW_NOTE; s.note = s.told[1]; dump(dir, "Urgent notification", &s);
    s.view = VIEW_CODE; memcpy(s.digits, "\4\7\1\3\6\2", 6); s.cursor = 5;
    dump(dir, "Confirm last digit", &s);
    s.view = VIEW_FACE; settle(FACE_SAD); strcpy(s.caption, "Hold BOOT: forget PC"); dump(dir, "Pairing forgotten", &s);
    return 0;
}

static int failures, frames;
/** Draws it as ui.c does, the words and then the mascot over them, and looks for what strays. */
static void check(const screen_t *s, int64_t now_ms, const char *what) {
    static uint16_t words[PIXELS];
    memset(arena, 0xA5, sizeof arena);
    screen_draw(px, s, now_ms, now_ms / 1000.f);
    int drawn = 0, edge = 0, stray = 0, lost = 0;
    // Nothing on the outermost pixels: a text that touches the edge is cut off there.
    for (int i = 0; i < CANVAS_W; i++) edge += px[i] || px[PIXELS - 1 - i] || px[i * CANVAS_W] || px[i * CANVAS_W + CANVAS_W - 1];
    screen_dots(px, s);
    memcpy(words, px, sizeof words);
    spot_t at = screen_spot(s);
    face_draw(px, at.x, at.ground, at.scale);
    // Only the rows that it says it is on are sent to the display.
    rows_t stands = face_rows(at.ground, at.scale);
    for (int i = 0; i < PIXELS; i++) {
        drawn += !!px[i];
        lost += px[i] != words[i] && (i / CANVAS_W < stands.from || i / CANVAS_W >= stands.to);
    }
    for (int i = 0; i < 64; i++) stray += arena[i] != 0xA5A5 || arena[64 + PIXELS + i] != 0xA5A5;
    frames++;
    if (drawn < 400) { printf("%s: almost nothing drawn (%d)\n", what, drawn); failures++; }
    if (edge) { printf("%s: something is cut off at the edge\n", what); failures++; }
    if (stray) { printf("%s: a write strayed out of the canvas\n", what); failures++; }
    if (lost) { printf("%s at %lld ms: the mascot is drawn on rows that it is not on (%d pixels)\n", what, (long long)now_ms, lost); failures++; }
}
#define EXPECT(ok) do { if (!(ok)) { printf("line %d: %s\n", __LINE__, #ok); failures++; } } while (0)

static int test(void) {
    static const char *TEXTS[] = {"", "x", "Wwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwwww", "a b c d e f g h i j k l m n o p q r s t u v w x y z a b c d e f g h i j k l m n o",
                                  "Émile · “très” — 24 °C …", "😀😀😀", "\xC3", "\xF0\x9F", "one\ntwo\n\nthree   four", "%s%n%d"};
    for (size_t n = 0; n < sizeof TEXTS / sizeof *TEXTS; n++) {
        screen_t s = fresh();
        for (int i = 0; i < 3; i++) {
            snprintf(s.info.next[i].title, sizeof s.info.next[i].title, "%s", TEXTS[n]);
            snprintf(s.info.next[i].when, sizeof s.info.next[i].when, "%s", TEXTS[n]);
            snprintf(s.info.ai[i].name, sizeof s.info.ai[i].name, "%s", TEXTS[n]);
            snprintf(s.computer.rows[i].name, sizeof s.computer.rows[i].name, "%s", TEXTS[n]);
            snprintf(s.computer.rows[i].note, sizeof s.computer.rows[i].note, "%s", TEXTS[n]);
        }
        snprintf(s.info.music.title, sizeof s.info.music.title, "%s", TEXTS[n]);
        snprintf(s.info.music.artist, sizeof s.info.music.artist, "%s", TEXTS[n]);
        snprintf(s.note.title, sizeof s.note.title, "%s", TEXTS[n]);
        snprintf(s.note.body, sizeof s.note.body, "%s", TEXTS[n]);
        snprintf(s.note.from, sizeof s.note.from, "%s", TEXTS[n]);
        s.told[n % 3] = s.note;
        s.told_at = n % 3;
        s.heat = (heat_t)(n % 3);
        s.computer.count = n % 5;
        snprintf(s.computer.own.title, sizeof s.computer.own.title, "%s", TEXTS[n]);
        snprintf(s.computer.own.text, sizeof s.computer.own.text, "%s", TEXTS[n]);
        snprintf(s.computer.own.detail, sizeof s.computer.own.detail, "%s", TEXTS[n]);
        for (int i = 0; i < 6 && strlen(s.answer) + strlen(TEXTS[n]) + 2 < sizeof s.answer; i++) strcat(strcat(s.answer, TEXTS[n]), " ");
        settle(FACE_IDLE);
        for (int p = 0; p < PAGE_COUNT; p++) { s.view = VIEW_PAGES; s.page = (page_t)p; check(&s, 5000, "page"); }
        s.page = PAGE_MUSIC; s.lyric.count = LYRIC_MAX; s.lyric.at = n % LYRIC_MAX; s.lyric.rise = n % 2 * 60;
        for (int i = 0; i < LYRIC_MAX; i++) snprintf(s.lyric.lines[i], sizeof s.lyric.lines[i], "%s", i == s.lyric.at && !TEXTS[n][0] ? "x" : TEXTS[n]);
        for (int ms = 0; ms < 500; ms += 50) check(&s, ms, "lyrics");
        s.view = VIEW_NOTE; check(&s, 5000, "notification");
        s.view = VIEW_ANSWER;
        for (s.answer_page = 0; s.answer_page < screen_answer_pages(s.answer); s.answer_page++) check(&s, 5000, "answer");
    }
    screen_t s = fresh();
    s.view = VIEW_CODE;
    for (s.cursor = 0; s.cursor < 6; s.cursor++) check(&s, 0, "code");
    // Every mood, three seeds, a minute of animation each, big and small.
    for (int m = 0; m < FACE_COUNT; m++) {
        EXPECT(face_from_name(face_name((face_mood_t)m)) == m);
        for (uint32_t seed = 1; seed <= 3; seed++) {
            face_init(seed * 7919u);
            face_set((face_mood_t)m);
            for (int step = 0; step < 1800; step++) {
                if (step % 400 == 199) face_poke();
                face_step(33);
                if (step % 12) continue;
                s.view = step % 24 ? VIEW_FACE : VIEW_PAGES;
                s.level = (step % 100) / 100.f;
                check(&s, step * 33, face_name((face_mood_t)m));
            }
        }
    }
    // Everything it does of its own, at every size that it has, while it is thrown about.
    for (int act = ACT_YAWN; act < ACT_COUNT; act++) {
        settle(FACE_IDLE);
        int ms = (int)(face_act((face_act_t)act) * 1000.f) + 500;
        EXPECT(ms > 1000);
        for (int step = 0; step * 20 < ms; step++) {
            if (step % 40 == 20) face_fly(step % 80 > 40 ? 1.f : -1.f, 1.f, 1.f), face_land(1.f, 1.f), face_hop(40.f);
            if (step % 40 == 30) face_fly(0.f, 0.f, 0.f);
            face_step(20);
            s.view = step % 3 ? VIEW_PAGES : VIEW_FACE;
            s.page = step % 3 == 1 ? PAGE_HOME : PAGE_DEVICE;
            check(&s, step * 20, "act");
        }
    }
    face_set(FACE_COUNT);
    EXPECT(face_get() < FACE_COUNT && face_from_name("nope") == -1 && face_from_name("") == -1);
    // Its own warmth: each step up at its own degree, back only once clearly cooler.
    heat_t heat = HEAT_FINE;
    static const struct { float c; heat_t want; } HEAT[] = {{60, 0}, {71.9f, 0}, {72, 1}, {68, 1}, {66, 0}, {83, 2}, {77, 2}, {75, 1}, {95, 3}, {87, 3}, {85, 2}, {40, 0}, {99, 3}};
    for (size_t i = 0; i < sizeof HEAT / sizeof *HEAT; i++) EXPECT((heat = heat_next(heat, HEAT[i].c)) == HEAT[i].want);
    // A slide begins on the one page and ends on the other. Between, each of its rows has the two side by side, and no other row is touched.
    static uint16_t a[PIXELS], b[PIXELS];
    for (int i = 0; i < PIXELS; i++) { a[i] = (uint16_t)(1000 + i % CANVAS_W); b[i] = (uint16_t)(2000 + i % CANVAS_W); }
    const rows_t some = {34, 204};
    const size_t from = some.from * CANVAS_W, size = (some.to - some.from) * CANVAS_W * sizeof *px;
    for (int n = 0; n < 2 * SCREEN_WAVES; n++) {
        for (int ms = 0; ms <= 700; ms += 7) {
            memset(arena, 0xA5, sizeof arena);
            screen_slide(px, a, b, some, ms, n / 2, n & 1);
            int torn = 0;
            for (int i = 0; i < PIXELS; i++) {
                int p = px[i], q = i % CANVAS_W ? px[i - 1] : -1;
                if (i / CANVAS_W < some.from || i / CANVAS_W >= some.to) torn += p != 0xA5A5;
                else torn += !(q < 0 || p == q + 1 || (q == 1239 && p == 2000) || (q == 2239 && (p == 1000 || !p)) || (!q && (!p || p == 2000)));
            }
            EXPECT(!torn);
            if (!ms) EXPECT(!memcmp(px + from, a + from, size));
            if (ms == 700) EXPECT(!memcmp(px + from, b + from, size));
        }
        // When the turn is over the page is as good as there: what is left to go is not to be seen.
        screen_slide(px, a, b, some, SCREEN_SLIDE_MS, n / 2, n & 1);
        for (int y = some.from; y < some.to; y++) EXPECT(abs(px[y * CANVAS_W + 120] - 2120) <= 2);
    }
    EXPECT(screen_settle(-5.f) == 0.f && screen_settle(0.f) == 0.f && screen_settle(5000.f) == 1.f);
    // A circle has the one picture in it and the other around it, wherever it is.
    for (int n = 0; n < 60; n++) {
        float x = n * 37 % 240, y = n * 71 % 240, radius = n % 20 * 20.f;
        screen_iris(px, a, b, x, y, radius, (rgb_t){255, 138, 76});
        int wrong = 0;
        for (int i = 0; i < PIXELS; i++) {
            float away = hypotf(i % CANVAS_W + .5f - x, i / CANVAS_W + .5f - y);
            wrong += (away < radius - 1.f && px[i] != a[i]) || (away > (radius ? radius + 4.f : 0.f) && px[i] != b[i]);
        }
        EXPECT(!wrong);
    }
    for (int i = 0; i < 64; i++) EXPECT(arena[i] == 0xA5A5 && arena[64 + PIXELS + i] == 0xA5A5);
    // What gives way to what: pages slide, what comes over them opens out of the mascot and closes into it, and what stays the same stays.
    screen_t was = fresh(), is;
    was.view = VIEW_PAGES;
#define TURN(change, want_kind, want_back) do { is = was; change; turn_t t = screen_turn(&was, &is); EXPECT(t.kind == want_kind && t.back == want_back); } while (0)
    TURN(, TURN_NONE, false);
    TURN(is.page = screen_next(&was), TURN_SLIDE, false);
    TURN(is.view = VIEW_NOTE, TURN_OPEN, false);
    TURN(is.view = VIEW_FACE, TURN_CLOSE, false);
    TURN(is.info.timer.there = true, TURN_SLIDE, false);
    TURN(strcpy(is.info.next[1].title, "Another"), TURN_NONE, false);  // it is not on this page
    was.info.timer.there = was.info.timer.running = true; was.info.timer.left_s = 9;
    TURN(is.info.timer.left_s = 8, TURN_NONE, false);
    was.page = PAGE_MUSIC;
    TURN(is.page = PAGE_HOME, TURN_SLIDE, true);
    TURN(strcpy(is.info.music.title, "Low Tide"), TURN_SLIDE, false);
    TURN(is.info.music.playing = false, TURN_NONE, false);
    was.page = PAGE_DEVICE;
    TURN(is.page = PAGE_HOME, TURN_SLIDE, false);
    was.view = VIEW_ANSWER; was.answer_page = 1;
    TURN(is.answer_page = 0, TURN_SLIDE, true);
    TURN(is.view = VIEW_PAGES, TURN_CLOSE, false);
#undef TURN
    // What is in the bars comes to rest where it should, and never leaves them.
    was.view = VIEW_PAGES; was.page = PAGE_AI;
    screen_fill(&was);
    EXPECT(!screen_flow(&was, 20) && was.flow[1].at == .86f);
    was.info.ai[1].percent = 100; was.info.ai[2].percent = 0;
    screen_swash(&was);
    int flows = 0;
    while (screen_flow(&was, 20) && ++flows < 500) for (int n = 0; n < 4; n++) EXPECT(was.flow[n].at >= 0.f && was.flow[n].at <= 1.f);
    EXPECT(flows > 10 && flows < 150 && was.flow[1].at == 1.f && was.flow[2].at == 0.f);
    // What the computer sends: read whole, cut to size, and refused when it is not that.
    info_t i = {0};
    EXPECT(!screen_info(&i, "", 0) && !screen_info(&i, "{", 0) && !screen_info(&i, "{\"now\":\"x\"}", 0) && !i.known);
    EXPECT(screen_info(&i, INFO, 7) && i.at_ms == 7 && i.next_count == 3 && i.ai[1].percent == 86 && i.music.playing && !i.timer.there);
    EXPECT(screen_info(&i, "{\"now\":1,\"next\":[1,2,3,4,5],\"ai\":[{\"percent\":900}],\"music\":3,\"timer\":{\"label\":7}}", 0) && i.next_count == 3 && i.ai[0].percent == 100 && !i.music.there && i.timer.there);
    EXPECT(screen_info(&i, "{\"now\":1,\"next\":[{\"when\":\"aaaaaaaaaaaaaaaaaaaaaa\xC3\xA9\"}]}", 0) && strlen(i.next[0].when) == 22);
    EXPECT(screen_info(&i, "{\"now\":1,\"next\":[{\"when\":\"aaaaaaaaaaaaaaaaaaaaa\xC3\xA9\"}]}", 0) && strlen(i.next[0].when) == 23);
    EXPECT(text_width(&FONT_BODY, "😀") == text_width(&FONT_BODY, "?"));
    // The clock runs on by itself: a message is late by up to a second, and does not turn it back by that. Another time is taken as it is.
    EXPECT(screen_info(&i, "{\"now\":100}", 5000) && screen_clock_ms(&i, 5000) == 100000);
    EXPECT(screen_info(&i, "{\"now\":101}", 6900) && screen_clock_ms(&i, 6900) == 101899);
    EXPECT(screen_info(&i, "{\"now\":105}", 7000) && screen_clock_ms(&i, 7000) == 105000);
    EXPECT(screen_info(&i, "{\"now\":50}", 8000) && screen_clock_ms(&i, 8000) == 50000);
    computer_t c = {0};
    EXPECT(!screen_computer(&c, "") && !screen_computer(&c, "{\"rows\":3}") && !c.count);
    EXPECT(screen_computer(&c, COMPUTER) && c.count == 4 && c.rows[1].high && !c.rows[2].high && !strcmp(c.own.detail, "158 sent\n80 waiting\n12 need you"));
    EXPECT(screen_computer(&c, "{\"rows\":[1,2,3,4,{\"percent\":-5}],\"own\":7}") && c.count == 4 && !c.rows[0].percent && !c.own.text[0]);
    // The words of a song: read whole; the next line glides into its place, a jump does not, and none at the end.
    lyric_t l = {0};
    EXPECT(!screen_lyric(&l, "", 0) && !screen_lyric(&l, "{\"lines\":3}", 0) && !l.count);
    EXPECT(screen_lyric(&l, LYRIC, 5) && l.count == 6 && l.at == 2 && !strcmp(l.lines[l.at], "And every light turns into gold") && !l.rise);
    EXPECT(screen_lyric(&l, "{\"lines\":[\"And every light turns into gold\",\"…\",\"Stay until the night is old\"],\"at\":1}", 9) && l.rise > 0 && l.at_ms == 9);
    EXPECT(screen_lyric(&l, "{\"lines\":[\"Before\",\"Stay until the night is old\"],\"at\":1}", 0) && l.rise > 0);  // out of a pause
    EXPECT(screen_lyric(&l, "{\"lines\":[\"Elsewhere\",\"In the song\"],\"at\":1}", 0) && !l.rise);
    EXPECT(screen_lyric(&l, "{\"lines\":[1,2,3,4,5,6,7,8],\"at\":90}", 0) && l.count == LYRIC_MAX && l.at == LYRIC_MAX - 1);
    EXPECT(screen_lyric(&l, "{\"lines\":[],\"at\":-4}", 0) && !l.count && !l.at && !l.rise);
    // Its warning is seen.
    screen_t calm = fresh();
    calm.view = VIEW_PAGES; calm.page = PAGE_OWN;
    draw(&calm, 0, 0.f); memcpy(a, px, sizeof a);
    calm.computer.own.high = true;
    draw(&calm, 0, 0.f); EXPECT(memcmp(a, px, sizeof a));
    // With nothing on, Home has one line, in the middle of the room that two take, and no empty line where the other was.
    int middle[2] = {0};
    for (int wake = 0; wake < 2; wake++) {
        screen_t s = {.view = VIEW_PAGES, .page = PAGE_HOME, .progress = -1, .wake = wake};
        check(&s, 5000, "nothing on");
        screen_draw(px, &s, 5000, 5.f);
        int from = 0, to = 0, lines = 0;
        for (int y = 168, was = 0; y < 230; y++) {
            int ink = 0;
            for (int x = 0; x < CANVAS_W; x++) ink |= px[y * CANVAS_W + x];
            if (ink && !was) lines++;
            if (ink) from = from ? from : y, to = y;
            was = ink;
        }
        EXPECT(lines == 1 + wake);
        middle[wake] = from + to;
    }
    EXPECT(abs(middle[0] - middle[1]) <= 6);  // twice the middle; the "y" of "Say" reaches lower
    // Every page comes once round; the user's own only while it says something.
    for (int own = 0; own < 2; own++) {
        screen_t s = {.page = PAGE_HOME};
        if (own) strcpy(s.computer.own.text, "x");
        int seen = 0, turns = 0;
        do { seen |= 1 << s.page; s.page = screen_next(&s); turns++; } while (s.page != PAGE_HOME && turns < 20);
        EXPECT(turns == PAGE_COUNT - !own && !!(seen & 1 << PAGE_OWN) == own);
    }
    printf("%d frames: %s\n", frames, failures ? "FAILED" : "ok");
    return failures ? 1 : 0;
}

static double seconds(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec + t.tv_nsec / 1e9; }
static void bench_screen(screen_t *s, const char *name) {
    screen_fill(s);
    double start = seconds();
    for (int n = 0; n < 500; n++) {
        face_step(33);
        draw(s, n * 33, n * .033f);
    }
    printf("%s %.3f ms\n", name, (seconds() - start) * 2.);
}
static int bench(void) {
    screen_t s = fresh();
    settle(FACE_IDLE);
    s.view = VIEW_FACE; bench_screen(&s, "face");
    s.view = VIEW_PAGES;
    static const char *names[] = {"home", "computer", "own", "sessions", "next", "limits", "music", "device"};
    for (int p = 0; p < PAGE_COUNT; p++) {
        s.page = (page_t)p;
        bench_screen(&s, names[p]);
    }
    s.page = PAGE_MUSIC; screen_lyric(&s.lyric, LYRIC, 0); bench_screen(&s, "lyrics");
    s.view = VIEW_NOTE; s.note = s.told[0]; bench_screen(&s, "notice");
    s.view = VIEW_ANSWER;
    while (strlen(s.answer) + strlen(s.note.body) + 2 < sizeof s.answer) strcat(strcat(s.answer, s.note.body), " ");
    s.answer_page = screen_answer_pages(s.answer) / 2; bench_screen(&s, "long answer");
    s.view = VIEW_CODE; bench_screen(&s, "pairing");
    return 0;
}

int main(int argc, char **argv) {
    if (argc == 3 && !strcmp(argv[1], "sheet")) return sheet(argv[2]);
    if (argc == 2 && !strcmp(argv[1], "test")) return test();
    if (argc == 2 && !strcmp(argv[1], "bench")) return bench();
    return 2;
}
