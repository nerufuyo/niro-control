// Draws the device's screens on the PC with the firmware's own code, to look at them and to test them.
//   screen_preview sheet OUT_DIR    a frame of every screen and mood, as OUT_DIR/<n>_<name>.ppm (screen_sheet.py makes one picture of them)
//   screen_preview slide OUT_DIR    the frames of a slide from one page to the next
//   screen_preview glide OUT_DIR    the frames of one line of a song giving way to the next
//   screen_preview test             every screen and mood over time, with the longest and the oddest texts, in a buffer with guard words around it
//   screen_preview bench            how long a frame takes here (relative, not the board's speed)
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

static void draw(const screen_t *s, int64_t now_ms, float t) {
    draw_backdrop(px, screen_soft(s));
    screen_draw(px, s, now_ms, t);
    if (s->view == VIEW_PAGES) screen_dots(px, s, s->page, 1.f, false);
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
static void dump(const char *dir, const char *name, const screen_t *s) {
    draw(s, 1000, 1.f);
    save(dir, name);
}
static void settle(face_mood_t mood) {
    face_init(7 + (uint32_t)mood);
    face_set(mood);
    for (int i = 0; i < 70; i++) face_step(33);
}
static screen_t fresh(void) {
    screen_t s = {.progress = -1, .rssi = -39, .chip_c = 46, .battery = 255, .name = "Niro Device 9D34", .firmware = "0.4.0 a5923ae5"};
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
    s.info = (info_t){.known = true, .local_s = 1798238460};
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
    return 0;
}

static int failures, frames;
static void check(const screen_t *s, int64_t now_ms, const char *what) {
    static uint16_t bare[2][PIXELS];
    static bool ready;
    if (!ready) { draw_backdrop(bare[0], false); draw_backdrop(bare[1], true); ready = true; }
    memset(arena, 0xA5, sizeof arena);
    memcpy(px, bare[screen_soft(s)], sizeof bare[0]);
    screen_draw(px, s, now_ms, now_ms / 1000.f);
    frames++;
    int drawn = 0, stray = 0;
    for (int i = 0; i < PIXELS; i++) drawn += px[i] != bare[screen_soft(s)][i];
    for (int i = 0; i < 64; i++) stray += arena[i] != 0xA5A5 || arena[64 + PIXELS + i] != 0xA5A5;
    if (stray || drawn < 2500) { printf("%s: %s (%d)\n", what, stray ? "a write strayed out of the canvas" : "almost nothing drawn", drawn); failures++; }
    // Nothing but the backdrop on the outermost pixels: a text or a card that touches the edge is cut off there.
    int edge = 0;
    for (int i = 0; i < CANVAS_W; i++)
        edge += px[i] != bare[screen_soft(s)][i] || px[PIXELS - 1 - i] != bare[screen_soft(s)][PIXELS - 1 - i] ||
                px[i * CANVAS_W] != bare[screen_soft(s)][i * CANVAS_W] || px[i * CANVAS_W + CANVAS_W - 1] != bare[screen_soft(s)][i * CANVAS_W + CANVAS_W - 1];
    if (edge && s->view != VIEW_FACE) { printf("%s: something is cut off at the edge\n", what); failures++; }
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
    face_set(FACE_COUNT);
    EXPECT(face_get() < FACE_COUNT && face_from_name("nope") == -1 && face_from_name("") == -1);
    // Its own warmth: each step up at its own degree, back only once clearly cooler.
    heat_t heat = HEAT_FINE;
    static const struct { float c; heat_t want; } HEAT[] = {{60, 0}, {71.9f, 0}, {72, 1}, {68, 1}, {66, 0}, {83, 2}, {77, 2}, {75, 1}, {95, 3}, {87, 3}, {85, 2}, {40, 0}, {99, 3}};
    for (size_t i = 0; i < sizeof HEAT / sizeof *HEAT; i++) EXPECT((heat = heat_next(heat, HEAT[i].c)) == HEAT[i].want);
    // A slide begins on the one page and ends on the other, shows both side by side between, and never goes back on its way.
    static uint16_t a[PIXELS], b[PIXELS];
    for (int i = 0; i < PIXELS; i++) { a[i] = (uint16_t)(1000 + i % CANVAS_W); b[i] = (uint16_t)(2000 + i % CANVAS_W); }
    memset(arena, 0xA5, sizeof arena);
    for (int back = 0; back < 2; back++) {
        screen_slide(px, a, b, 0.f, back); EXPECT(!memcmp(px, a, sizeof a));
        screen_slide(px, a, b, 1.f, back); EXPECT(!memcmp(px, b, sizeof b));
        screen_slide(px, a, b, .25f, back);
        EXPECT(px[0] == (back ? 2180 : 1060) && px[CANVAS_W - 1] == (back ? 1179 : 2059) && px[back ? 60 : 179] == (back ? 1000 : 1239));
    }
    for (int i = 0; i < 64; i++) EXPECT(arena[i] == 0xA5A5 && arena[64 + PIXELS + i] == 0xA5A5);
    EXPECT(screen_slide_part(0) == 0.f && screen_slide_part(5000) == 1.f);
    for (int ms = 0; ms < 400; ms++) EXPECT(screen_slide_part(ms) <= screen_slide_part(ms + 1));
    // What the computer sends: read whole, cut to size, and refused when it is not that.
    info_t i = {0};
    EXPECT(!screen_info(&i, "", 0) && !screen_info(&i, "{", 0) && !screen_info(&i, "{\"now\":\"x\"}", 0) && !i.known);
    EXPECT(screen_info(&i, INFO, 7) && i.at_ms == 7 && i.next_count == 3 && i.ai[1].percent == 86 && i.music.playing && !i.timer.there);
    EXPECT(screen_info(&i, "{\"now\":1,\"next\":[1,2,3,4,5],\"ai\":[{\"percent\":900}],\"music\":3,\"timer\":{\"label\":7}}", 0) && i.next_count == 3 && i.ai[0].percent == 100 && !i.music.there && i.timer.there);
    EXPECT(screen_info(&i, "{\"now\":1,\"next\":[{\"when\":\"aaaaaaaaaaaaaaaaaaaaaa\xC3\xA9\"}]}", 0) && strlen(i.next[0].when) == 22);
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
static int bench(void) {
    screen_t s = fresh();
    settle(FACE_IDLE);
    for (int v = 0; v < 3; v++) {
        s.view = v == 1 ? VIEW_PAGES : v ? VIEW_ANSWER : VIEW_FACE;
        double from = seconds();
        for (int n = 0; n < 500; n++) { face_step(33); screen_draw(px, &s, n * 33, n * .033f); }
        printf("%s %.3f ms\n", v == 1 ? "home" : v ? "answer" : "face", (seconds() - from) * 2.);
    }
    return 0;
}

/** The frames of a slide from Home to the next page, 30 a second: to look at as a film. */
static int slide(const char *dir) {
    static uint16_t from[PIXELS], to[PIXELS];
    screen_t s = fresh();
    settle(FACE_IDLE);
    s.view = VIEW_PAGES;
    draw_backdrop(from, false); screen_draw(from, &s, 1000, 1.f);
    s.page = PAGE_COMPUTER;
    draw_backdrop(to, true); screen_draw(to, &s, 1000, 1.f);
    for (int ms = 0; ms <= 400; ms += 33) {
        char name[16];
        float part = screen_slide_part(ms);
        screen_slide(px, from, to, part, false);
        screen_dots(px, &s, PAGE_HOME, part, false);
        snprintf(name, sizeof name, "%d ms", ms);
        save(dir, name);
    }
    return 0;
}

/** The frames of one line of a song giving way to the next, 30 a second: to look at as a film. */
static int glide(const char *dir) {
    screen_t s = fresh();
    s.view = VIEW_PAGES; s.page = PAGE_MUSIC;
    screen_lyric(&s.lyric, LYRIC, 0);
    screen_lyric(&s.lyric, "{\"lines\":[\"We count the hours as they pass\",\"And every light turns into gold\",\"Stay until the night is old\",\"Stay with me\",\"Oh, "
                           "stay\"],\"at\":2}", 0);
    for (int ms = 0; ms <= 400; ms += 33) {
        char name[16];
        draw(&s, ms, 0.f);
        snprintf(name, sizeof name, "%d ms", ms);
        save(dir, name);
    }
    return 0;
}

int main(int argc, char **argv) {
    if (argc == 3 && !strcmp(argv[1], "glide")) return glide(argv[2]);
    if (argc == 3 && !strcmp(argv[1], "slide")) return slide(argv[2]);
    if (argc == 3 && !strcmp(argv[1], "sheet")) return sheet(argv[2]);
    if (argc == 2 && !strcmp(argv[1], "test")) return test();
    if (argc == 2 && !strcmp(argv[1], "bench")) return bench();
    return 2;
}
