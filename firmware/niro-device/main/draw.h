// Drawing into a 240 x 240 RGB565 buffer, anti-aliased: every shape is a signed distance field, and the pixels on its edge
// are blended by how much of them it covers. Pure arithmetic: it runs on the PC too (test/host/screen_preview.c).
#pragma once
#include <stdbool.h>
#include <stdint.h>

#define CANVAS_W 240
#define CANVAS_H 240

typedef struct { uint8_t r, g, b; } rgb_t;

static inline uint16_t rgb565(rgb_t c) { return (uint16_t)(((c.r & 0xF8) << 8) | ((c.g & 0xFC) << 3) | (c.b >> 3)); }

/** The day behind everything: a pale sky and Niro's ember sun, sharp behind the mascot and `soft` behind the cards. */
void draw_backdrop(uint16_t *px, bool soft);

/** Moves and scales the shapes drawn from now on (not text, not the backdrop). */
void draw_view(float x, float y, float scale);
/** A rounded rectangle centred at (cx, cy) with half sizes hx, hy, and corner radius r. `alpha` 0..1 */
void draw_round_rect(uint16_t *px, float cx, float cy, float hx, float hy, float r, rgb_t colour, float alpha);
/** A filled circle. */
void draw_circle(uint16_t *px, float cx, float cy, float radius, rgb_t colour, float alpha);
/** A filled ellipse. */
void draw_ellipse(uint16_t *px, float cx, float cy, float rx, float ry, rgb_t colour, float alpha);
/** A stroke along a circular arc bulging down (`sag` > 0, a smile) or up (< 0) over the chord from (x0, y) to (x1, y), `sag`
 * pixels deep in the middle; round ends. A chord with no sag is a line. */
void draw_arc_stroke(uint16_t *px, float x0, float x1, float y, float sag, float thickness, rgb_t colour, float alpha);
/** A thick line with round ends. */
void draw_line(uint16_t *px, float x0, float y0, float x1, float y1, float thickness, rgb_t colour, float alpha);

/** Niro's body: a dome of frosted glass that lets through what is behind it. `lean` moves its top, `warm` reddens it, `dim` thins it. */
typedef struct { float cx, ground, rx, height, lean, warm, dim; } glass_t;
void draw_glass(uint16_t *px, const glass_t *g);

// Inter, in four sizes (tools/make_font.py). Text is UTF-8; what a font lacks is left out.
typedef struct { uint16_t code; uint32_t at; uint8_t w, h; int8_t x, y; uint16_t advance; } glyph_t;  // advance in sixteenths of a pixel
typedef struct { const uint8_t *data; const glyph_t *glyphs; int count, line; } font_t;
extern const font_t FONT_SMALL, FONT_BODY, FONT_TITLE, FONT_CLOCK;
typedef enum { TEXT_LEFT, TEXT_CENTER, TEXT_RIGHT } text_align_t;

int text_width(const font_t *font, const char *text);
/** One line inside `width` pixels from (x, y), its top left; what does not fit ends in an ellipsis. */
void draw_text(uint16_t *px, int x, int y, int width, text_align_t align, const font_t *font, rgb_t colour, float alpha, const char *text);
/** Text broken at spaces into lines of `width`: draws `max` of them after the first `skip`; returns how many there are in all. When more
 * follow, the last ends in an ellipsis (not when a single line is asked for). With `px` NULL it only counts. */
int draw_paragraph(uint16_t *px, int x, int y, int width, int line_height, int skip, int max, text_align_t align, const font_t *font, rgb_t colour,
                   float alpha, const char *text);
