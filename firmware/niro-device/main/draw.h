// Drawing into a 240 x 240 RGB565 buffer, anti-aliased: every shape is a signed distance field, and the pixels on its edge
// are blended by how much of them it covers. Pure arithmetic: it runs on the PC too (test/host/screen_preview.c).
#pragma once
#include <stdbool.h>
#include <stdint.h>

#define CANVAS_W 240
#define CANVAS_H 240

typedef struct { uint8_t r, g, b; } rgb_t;

static inline uint16_t rgb565(rgb_t c) { return (uint16_t)(((c.r & 0xF8) << 8) | ((c.g & 0xFC) << 3) | (c.b >> 3)); }

/** Rows of the picture: from `from` up to `to`, `to` itself not. */
typedef struct { int from, to; } rows_t;
/** From now on only these rows are drawn, by everything below; returns the ones before, to put back. */
rows_t draw_only(rows_t rows);
/** The same, for what may only show in `rows`: those of them that are drawn now. */
rows_t draw_within(rows_t rows);
/** Whether any row between `from` and `to` is drawn now: what takes long to lay out is left out when not. */
bool draw_due(int from, int to);
/** Makes the rows black. Nothing else is ever behind what the screen says. */
void draw_clear(uint16_t *px);

/** A colour between two. */
rgb_t draw_mix(rgb_t a, rgb_t b, float t);

/** Moves and scales the shapes drawn from now on (not text, not waves). */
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

/** A line that runs like water: up and down `high` pixels around `y`, a wave every `length` pixels; round ends. */
void draw_wave(uint16_t *px, float x, float y, float w, float high, float length, float phase, float thickness, rgb_t colour);

/** Niro's body: a dome of frosted glass with a glowing ember in it, as high as `level` (0..1). `lean` moves its top, `dim` (0..1) darkens it; the
 * ember's surface is `tilt` pixels higher at its right side and has waves `ripple` pixels high. */
typedef struct {
    float cx, ground, rx, height, lean, dim;
    rgb_t ember;
    float level, tilt, ripple, phase;
} glass_t;
void draw_glass(uint16_t *px, const glass_t *g);

// Inter (tools/make_font.py): three sizes for text, where a question mark stands for what the font lacks, and two for digits alone.
typedef struct { uint16_t code; uint32_t at; uint8_t w, h; int8_t x, y; uint16_t advance; } glyph_t;  // advance in sixteenths of a pixel
typedef struct { const uint8_t *data; const glyph_t *glyphs; int count, line; } font_t;
extern const font_t FONT_SMALL, FONT_BODY, FONT_TITLE, FONT_NUMBER, FONT_CLOCK;
typedef enum { TEXT_LEFT, TEXT_CENTER, TEXT_RIGHT } text_align_t;

int text_width(const font_t *font, const char *text);
/** One line inside `width` pixels from (x, y), its top left; what does not fit ends in an ellipsis. */
void draw_text(uint16_t *px, int x, int y, int width, text_align_t align, const font_t *font, rgb_t colour, float alpha, const char *text);
/** Wrap at word boundaries, draw up to `max` lines after `skip` and return the total line count.
 * `ellipsize` marks a truncated last visible line. Paged text keeps the whole line. NULL canvas counts only. */
int draw_paragraph(uint16_t *px, int x, int y, int width, int line_height, int skip, int max, bool ellipsize, text_align_t align, const font_t *font,
                   rgb_t colour, float alpha, const char *text);
