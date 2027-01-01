// The screen on the board: keeps what is to be shown (screen.h) and the task that draws it. All calls may come from any task.
#pragma once
#include <stdbool.h>
#include <stdint.h>

#include "face.h"
#include "screen.h"

void ui_start(const char *name, const char *firmware);
/** The mascot in a mood with a few words under it (NULL for none). Calm and without words, it gives way to the pages once the computer has
 * said what to put on them. */
void ui_mood(face_mood_t mood, const char *caption);
/** An update that arrives, 0 to 100. */
void ui_update(int percent);
/** Something happened: a sleepy mascot wakes, and the screen is bright again. */
void ui_poke(void);
/** A button goes down: the mascot feels it at once, before it is known what the press means. */
void ui_press(void);
/** Entering the code: six digits and which one the cursor is on. */
void ui_code_entry(const uint8_t digits[6], int cursor);
void ui_notification(const told_t *note);
/** What an AI's session reports, for the page of them: in place of what the same one said before. */
void ui_told(const told_t *report);
/** The session before the one shown; false when that page is not on or has no other. */
bool ui_older(void);
/** The assistant's answer, its first page; returns how many it has. */
int ui_answer(const char *text);
void ui_answer_page(int page);
/** What the computer sends for the pages (an `info` message). */
void ui_info(const char *json);
/** How the computer is doing, and the user's own line (a `computer` message). */
void ui_computer(const char *json);
/** The words being sung (a `lyric` message): they take home's place for as long as they last. */
void ui_lyric(const char *json);
/** The next page, when the pages are shown; home comes back by itself after a while. */
void ui_next_page(void);
/** How the device is doing. `battery` is 255 with none fitted. */
void ui_status(int rssi, uint8_t battery, bool charging, bool wake);
/** How bright the user wants the screen, 0 to 100. It dims by itself when nothing happens, and when the chip runs warm. */
void ui_brightness(int percent);
/** When nothing happens: after `after_s` seconds `percent` of the brightness is left, and after `home_s` a page gives way to home. 0 seconds is never. */
void ui_idle(int after_s, int percent, int home_s);
/** Turns the picture, 0 to 3 quarters clockwise. */
void ui_turn(int turn);
/** How warm the chip runs, and what is done about it (heat.h). */
heat_t ui_heat(void);
/** How loud the microphone hears the room, 0..1. */
void ui_level(float level);
/** The longest that a frame of the last second took to draw, in milliseconds, and how many there were: none while nothing moves. */
void ui_speed(int *draw_ms, int *fps);
