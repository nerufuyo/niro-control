// Runs the screen's own task (main/ui.c, as the board has it) on the PC, with a made-up clock and a display that is an array.
//   ui_test shows           what the display shows is what it should show, on every page and with all that comes over them
//   ui_test presses         a turn can be cut short at any time and goes on from there, and all comes to rest
//   ui_test lasts           two thousand pages: nothing is allocated or kept, and nothing gets slower
//   ui_test rests           left alone it draws next to nothing
//   ui_test film OUT_DIR    a tour of how it moves, 50 frames a second as OUT_DIR/<n>.ppm; it prints which scene begins with which frame
// Built with -DNIRO_CLOCK and malloc, calloc, realloc and free wrapped: see README.md.
#include <stdio.h>
#include <string.h>

#include "../../main/ui.c"

// ---- The board --------------------------------------------------------------------------------------------------------------------
#define PIXELS (CANVAS_W * CANVAS_H)
static uint16_t canvas[PIXELS], display[PIXELS];
static int64_t clock_us = 1000000;
static int sent, sent_rows;          // since the last round
static float chip = 46.f;
static uint32_t seed = 1;
static int blocks, asked;            // how much is allocated now, and how often that was asked for

int64_t esp_timer_get_time(void) { return clock_us; }
uint32_t esp_random(void) { return seed = seed * 1664525u + 1013904223u, seed >> 8; }
uint16_t *gfx_canvas(void) { return canvas; }
void gfx_flush(int from, int to) {
    if (from < 0 || to > CANVAS_H || from >= to) abort();
    memcpy(display + from * CANVAS_W, canvas + from * CANVAS_W, (size_t)(to - from) * CANVAS_W * 2);
    memset(canvas + from * CANVAS_W, 0xA5, (size_t)(to - from) * CANVAS_W * 2);  // it holds nothing of use any more
    sent++;
    sent_rows += to - from;
}
void gfx_turn(int to) { (void)to; }
void gfx_backlight(int percent) { (void)percent; }
void gfx_off(void) {}
float hw_chip_c(void) { return chip; }

void *__real_malloc(size_t size);
void *__real_calloc(size_t n, size_t size);
void *__real_realloc(void *old, size_t size);
void __real_free(void *block);
void *__wrap_malloc(size_t size) { asked++; blocks++; return __real_malloc(size); }
void *__wrap_calloc(size_t n, size_t size) { asked++; blocks++; return __real_calloc(n, size); }
void *__wrap_realloc(void *old, size_t size) { asked++; blocks += !old; return __real_realloc(old, size); }
void __wrap_free(void *block) { blocks -= !!block; __real_free(block); }

// What a round takes on the board, in microseconds. shortcut: fitted to one reading of firmware 0.7.0 there (19 ms for a whole page) and the
// display's 80 MHz; measure it anew (`hw` on the console) before relying on it.
static int cost(void) { return sent_rows * ((turn.kind ? 30 : 75) + 48) + sent * 150; }

// ---- What is said to it -----------------------------------------------------------------------------------------------------------
static char message[1400];
static const char *info(int64_t local_s, const char *rest) {
    snprintf(message, sizeof message, "{\"t\":\"info\",\"now\":%lld%s}", (long long)local_s, rest);
    return message;
}
#define NEXT ",\"next\":[{\"title\":\"Design review\",\"when\":\"Today 23:30\"},{\"title\":\"Call the workshop about the board\",\"when\":\"Tomorrow 09:00\"}]"
#define AI ",\"ai\":[{\"name\":\"Claude 5 h\",\"percent\":42,\"resets\":7980},{\"name\":\"Claude week\",\"percent\":86,\"resets\":190800},{\"name\":\"Codex 5 h\",\"percent\":12,\"resets\":15000}]"
#define SONG(title, playing, at) ",\"music\":{\"title\":\"" title "\",\"artist\":\"Nightfall Collective\",\"playing\":" playing ",\"position\":" at ",\"length\":213}"
#define TIMER ",\"timer\":{\"label\":\"Deep work\",\"left\":1500,\"running\":true}"
#define EVENING 1798238400            // 22:40:00
#define ELEVEN (EVENING + 19 * 60)    // 22:59:00
static const char *COMPUTER = "{\"rows\":[{\"name\":\"CPU\",\"note\":\"52 °C\",\"percent\":34},{\"name\":\"GPU\",\"note\":\"61 °C\",\"percent\":71},{\"name\":\"RAM\",\"note\":\"17 GB free\","
                              "\"percent\":46},{\"name\":\"Disk\",\"note\":\"1284 GB free\",\"percent\":64}]}";
static const char *BUSY = "{\"rows\":[{\"name\":\"CPU\",\"note\":\"78 °C\",\"percent\":91,\"high\":true},{\"name\":\"GPU\",\"note\":\"63 °C\",\"percent\":28},{\"name\":\"RAM\",\"note\":\"9 GB "
                          "free\",\"percent\":72},{\"name\":\"Disk\",\"note\":\"1284 GB free\",\"percent\":64}]}";
static const char *OWN = "{\"rows\":[{\"name\":\"CPU\",\"percent\":5}],\"own\":{\"title\":\"My shop\",\"text\":\"Packing the orders\",\"detail\":\"158 sent\"}}";
static const char *LYRIC = "{\"lines\":[\"The city hums below the glass\",\"We count the hours as they pass\",\"And every light turns into gold\",\"Stay until the night is "
                           "old\",\"Stay with me\"],\"at\":1}";
static const char *NEXT_LINE = "{\"lines\":[\"We count the hours as they pass\",\"And every light turns into gold\",\"Stay until the night is old\",\"Stay with me\"],\"at\":1}";
static const char *ANSWER = "Besok cerah berawan, 24 sampai 31 °C, dengan hujan ringan menjelang sore. Bawa payung kalau pulang setelah jam lima. Rapat pertama jam sembilan "
                            "pagi, jadi berangkat sekitar jam delapan sudah cukup.";
static told_t told_by(uint32_t id, const char *kind, bool urgent, const char *from, const char *title, const char *body) {
    told_t t = {.id = id, .at_ms = now_ms(), .urgent = urgent};
    snprintf(t.kind, sizeof t.kind, "%s", kind);
    snprintf(t.from, sizeof t.from, "%s", from);
    snprintf(t.title, sizeof t.title, "%s", title);
    snprintf(t.body, sizeof t.body, "%s", body);
    return t;
}

// ---- The test ---------------------------------------------------------------------------------------------------------------------
static int failures, rounds;
#define EXPECT(ok) do { if (!(ok) && failures++ < 20) printf("line %d at %lld ms: %s\n", __LINE__, (long long)now_ms(), #ok); } while (0)

/** How far two colours are from each other, 0 to 255 in the channel that differs most. */
static int apart(uint16_t a, uint16_t b) {
    int r = abs((a >> 11) - (b >> 11)) * 8, g = abs((a >> 5 & 63) - (b >> 5 & 63)) * 4, l = abs((a & 31) - (b & 31)) * 8;
    return r > g ? r > l ? r : l : g > l ? g : l;
}
/** The display holds what a whole frame would be now. The mascot on it may be a quarter of a pixel behind, or more while it waits for its next
 * frame, and with that its faint edge a row further up or down. */
static bool is_true(void) {
    static uint16_t whole[PIXELS];
    words(whole, &screen, ALL, now_ms());
    face_draw(whole, niro.x, niro.ground, niro.scale);
    draw_only(ALL);
    rows_t stands = face_rows(niro.ground, niro.scale);
    for (int i = 0; i < PIXELS; i++) {
        int y = i / CANVAS_W;
        if (apart(whole[i], display[i]) <= (y >= stands.from && y < stands.to ? sent ? 90 : 255 : y == stands.from - 1 || y == stands.to ? 16 : 0)) continue;
        if (failures < 20)
            printf("row %d, column %d of view %d, page %d (turn %d, the mascot on %d to %d): it shows %04x, and should %04x\n", y, i % CANVAS_W, screen.view, screen.page, turn.kind,
                   stands.from, stands.to, display[i], whole[i]);
        return false;
    }
    return true;
}

/** One round of the task, and the time that it takes on the board. */
static int go_round(void) {
    sent = sent_rows = 0;
    int before_asked = asked, wait = frame();
    EXPECT(asked == before_asked);  // nothing is allocated while it draws
    rounds++;
    int busy = cost();
    clock_us += busy + wait * 1000;
    return busy;
}
static void run_for(int ms) {
    for (int64_t end = clock_us + ms * 1000LL; clock_us < end;) go_round();
}
/** Nothing has moved by itself for a tenth of a second: what the display shows holds until the next message, or the next minute. */
static bool is_still(void) {
    static int64_t moved_at;
    screen_t s = screen;
    rows_t bands[3];
    if (turn.kind || leap.at || changed || screen_live(&s, now_ms(), screen_flow(&s, 1), bands)) moved_at = clock_us;
    return clock_us - moved_at > 100000;
}
/** The same, and what is on the display is looked at on the way, whenever something was drawn and while nothing is. */
static void watch_for(int ms) {
    for (int64_t end = clock_us + ms * 1000LL; clock_us < end;) {
        sent = sent_rows = 0;
        int wait = frame();
        if (sent || is_still()) EXPECT(is_true());
        rounds++;
        clock_us += cost() + wait * 1000;
    }
}

static told_t a_report(void) { return told_by(1, "agent", false, "Claude · niro-control", "Update over Wi-Fi", "The new firmware runs on the board."); }
static told_t a_question(void) { return told_by(2, "agent", true, "ChatGPT · website", "Fix the checkout page", "May I run npm install?"); }

static void begin(void) {
    ui_start("Niro Device 9D34", "0.0.0 test");
    ui_mood(FACE_HAPPY, "Connected");
    watch_for(1500);
    ui_info(info(EVENING, NEXT AI));
    ui_computer(COMPUTER);
    ui_mood(FACE_IDLE, NULL);
    watch_for(1500);
    EXPECT(screen.view == VIEW_PAGES && screen.page == PAGE_HOME && !turn.kind && !leap.at);
}

/** What the display shows is what it should show, on every page and with all that comes over them. */
static void test_shows(void) {
    // Two turns of the clock at home: it looks up at the first and knocks in the second. Then every page with what moves on it.
    watch_for(57700);
    EXPECT(!at_clock);
    watch_for(59500);
    EXPECT(at_clock);
    watch_for(4000);
    EXPECT(!at_clock && niro.x != CLOCK_LAST_X);
    for (int p = 0; p < PAGE_COUNT; p++) {
        ui_next_page();
        watch_for(1200);
        EXPECT(!turn.kind && !leap.at && niro.x == screen_spot(&screen).x);
        ui_computer(p % 2 ? COMPUTER : BUSY);
        ui_info(info(EVENING + 70 + p, NEXT AI SONG("Glass Hours", "true", "79")));
        watch_for(900);
        ui_info(info(EVENING + 71 + p, NEXT AI SONG("Low Tide", "false", "3") TIMER));
        watch_for(900);
        ui_info(info(EVENING + 72 + p, NEXT));
        watch_for(600);
    }
    // What only time changes: how long until a limit starts over, and how long ago a session said something.
    told_t done = a_report(), asks = a_question();
    ui_told(&done);
    ui_info(info(EVENING + 90, NEXT AI));
    ui_idle(120, 40, 0);
    while (screen.page != PAGE_AI) ui_next_page(), watch_for(600);
    watch_for(61000);
    while (screen.page != PAGE_SESSIONS) ui_next_page(), watch_for(600);
    watch_for(61000);
    ui_idle(120, 40, 1);
    watch_for(1500);
    EXPECT(screen.page == PAGE_HOME);  // it comes back by itself
    ui_idle(120, 40, 30);

    // What comes over the pages and goes again, the words of a song, and a code.
    ui_told(&asks);
    ui_mood(FACE_ALERT, "An AI needs you");
    watch_for(1400);
    ui_notification(&asks);
    watch_for(1000);
    ui_mood(FACE_IDLE, NULL);
    watch_for(1000);
    ui_lyric(LYRIC);
    watch_for(1200);
    EXPECT(screen.page == PAGE_MUSIC && !turn.kind);
    ui_lyric(NEXT_LINE);
    watch_for(900);
    ui_lyric("{\"lines\":[]}");
    watch_for(900);
    ui_mood(FACE_LISTENING, NULL);
    for (int i = 0; i < 20; i++) ui_level(i % 7 / 7.f), watch_for(60);
    ui_mood(FACE_THINKING, "Thinking");
    watch_for(900);
    int pages = ui_answer(ANSWER);
    watch_for(700);
    for (int p = 1; p <= pages; p++) ui_answer_page(p % pages), watch_for(600);
    static const uint8_t DIGITS[4][6] = {{0}, {1}, {0}, {9}};
    for (int i = 0; i < 4; i++) ui_code_entry(DIGITS[i], 0), watch_for(i * 130);
    for (int i = 1; i < 6; i++) ui_code_entry(DIGITS[3], i), watch_for(200);
    for (int i = 0; i <= 100; i += 4) ui_update(i), watch_for(60);
    ui_mood(FACE_SAD, "Your PC is away");
    watch_for(1500);
}

/** Anybody may press at any time: it goes on from what the display shows, and comes to rest soon after the last press. */
static void test_presses(void) {
    told_t done = a_report(), asks = a_question();
    ui_told(&done);
    ui_told(&asks);
    for (int n = 0; n < 300; n++) {
        uint32_t what = esp_random() % 12;
        ui_press();
        if (what < 7) ui_next_page();
        else if (what == 7) ui_older();
        else if (what == 8) ui_answer(ANSWER);
        else if (what == 9) ui_notification(&done);
        else if (what == 10) ui_mood((face_mood_t)(esp_random() % FACE_COUNT), "Well");
        else ui_mood(FACE_IDLE, NULL);
        watch_for((int)(esp_random() % 400));
    }
    ui_mood(FACE_IDLE, NULL);
    static uint16_t shown[PIXELS];
    for (int n = 0; n < 200; n++) {
        ui_next_page();
        run_for(30 + (int)(esp_random() % 300));
        if (!turn.kind) continue;
        // In the middle of a turn: the next one begins with the very picture at which that one is cut short.
        words(shown, &before, ALL, now_ms());
        ui_next_page();
        int64_t at = clock_us;
        frame();
        clock_us = at;
        EXPECT(turn_at == now_ms() && !memcmp(slide[0], shown, sizeof shown));
    }
    run_for(900);
    EXPECT(!turn.kind && !leap.at);

    // Pressing is felt at once: in the next round, or the one after it when something has only just been drawn.
    for (int n = 0; n < 50; n++) {
        run_for(100 + n * 7);
        ui_press();
        int64_t at = clock_us;
        go_round();
        int felt = sent;
        if (!felt) go_round(), felt = sent;
        EXPECT(felt && clock_us - at < 45000);
    }
}

/** Two thousand pages with all that is sent meanwhile: nothing is kept, and the last ones cost what the first ones did. */
static void test_lasts(void) {
    ui_computer(OWN);
    ui_computer(COMPUTER);
    int held = blocks;
    int64_t spent[2] = {0};
    for (int n = 0; n < 2000; n++) {
        ui_next_page();
        ui_info(info(EVENING + n, n % 3 ? NEXT AI SONG("Glass Hours", "true", "79") : AI TIMER));
        ui_computer(n % 2 ? COMPUTER : BUSY);
        for (int64_t end = clock_us + 700000; clock_us < end;) {
            int busy = go_round();
            if (n < 400) spent[0] += busy;
            if (n >= 1600) spent[1] += busy;
        }
    }
    EXPECT(blocks == held);
    EXPECT(spent[1] < spent[0] * 105 / 100);
    printf("a page change: %lld ms of work, and %lld ms after 1600 of them (estimated for the board)\n", (long long)(spent[0] / 400000), (long long)(spent[1] / 400000));
}

/** At home, left alone: next to nothing is drawn. */
static void test_rests(void) {
    ui_info(info(EVENING + 7, NEXT));
    while (screen.page != PAGE_HOME) ui_next_page(), run_for(700);
    run_for(3000);
    int64_t busy = 0, from = clock_us, most = 0;
    int still = 0, all_rounds = rounds;
    while (clock_us < from + 600 * 1000000LL) {
        int b = go_round();
        busy += b;
        still += !sent;
        if (b > most) most = b;
    }
    all_rounds = rounds - all_rounds;
    EXPECT(busy * 5 < clock_us - from);
    EXPECT(most < 33000);  // never under 30 frames a second
    EXPECT(still * 10 > all_rounds * 6);
    printf("ten minutes at home: drawing %.1f%% of the time, %d%% of the rounds draw nothing, the longest frame %.1f ms (estimated for the board)\n", busy * 100. / (clock_us - from), still * 100 / all_rounds, most / 1000.);
}

// ---- The film ---------------------------------------------------------------------------------------------------------------------
static const char *film_dir;
static int film_at;
static int64_t film_us;
static void shoot(void) {
    char path[512];
    snprintf(path, sizeof path, "%s/%05d.ppm", film_dir, film_at++);
    FILE *f = fopen(path, "wb");
    if (!f) exit(1);
    fprintf(f, "P6 240 240 255\n");
    for (int i = 0; i < PIXELS; i++) {
        uint16_t p = display[i];
        uint8_t c[3] = {(uint8_t)((p >> 11) * 255 / 31), (uint8_t)((p >> 5 & 63) * 255 / 63), (uint8_t)((p & 31) * 255 / 31)};
        fwrite(c, 1, 3, f);
    }
    fclose(f);
}
/** What the display shows for so long, at the pace of the board. */
static void film_for(int ms) {
    for (int64_t end = clock_us + ms * 1000LL; clock_us < end;) {
        static uint16_t was[PIXELS], is[PIXELS];
        memcpy(was, display, sizeof was);
        int64_t from = clock_us;
        sent = sent_rows = 0;
        int wait = frame();
        // The picture is there only once it has been drawn and sent.
        clock_us = from + cost();
        memcpy(is, display, sizeof is);
        memcpy(display, was, sizeof was);
        for (; film_us < clock_us; film_us += 20000) shoot();
        memcpy(display, is, sizeof is);
        clock_us += wait * 1000;
    }
}
static void scene(const char *what) { printf("%05d %s\n", film_at, what); }
static void tap(void) {
    ui_press();
    film_for(90);  // as long as a finger is down
    ui_next_page();
}
static int film(const char *dir) {
    film_dir = dir;
    film_us = clock_us;
    seed = 11;
    ui_start("Niro Device 9D34", "0.8.0 film");
    told_t older = told_by(1, "agent", false, "DeepSeek · docs", "Tidy the docs", "All 14 links work now."), done = told_by(2, "agent", false, "Claude · niro-control", "New screens", "Every page is redrawn, and the tests pass."),
           asks = told_by(3, "agent", true, "ChatGPT · website", "Fix the checkout page", "May I run npm install?");
    ui_told(&older);
    ui_told(&done);
    ui_computer(COMPUTER);
    ui_status(-44, 255, false, true);
    scene("It starts");
    ui_mood(FACE_SEARCHING, "Joining Wi-Fi"); film_for(1500);
    ui_mood(FACE_HAPPY, "Connected"); film_for(1900);
    ui_info(info(ELEVEN + 54, NEXT AI SONG("Glass Hours", "true", "79")));
    ui_mood(FACE_IDLE, NULL); film_for(2600);
    scene("A new hour"); film_for(6400);
    scene("The next page");
    tap(); film_for(1300);
    ui_computer(BUSY); film_for(1300);
    tap(); film_for(1300);
    scene("Pressed twice, quickly");
    tap(); film_for(200);
    tap(); film_for(1700);
    scene("Music");
    tap(); film_for(2600);
    ui_info(info(ELEVEN + 78, NEXT AI SONG("Low Tide", "true", "2"))); film_for(1900);
    ui_info(info(ELEVEN + 80, NEXT AI SONG("Low Tide", "false", "4"))); film_for(1300);
    tap(); film_for(900);
    tap(); film_for(1100);
    scene("A timer");
    ui_info(info(ELEVEN + 84, NEXT AI TIMER)); film_for(2300);
    scene("An AI asks something");
    ui_told(&asks);
    ui_mood(FACE_ALERT, "An AI needs you"); film_for(1400);
    ui_notification(&asks); film_for(2300);
    ui_press(); film_for(90);
    ui_mood(FACE_IDLE, NULL); film_for(1500);
    scene("Talking to it");
    ui_press(); film_for(300);
    ui_mood(FACE_LISTENING, NULL);
    for (int i = 0; i < 40; i++) ui_level(.15f + .8f * fabsf(sinf(i * .5f) * sinf(i * .17f + .4f))), film_for(45);
    ui_mood(FACE_THINKING, "Thinking"); film_for(1500);
    ui_answer(ANSWER); film_for(2000);
    ui_press(); film_for(90);
    ui_answer_page(1); film_for(1500);
    ui_mood(FACE_IDLE, NULL); film_for(1300);
    scene("The PC goes, and comes back");
    ui_mood(FACE_SAD, "Your PC is away"); film_for(2100);
    ui_mood(FACE_HAPPY, "Connected"); film_for(1500);
    ui_mood(FACE_IDLE, NULL); film_for(1500);
    scene("Left alone");
    for (int act = ACT_YAWN; act < ACT_COUNT; act++) {
        if (act == ACT_WINK_LEFT || act == ACT_LOOK || act == ACT_SWAY) continue;
        film_for((int)(face_act((face_act_t)act) * 1000.f) + 300);
    }
    printf("%d frames\n", film_at);
    return 0;
}

int main(int argc, char **argv) {
    if (argc == 3 && !strcmp(argv[1], "film")) return film(argv[2]);
    static const struct { const char *name; void (*run)(void); } TESTS[] = {{"shows", test_shows}, {"presses", test_presses}, {"lasts", test_lasts}, {"rests", test_rests}};
    bool known = false;
    for (int i = 0; i < 4; i++) {
        if (argc < 2 || strcmp(argv[1], TESTS[i].name)) continue;
        known = true;
        begin();
        TESTS[i].run();
        printf("%s, %d rounds: %s\n", TESTS[i].name, rounds, failures ? "FAILED" : "ok");
    }
    return !known ? 2 : failures ? 1 : 0;
}
