// What the device shows: one screen at a time, each about one thing, on black with nothing behind it. Pure drawing from a plain
// description (screen_t), so it runs on the PC too (test/host/screen_preview.c). ui.c keeps the description on the board, moves the
// mascot about (screen_spot says where it belongs) and decides when a frame is due.
#pragma once
#include <stdbool.h>
#include <stdint.h>

#include "draw.h"
#include "face.h"
#include "heat.h"

typedef enum { VIEW_FACE, VIEW_PAGES, VIEW_NOTE, VIEW_ANSWER, VIEW_CODE } view_t;
/** The pages the volume-up button turns through while nothing else is on. */
typedef enum { PAGE_HOME, PAGE_COMPUTER, PAGE_OWN, PAGE_SESSIONS, PAGE_TODAY, PAGE_AI, PAGE_MUSIC, PAGE_DEVICE, PAGE_COUNT } page_t;

/** What the computer last said (an `info` message), read `at_ms`; every time in it counts from then. */
typedef struct {
    bool known;
    int64_t at_ms;
    int64_t local_ms;  // the computer's local time, in milliseconds since 1970 as if it were UTC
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
    int progress;               // 0..100, how full the face is with its ember; -1 for none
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
    struct { int64_t at_ms; int digit, was, cursor; bool up; } dialled;  // the last press there: `digit` was `was` before it, and where the cursor was
    char name[24], firmware[24];
    int rssi, chip_c;           // dBm (0: no Wi-Fi), degrees
    heat_t heat;
    bool wake;                  // it waits for "Momo Niro"
    uint8_t battery;            // 0..100, or 255 with none fitted
    bool charging;
    struct { float at, v; } flow[4];  // how full the page's bars are drawn (0..1), and how fast that changes
} screen_t;

/** Where the mascot stands: its middle, the ground under it, and its size (face_draw). */
typedef struct { float x, ground, scale; } spot_t;

/** Reads an `info` message into `out`; false when it is not one, and `out` is then as it was. */
bool screen_info(info_t *out, const char *json, int64_t now_ms);
bool screen_computer(computer_t *out, const char *json);
bool screen_lyric(lyric_t *out, const char *json, int64_t now_ms);
/** The page after this one: the user's own has its place only while it says something. */
page_t screen_next(const screen_t *s);
/** The computer's local time now, in milliseconds. */
int64_t screen_clock_ms(const info_t *i, int64_t now_ms);

/** Draws the words and numbers on black. The mascot and the dots are not among them: they go their own way over it. */
void screen_draw(uint16_t *px, const screen_t *s, int64_t now_ms, float t);
/** The dots under the pages, the page's own in its colour. */
void screen_dots(uint16_t *px, const screen_t *s);
/** Where the mascot belongs on this screen, and the colour of its ember there. */
spot_t screen_spot(const screen_t *s);
rgb_t screen_colour(const screen_t *s);
#define CLOCK_LAST_X 196.f  // under the clock's last digit, and so that it stays in the picture when it lands
/** The bands of rows in which something moves by itself now, and how many there are. `flowing` is what screen_flow said. */
int screen_live(const screen_t *s, int64_t now_ms, bool flowing, rows_t out[3]);
/** A number that changes whenever time alone makes the screen say something else. */
int64_t screen_tick(const screen_t *s, int64_t now_ms);
int screen_answer_pages(const char *text);

/** The bars hold a liquid: it flows to a new height, and swashes when the page comes to a stop. `screen_fill` has them as they should be at once. */
void screen_fill(screen_t *s);
void screen_swash(screen_t *s);
/** Moves them on; false when all are still. */
bool screen_flow(screen_t *s, int dt_ms);

// From one picture to the next. Both are whole and drawn once; a frame only copies from them, row by row.
typedef enum { TURN_NONE, TURN_SLIDE, TURN_OPEN, TURN_CLOSE } turn_kind_t;  // opens out of the mascot, closes into it
typedef struct { turn_kind_t kind; rows_t rows; bool back; } turn_t;        // only what differs takes part: `rows`
/** How what was shown gives way to what is to be shown. */
turn_t screen_turn(const screen_t *was, const screen_t *is);
/** The next picture comes in from the right (from the left when going `back`) and pushes the one before out. Every row goes at its own time, in
 * one of SCREEN_WAVES ways, so it moves like cloth in water. After SCREEN_SLIDE_MS it is there. */
#define SCREEN_WAVES 5
#define SCREEN_SLIDE_MS 480
void screen_slide(uint16_t *px, const uint16_t *from, const uint16_t *to, rows_t rows, int ms, int wave, bool back);
/** `in` inside a circle around (x, y), `out` around it, with a rim between them. */
void screen_iris(uint16_t *px, const uint16_t *in, const uint16_t *out, float x, float y, float radius, rgb_t rim);
/** Where something is that set out from 0 to 1 `ms` milliseconds ago: quick, a little too far, and back. */
float screen_settle(float ms);
