// What the device shows: one screen at a time, each about one thing. Pure drawing from a plain description (screen_t), so it runs
// on the PC too (test/host/screen_preview.c). ui.c keeps the description on the board and decides when a frame is due.
#pragma once
#include <stdbool.h>
#include <stdint.h>

#include "face.h"
#include "heat.h"

typedef enum { VIEW_FACE, VIEW_PAGES, VIEW_NOTE, VIEW_ANSWER, VIEW_CODE } view_t;
/** The pages the volume-up button turns through while nothing else is on. */
typedef enum { PAGE_HOME, PAGE_COMPUTER, PAGE_OWN, PAGE_SESSIONS, PAGE_TODAY, PAGE_AI, PAGE_MUSIC, PAGE_DEVICE, PAGE_COUNT } page_t;

/** What the computer last said (an `info` message), read `at_ms`; every time in it counts from then. */
typedef struct {
    bool known;
    int64_t at_ms;
    int64_t local_s;  // the computer's local time, in seconds since 1970 as if it were UTC
    struct { char title[52], when[24]; } next[3];
    int next_count;
    struct { char name[40]; int percent; int resets_s; } ai[3];
    int ai_count;
    struct { bool there, playing; char title[52], artist[52]; int position_s, length_s; } music;
    struct { bool there, running; char label[16]; int left_s; } timer;
} info_t;

/** What the computer last said of itself (a `computer` message), in its own words. */
typedef struct {
    struct { char name[16], note[24]; int percent; bool high; } rows[4];
    int count;
    struct { char title[28], text[84], detail[124]; bool high; } own;  // what the user's own program says; no text, no page
} computer_t;

/** The words being sung (a `lyric` message): the line sung now among those around it. No lines: nothing to sing along to. */
#define LYRIC_MAX 6
typedef struct {
    char lines[LYRIC_MAX][124];
    int count, at;
    int64_t at_ms;              // when this line came
    int rise;                   // how many pixels it glides up from, right after the line before it; else 0
} lyric_t;

/** A notification; also what an AI's session said last, for the page of them. */
typedef struct {
    uint32_t id;                // the same for one session, whatever it reports
    int64_t at_ms;              // when it came
    bool urgent;
    char kind[16], from[72], title[164], body[484];
} told_t;
#define TOLD_MAX 3

typedef struct {
    view_t view;
    page_t page;
    char caption[40];           // under the face
    int progress;               // 0..100 above the face; -1 for none
    float level;                // how loud the microphone hears the room, 0..1
    info_t info;
    computer_t computer;
    lyric_t lyric;
    told_t note;
    told_t told[TOLD_MAX];      // the AIs' sessions, newest first
    int told_count, told_at;    // told_at: the one the page shows
    char answer[1100];
    int answer_page;
    uint8_t digits[6];
    int cursor;
    char name[24], firmware[24];
    int rssi, chip_c;           // dBm (0: no Wi-Fi), degrees
    heat_t heat;
    bool wake;                  // it waits for "Momo Niro"
    uint8_t battery;            // 0..100, or 255 with none fitted
    bool charging;
} screen_t;

/** Reads an `info` message into `out`; false when it is not one, and `out` is then as it was. */
bool screen_info(info_t *out, const char *json, int64_t now_ms);
bool screen_computer(computer_t *out, const char *json);
bool screen_lyric(lyric_t *out, const char *json, int64_t now_ms);
/** The page after this one: the user's own has its place only while it says something. */
page_t screen_next(const screen_t *s);
/** Whether the backdrop behind this screen is the soft one (see draw_backdrop). */
bool screen_soft(const screen_t *s);
/** Whether something moves on it, so that it wants every frame. */
bool screen_moves(const screen_t *s);
/** Whether the song's lines are on their way to their new places. */
bool screen_glides(const screen_t *s, int64_t now_ms);
/** Draws over the backdrop. `t` is a time in seconds that only grows. */
void screen_draw(uint16_t *px, const screen_t *s, int64_t now_ms, float t);
int screen_answer_pages(const char *text);
/** The dots under the pages, marking `s`'s page, or a place between `from` and it while one slides to the next (`part` below 1). They stay
 * where they are, so they are not part of screen_draw. */
void screen_dots(uint16_t *px, const screen_t *s, page_t from, float part, bool back);
/** One frame of a slide between two whole pictures, side by side like two virtual desktops: `part` 0 is all `from`, 1 all `to`, which comes in
 * from the right, or from the left when going `back`. */
void screen_slide(uint16_t *px, const uint16_t *from, const uint16_t *to, float part, bool back);
/** How far a slide of `ms` milliseconds has come, 0..1: quick at first, then gently to a stop. */
float screen_slide_part(int ms);
