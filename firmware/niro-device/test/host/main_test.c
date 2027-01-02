// Runs the board's main loop (main/main.c, with the screen of main/ui.c) on the PC: what every button does, and what the computer's messages do
// to what is on the screen. The buttons, the clock and the connection are made up: each time the loop asks for a message, `script` goes one on.
// See README.md for how it is built.
#include <assert.h>
#include <fcntl.h>

// One after the other in one file, so that the test sees what is on the screen; the names that both have for themselves are set apart.
#define now_ms ui_now_ms
#define words ui_words
#define TAG ui_TAG
#include "../../main/ui.c"
#undef now_ms
#undef words
#undef TAG
#undef vTaskDelay
#define vTaskDelay(ms) (clock_ms += (ms))
static int64_t clock_ms = 1000;
#include "../../main/main.c"

// ---- The board --------------------------------------------------------------------------------------------------------------------
static button_event_t pressed_now[16];
static int first, count;                     // of the presses that wait
static int64_t up_until;                     // VOL+ is held until then
static int to_computer, questions, answered; // presses sent on, questions begun and ended
static char typed[7];                        // the code that was tried

static void press(button_id_t id, press_kind_t kind) { pressed_now[count++ % 16] = (button_event_t){id, kind}; }
int xQueueReceive(QueueHandle_t queue, void *out, int wait) {
    if (first == count) return clock_ms += wait, 0;
    memcpy(out, &pressed_now[first++ % 16], sizeof(button_event_t));
    return pdTRUE;
}
void xQueueReset(QueueHandle_t queue) {}
int64_t esp_timer_get_time(void) { return clock_ms * 1000; }
uint32_t esp_random(void) { static uint32_t seed = 1; return seed = seed * 1664525u + 1013904223u; }
int gpio_get_level(int pin) { return !(pin == PIN_BTN_UP && clock_ms < up_until); }
int net_rssi(void) { return -54; }
uint8_t battery_percent(void) { return 255; }
bool battery_charging(void) { return false; }
float hw_chip_c(void) { return 46.f; }
bool net_find_daemon(const char *want_id, bool need_pair, daemon_t *out) { return true; }
int net_connect(const daemon_t *daemon) { return open("/dev/null", O_RDONLY); }
pair_result_t pair_with_daemon(int fd, const char *code, const char *id, const char *name, uint8_t daemon_id[16], uint8_t key[32]) { return strcpy(typed, code), PAIR_DENIED; }
void store_set_pairing(const uint8_t daemon_id[16], const uint8_t key[32]) {}
void store_clear_pairing(void) {}
int store_get_turn(void) { return 0; }
void store_set_turn(int to) {}
void esp_restart(void) { abort(); }
esp_err_t esp_ota_mark_app_valid_cancel_rollback(void) { return ESP_OK; }
uint16_t *gfx_canvas(void) { abort(); }
void gfx_flush(int from, int to) {}
void gfx_turn(int to) {}
void gfx_backlight(int percent) {}
void gfx_off(void) {}
int mic_init(void) { return 0; }
int mic_start(void) { return 0; }
void mic_stop(void) {}
int mic_read(int16_t *out, size_t samples, int timeout_ms) { return clock_ms += 20, memset(out, 0, samples * sizeof *out), (int)samples; }
int spk_init(void) { return 0; }
void spk_set_volume(int percent) {}
void spk_play(const int16_t *pcm, size_t n) {}
void spk_stop(void) {}
int update_receive(link_t *link, const char *json, void (*shown)(int)) { abort(); }
void niro_hex_encode(const uint8_t *bytes, size_t len, char *out) { *out = 0; }
int link_open(link_t *link, int fd, const uint8_t key[32], const char *id) { return 0; }
int link_send_audio(link_t *link, const uint8_t *pcm, size_t len) { return 0; }
int link_send(link_t *link, const char *json) {
    to_computer += !!strstr(json, "\"t\":\"button\"");
    questions += !!strstr(json, "listen.start");
    answered += !!strstr(json, "listen.stop");
    return 0;
}

// ---- What happens, step by step -----------------------------------------------------------------------------------------------------
#define ANSWER(words) "{\"t\":\"answer\",\"text\":\"" words "\"}"
#define FACE(name) "{\"t\":\"face\",\"name\":\"" name "\"}"
#define MEETING "{\"t\":\"notify\",\"kind\":\"meeting\",\"title\":\"Design review\"}"
static bool on(page_t page) { return screen.view == VIEW_PAGES && screen.page == page; }
static bool feels(face_mood_t mood) { return screen.view == VIEW_FACE && face_get() == mood; }

/** What must be true by now, then what is pressed, and what the computer says. */
static const char *script(void) {
    static int step;
    switch (step++) {
    // VOL+ goes through the pages, and round.
    case 0: clock_ms += 5000; return "{\"t\":\"info\",\"now\":1000}";
    case 1: assert(on(PAGE_HOME)); press(BTN_UP, PRESS_SHORT); return "";
    case 2: assert(on(PAGE_COMPUTER)); press(BTN_UP, PRESS_SHORT); return "";
    // VOL- on the AI sessions shows the one before, and round.
    case 3: assert(on(PAGE_SESSIONS)); return "{\"t\":\"notify\",\"kind\":\"agent\",\"ago\":5,\"id\":1,\"title\":\"First\"}";
    case 4: return "{\"t\":\"notify\",\"kind\":\"agent\",\"ago\":2,\"id\":2,\"title\":\"Second\"}";
    case 5: press(BTN_DOWN, PRESS_SHORT); return "";
    case 6: assert(on(PAGE_SESSIONS) && screen.told_count == 2 && screen.told_at == 1); press(BTN_DOWN, PRESS_SHORT); return "";
    case 7: assert(screen.told_at == 0); press(BTN_UP, PRESS_SHORT); return "";
    case 8: assert(on(PAGE_TODAY)); press(BTN_UP, PRESS_SHORT); return "";
    case 9: assert(on(PAGE_AI) && !to_computer); press(BTN_UP, PRESS_SHORT); return "";
    // Everywhere else BOOT and VOL- are the computer's: play, next.
    case 10: assert(on(PAGE_MUSIC)); press(BTN_BOOT, PRESS_SHORT); press(BTN_DOWN, PRESS_LONG); press(BTN_UP, PRESS_SHORT); return "";
    case 11: assert(on(PAGE_DEVICE) && to_computer == 2); press(BTN_UP, PRESS_SHORT); return "";
    // With a line of the user's own there is one page more.
    case 12: assert(on(PAGE_HOME)); press(BTN_UP, PRESS_SHORT); press(BTN_UP, PRESS_SHORT); return "{\"t\":\"computer\",\"rows\":[],\"own\":{\"text\":\"Hello\"}}";
    // An answer of two pages: VOL- turns them, and BOOT closes it.
    case 13: assert(on(PAGE_OWN)); return ANSWER("One two three four five six seven eight nine ten. Here are the next two sentences for the rest of the answer. It can be turned "
                                                 "using the volume button. This last part should be on a second page of the display.");
    case 14: assert(screen.view == VIEW_ANSWER && !screen.answer_page && screen_answer_pages(screen.answer) == 2); press(BTN_DOWN, PRESS_SHORT); return "";
    case 15: assert(screen.answer_page == 1); press(BTN_DOWN, PRESS_SHORT); return "";
    case 16: assert(screen.view == VIEW_ANSWER && !screen.answer_page); press(BTN_BOOT, PRESS_SHORT); return "";
    // A notification: pressed while the mascot still greets, its words come at once and stay until the next press.
    case 17: assert(screen.view == VIEW_PAGES); press(BTN_BOOT, PRESS_SHORT); return MEETING;
    case 18: assert(screen.view == VIEW_NOTE && first == count); press(BTN_BOOT, PRESS_SHORT); return "";
    // A slow tap on VOL+ is no question; held, it is one.
    case 19: assert(screen.view == VIEW_PAGES && to_computer == 2); up_until = clock_ms + 400; return "";
    case 20: if (clock_ms < up_until + 100) step--; return "";
    case 21: assert(!questions && screen.view == VIEW_PAGES); up_until = clock_ms + 1000; return "";
    case 22: if (clock_ms < up_until) step--; return "";
    case 23: assert(questions == 1 && answered == 1 && feels(FACE_THINKING)); return FACE("speaking");
    case 24: assert(feels(FACE_SPEAKING)); return ANSWER("It is ten.");
    // The mood that follows an answer leaves it on the screen; "Momo Niro" does not, be it alone or with a question.
    case 25: return FACE("happy");
    case 26: return FACE("curious");
    case 27: return FACE("idle");
    case 28: assert(screen.view == VIEW_ANSWER && !strcmp(screen.answer, "It is ten.")); return FACE("listening");
    case 29: assert(feels(FACE_LISTENING)); return FACE("idle");
    case 30: assert(screen.view == VIEW_PAGES); return ANSWER("It is eleven.");
    case 31: assert(screen.view == VIEW_ANSWER); return FACE("thinking");
    case 32: assert(feels(FACE_THINKING)); return ANSWER("It is twelve.");
    case 33: assert(screen.view == VIEW_ANSWER); press(BTN_BOOT, PRESS_SHORT); return "";
    // A notification that came in between is read first, unless it is called by its name.
    case 34: return MEETING;
    case 35: assert(screen.view == VIEW_NOTE); return FACE("thinking");
    case 36: assert(screen.view == VIEW_NOTE); return FACE("listening");
    case 37: assert(feels(FACE_LISTENING)); return FACE("idle");
    case 38: assert(screen.view == VIEW_PAGES && first == count); return "{\"t\":\"bye\"}";
    }
    abort();
}
int link_recv(link_t *link, char *buf, size_t cap, size_t *len, int timeout_ms) {
    clock_ms += timeout_ms;
    *len = (size_t)snprintf(buf, cap, "%s", script());
    return *len ? 1 : 0;
}

int main(void) {
    ui_start("Niro Device", "test");
    // Six digits: up, down past nought, on, and the sixth BOOT tries them. A long BOOT gives up.
    press(BTN_BOOT, PRESS_SHORT);
    press(BTN_DOWN, PRESS_SHORT); press(BTN_BOOT, PRESS_SHORT);
    press(BTN_UP, PRESS_SHORT); press(BTN_BOOT, PRESS_SHORT);
    for (int i = 0; i < 4; i++) press(BTN_BOOT, PRESS_SHORT);
    unpaired();
    assert(!strcmp(typed, "910000"));
    typed[0] = 0;
    press(BTN_BOOT, PRESS_SHORT); press(BTN_BOOT, PRESS_LONG);
    unpaired();
    assert(!typed[0] && first == count);

    uint8_t daemon_id[16] = {0}, key[32] = {0};
    serve(daemon_id, key);
    assert(feels(FACE_SAD));  // the computer said goodbye
    puts("buttons and messages: ok");
}
