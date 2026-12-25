// The display: an ST7789, 240 x 240, drawn into a frame buffer and sent whole. Pins are in board.h.
#pragma once
#include <stdint.h>

void gfx_init(int turn);
/** Turns the picture: 0 to 3 quarters clockwise. Not while a frame is sent; the next one is drawn that way. */
void gfx_turn(int turn);
void gfx_backlight(int percent);
/** Turns the screen and its light off for a deep sleep. */
void gfx_off(void);
/** The frame buffer, 240 x 240 RGB565 in the CPU's byte order. Draw every pixel of a frame: after gfx_flush it holds nothing of use. */
uint16_t *gfx_canvas(void);
/** Sends the frame to the screen and waits until it is there. */
void gfx_flush(void);
