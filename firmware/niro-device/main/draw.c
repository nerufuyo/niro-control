#include "draw.h"

#include <math.h>
#include <stdbool.h>
#include <string.h>

#include "font_inter.h"

static inline float clampf(float v, float lo, float hi) { return v < lo ? lo : v > hi ? hi : v; }

/** A colour ready to go over many pixels at one strength: whoever blends does it with these, or two ways of rounding would show as a line. */
typedef struct { int r, g, b, keep; } ink_t;
static inline ink_t ink_of(rgb_t c, float cover) {
    return (ink_t){(int)(c.r * cover + .5f), (int)(c.g * cover + .5f), (int)(c.b * cover + .5f), (int)((1.f - cover) * 256.f)};
}
static inline uint16_t over(uint16_t under, ink_t i) {
    int r = i.r + (((under >> 8) & 0xF8) * i.keep >> 8), g = i.g + (((under >> 3) & 0xFC) * i.keep >> 8), b = i.b + (((under << 3) & 0xF8) * i.keep >> 8);
    return (uint16_t)(((r & 0xF8) << 8) | ((g & 0xFC) << 3) | (b >> 3));
}

// The rows that are drawn now: whoever draws keeps to them.
static rows_t R = {0, CANVAS_H};
rows_t draw_only(rows_t rows) {
    rows_t was = R;
    R = (rows_t){rows.from < 0 ? 0 : rows.from, rows.to > CANVAS_H ? CANVAS_H : rows.to};
    return was;
}
rows_t draw_within(rows_t rows) { return draw_only((rows_t){rows.from > R.from ? rows.from : R.from, rows.to < R.to ? rows.to : R.to}); }
bool draw_due(int from, int to) { return from < R.to && to > R.from; }
void draw_clear(uint16_t *px) {
    if (R.to > R.from) memset(px + R.from * CANVAS_W, 0, (size_t)(R.to - R.from) * CANVAS_W * sizeof *px);
}
static inline int first_row(float y) { return y < R.from ? R.from : (int)y; }
static inline int last_row(float y) { return y >= R.to ? R.to - 1 : (int)floorf(y); }

/** Blends `colour` into one pixel by `cover` (0..1). */
static inline void blend(uint16_t *px, int x, int y, rgb_t colour, float cover) {
    if (x < 0 || x >= CANVAS_W || cover <= 0.f) return;
    uint16_t *p = &px[y * CANVAS_W + x];
    if (cover >= 0.999f) {
        *p = rgb565(colour);
        return;
    }
    *p = over(*p, ink_of(colour, cover));
}

// Where the shapes go: everything but text and the backdrop is moved and scaled by it.
static struct { float x, y, s; } V = {0.f, 0.f, 1.f};
void draw_view(float x, float y, float scale) { V.x = x; V.y = y; V.s = scale; }
#define PLACE(px_, py_) ((px_) = V.x + (px_) * V.s, (py_) = V.y + (py_) * V.s)

/** Signed distance to a rounded rectangle: negative inside. */
static inline float sd_round_rect(float x, float y, float hx, float hy, float r) {
    float qx = fabsf(x) - (hx - r), qy = fabsf(y) - (hy - r);
    float ox = qx > 0 ? qx : 0, oy = qy > 0 ? qy : 0;
    return sqrtf(ox * ox + oy * oy) + fminf(fmaxf(qx, qy), 0.f) - r;
}

void draw_round_rect(uint16_t *px, float cx, float cy, float hx, float hy, float r, rgb_t colour, float alpha) {
    PLACE(cx, cy); hx *= V.s; hy *= V.s; r *= V.s;
    if (r > hx) r = hx;
    if (r > hy) r = hy;
    // Away from the edge every pixel is covered alike: only the edge needs the distance, which is slow on the board.
    ink_t ink = ink_of(colour, alpha);
    uint16_t solid = rgb565(colour);
    for (int y = first_row(cy - hy - 2), end_y = last_row(cy + hy + 2); y <= end_y; y++) {
        float dy = fabsf(y + .5f - cy), all = dy <= hy - r ? hx - 1.f : dy <= hy - 1.f ? hx - r : -1.f;
        int from = (int)ceilf(cx - all - .5f), to = (int)floorf(cx + all - .5f);
        for (int x = (int)(cx - hx - 2); x <= (int)(cx + hx + 2); x++) {
            if (x == from && from <= to) {
                int left = from > 0 ? from : 0, end = to < CANVAS_W ? to + 1 : CANVAS_W;
                if (alpha == 1.f) {
                    for (int i = left; i < end; i++) px[y * CANVAS_W + i] = solid;
                } else {
                    for (int i = left; i < end; i++) px[y * CANVAS_W + i] = over(px[y * CANVAS_W + i], ink);
                }
                x = to;
                continue;
            }
            float d = sd_round_rect(x + .5f - cx, y + .5f - cy, hx, hy, r);
            blend(px, x, y, colour, clampf(.5f - d, 0.f, 1.f) * alpha);
        }
    }
}

void draw_circle(uint16_t *px, float cx, float cy, float radius, rgb_t colour, float alpha) {
    PLACE(cx, cy); radius *= V.s;
    float inner = radius - 1.f > 0.f ? (radius - 1.f) * (radius - 1.f) : -1.f, outer = (radius + 1.f) * (radius + 1.f);
    for (int y = first_row(cy - radius - 2), end_y = last_row(cy + radius + 2); y <= end_y; y++)
        for (int x = (int)(cx - radius - 2); x <= (int)(cx + radius + 2); x++) {
            float dx = x + .5f - cx, dy = y + .5f - cy, q = dx * dx + dy * dy;
            if (q > outer) continue;
            blend(px, x, y, colour, (q < inner ? 1.f : clampf(.5f - (sqrtf(q) - radius), 0.f, 1.f)) * alpha);
        }
}

void draw_ellipse(uint16_t *px, float cx, float cy, float rx, float ry, rgb_t colour, float alpha) {
    PLACE(cx, cy); rx *= V.s; ry *= V.s;
    if (rx < .5f || ry < .5f) return;
    float m = fminf(rx, ry), inv_rx = 1.f / rx, inv_ry = 1.f / ry;
    float in_lim = 1.f - 1.f / m, out_lim = 1.f + 1.f / m;
    float in_q = in_lim > 0.f ? in_lim * in_lim : -1.f, out_q = out_lim * out_lim;
    for (int y = first_row(cy - ry - 2), end_y = last_row(cy + ry + 2); y <= end_y; y++) {
        float dy = (y + .5f - cy) * inv_ry, dy2 = dy * dy;
        for (int x = (int)(cx - rx - 2); x <= (int)(cx + rx + 2); x++) {
            float dx = (x + .5f - cx) * inv_rx, q = dx * dx + dy2;
            if (q > out_q) continue;
            blend(px, x, y, colour, (q < in_q ? 1.f : clampf(.5f - (sqrtf(q) - 1.f) * m, 0.f, 1.f)) * alpha);
        }
    }
}

/** Distance from (x, y) to the segment (x0, y0)-(x1, y1). */
static inline float sd_segment(float x, float y, float x0, float y0, float x1, float y1) {
    float vx = x1 - x0, vy = y1 - y0, wx = x - x0, wy = y - y0;
    float len2 = vx * vx + vy * vy;
    float t = len2 > 0.f ? clampf((wx * vx + wy * vy) / len2, 0.f, 1.f) : 0.f;
    float dx = wx - t * vx, dy = wy - t * vy;
    return sqrtf(dx * dx + dy * dy);
}

void draw_line(uint16_t *px, float x0, float y0, float x1, float y1, float thickness, rgb_t colour, float alpha) {
    PLACE(x0, y0); PLACE(x1, y1); thickness *= V.s;
    float h = thickness * .5f;
    int xa = (int)(fminf(x0, x1) - h - 2), xb = (int)(fmaxf(x0, x1) + h + 2);
    int ya = first_row(fminf(y0, y1) - h - 2), yb = last_row(fmaxf(y0, y1) + h + 2);
    for (int y = ya; y <= yb; y++)
        for (int x = xa; x <= xb; x++)
            blend(px, x, y, colour, clampf(.5f - (sd_segment(x + .5f, y + .5f, x0, y0, x1, y1) - h), 0.f, 1.f) * alpha);
}

void draw_arc_stroke(uint16_t *px, float x0, float x1, float y, float sag, float thickness, rgb_t colour, float alpha) {
    if (fabsf(sag) < .75f) {
        draw_line(px, x0, y, x1, y, thickness, colour, alpha);
        return;
    }
    x0 = V.x + x0 * V.s; x1 = V.x + x1 * V.s; y = V.y + y * V.s; sag *= V.s; thickness *= V.s;
    float half = (x1 - x0) * .5f, mx = (x0 + x1) * .5f, h = thickness * .5f;
    float s = fabsf(sag);
    float radius = (half * half + s * s) / (2.f * s);
    // A smile (sag > 0) is the part of the circle below the chord, the circle's centre above it; a frown mirrors it.
    float dir = sag > 0 ? 1.f : -1.f;
    float cy = y + dir * (s - radius);
    int ya = first_row(fminf(y, y + dir * s) - h - 2), yb = last_row(fmaxf(y, y + dir * s) + h + 2);
    for (int py = ya; py <= yb; py++)
        for (int pxl = (int)(x0 - h - 2); pxl <= (int)(x1 + h + 2); pxl++) {
            float fx = pxl + .5f, fy = py + .5f;
            float dx = fx - mx, dy = fy - cy;
            float len = sqrtf(dx * dx + dy * dy);
            float qy = len > 0.f ? cy + dy * radius / len : cy;
            float d;
            if ((qy - y) * dir >= 0.f) {
                d = fabsf(len - radius);  // its nearest point on the circle is on the arc
            } else {
                float e0 = hypotf(fx - x0, fy - y), e1 = hypotf(fx - x1, fy - y);
                d = fminf(e0, e1);        // otherwise the nearer end
            }
            blend(px, pxl, py, colour, clampf(.5f - (d - h), 0.f, 1.f) * alpha);
        }
}

// ---- Text ---------------------------------------------------------------------------------------------------------------
/** The next character of UTF-8 `*text`, which moves past it; 0 at the end. */
static uint32_t next_char(const char **text) {
    const uint8_t *s = (const uint8_t *)*text;
    if (!*s) return 0;
    int more = *s >= 0xF0 ? 3 : *s >= 0xE0 ? 2 : *s >= 0xC0 ? 1 : 0;
    uint32_t c = more == 3 ? *s & 7 : more == 2 ? *s & 15 : more ? *s & 31 : *s;
    for (s++; more && (*s & 0xC0) == 0x80; more--) c = c << 6 | (*s++ & 63);
    *text = (const char *)s;
    return c;
}

/** Use the existing question mark for a missing printable glyph, including emoji-only titles. */
static const glyph_t *glyph_of(const font_t *font, uint32_t code) {
    int lo = 0, hi = font->count - 1;
    while (lo <= hi) {
        int mid = (lo + hi) / 2;
        if (font->glyphs[mid].code == code) return &font->glyphs[mid];
        if (font->glyphs[mid].code < code) lo = mid + 1;
        else hi = mid - 1;
    }
    if (code >= 32 && code != '?') return glyph_of(font, '?');
    return NULL;
}

static int width_of(const font_t *font, const char *text, const char *end) {
    int w = 0;
    while (text < end) {
        const glyph_t *g = glyph_of(font, next_char(&text));
        if (g) w += g->advance;
    }
    return (w + 15) / 16;
}
int text_width(const font_t *font, const char *text) { return width_of(font, text, text + strlen(text)); }

static void run(uint16_t *px, float x, int y, const font_t *font, rgb_t colour, float alpha, const char *text, const char *end) {
    ink_t inks[16];  // a letter's pixel has one of sixteen strengths
    for (int v = 1; v < 16; v++) inks[v] = ink_of(colour, v / 15.f * alpha);
    int pen = (int)(x * 16.f);
    while (text < end) {
        const glyph_t *g = glyph_of(font, next_char(&text));
        if (!g) continue;
        const uint8_t *bits = font->data + g->at;
        int gx = (pen + 8) / 16 + g->x, gy = y + g->y;
        int from = gy < R.from ? R.from - gy : 0, to = gy + g->h > R.to ? R.to - gy : g->h;
        for (int row = from; row < to; row++) {
            uint16_t *line = px + (gy + row) * CANVAS_W;
            for (int i = row * g->w, at = gx; at < gx + g->w; i++, at++) {
                int v = i & 1 ? bits[i / 2] & 15 : bits[i / 2] >> 4;
                if (v && at >= 0 && at < CANVAS_W) line[at] = over(line[at], inks[v]);
            }
        }
        pen += g->advance;
    }
}

// Lay out long strings in a single pass, in the same sixteenth-pixel units as the glyph advances.
static int advance(const font_t *font, const char **p) {
    const glyph_t *g = glyph_of(font, next_char(p));
    return g ? g->advance : 0;
}

static void text_line(uint16_t *px, int x, int y, int width, text_align_t align, const font_t *font, rgb_t colour,
                      float alpha, const char *text, const char *end, bool more) {
    static const char ellipsis[] = "…";
    if (!draw_due(y, y + font->line)) return;
    int w = width_of(font, text, end);
    if (more || w > width) {
        int dots = text_width(font, ellipsis), room = (width - dots) * 16;
        if (room < 0) return;
        const char *p = text, *fits = text;
        int pen = 0;
        while (p < end) {
            pen += advance(font, &p);
            if (pen > room) break;
            fits = p;
        }
        while (fits > text && fits[-1] == ' ') fits--;
        end = fits;
        more = true;
        w = width_of(font, text, end) + dots;
    }
    float at = align == TEXT_LEFT ? x : align == TEXT_RIGHT ? x + width - w : x + (width - w) / 2.f;
    run(px, at, y, font, colour, alpha, text, end);
    if (more) run(px, at + w - text_width(font, ellipsis), y, font, colour, alpha, ellipsis, ellipsis + sizeof ellipsis - 1);
}

void draw_text(uint16_t *px, int x, int y, int width, text_align_t align, const font_t *font, rgb_t colour, float alpha, const char *text) {
    const char *end = text + strcspn(text, "\n");
    text_line(px, x, y, width, align, font, colour, alpha, text, end, *end && end[1]);
}

// Break at a whole word, or between complete UTF-8 characters if even one word is wider than the field.
static const char *line_end(const font_t *font, const char *text, int width) {
    const char *p = text, *space = NULL;
    int pen = 0;
    while (*p && *p != '\n') {
        const char *before = p;
        if (*p == ' ' && p > text && p[-1] != ' ') space = p;
        pen += advance(font, &p);
        if (pen > width * 16) {
            if (space) return space;
            return before > text ? before : p;
        }
    }
    return p;
}

int draw_paragraph(uint16_t *px, int x, int y, int width, int line_height, int skip, int max, bool ellipsize, text_align_t align, const font_t *font,
                   rgb_t colour, float alpha, const char *text) {
    int line = 0;
    while (*text) {
        text += strspn(text, " \n");
        if (!*text) break;
        const char *end = line_end(font, text, width);
        if (px && line >= skip && line < skip + max) {
            bool last = ellipsize && line == skip + max - 1 && end[strspn(end, " \n")] != 0;
            text_line(px, x, y + (line - skip) * line_height, width, align, font, colour, alpha, text, end, last);
        }
        line++;
        text = end;
    }
    return line;
}

// ---- The glass and what glows in it -------------------------------------------------------------------------------------------
rgb_t draw_mix(rgb_t a, rgb_t b, float t) {
    t = clampf(t, 0.f, 1.f);
    return (rgb_t){(uint8_t)(a.r + (b.r - a.r) * t), (uint8_t)(a.g + (b.g - a.g) * t), (uint8_t)(a.b + (b.b - a.b) * t)};
}

void draw_wave(uint16_t *px, float x, float y, float w, float high, float length, float phase, float thickness, rgb_t colour) {
    float h = thickness * .5f, k = 6.2831853f / length, left = x + h, right = x + w - h;
    if (!draw_due((int)(y - high - h - 2), (int)(y + high + h + 3)) || right < left) return;
    for (int at = (int)x; at < x + w; at++) {
        // Past its ends the line is a half circle around the last point.
        float on = clampf(at + .5f, left, right), a = (on - x) * k + phase, middle = y + high * sinf(a), slope = high * k * cosf(a);
        float out = at + .5f - on, half = (fabsf(out) < h ? sqrtf(h * h - out * out) : 0.f) * sqrtf(1.f + slope * slope);
        for (int row = first_row(middle - half - 1), end = last_row(middle + half + 1); row <= end; row++)
            blend(px, at, row, colour, clampf(half + .5f - fabsf(row + .5f - middle), 0.f, 1.f));
    }
}

// The body's outline (docs/images/src/niro.js): as the distance from its middle by the angle from the top, half a turn of it, for its
// edge; and as half its width by the row, for all that lies inside.
#define TURN 128
#define TALL 166
static float outline[TURN + 2], half_width[TALL + 1];
static void trace_outline(void) {
    static const float C[2][8] = {{0, -83, 52, -83, 92, -37, 92, 27}, {92, 27, 92, 65, 54, 83, 0, 83}};
    int at = 0;
    float before_a = 0.f, before_r = 83.f;
    for (int i = 0; i < 800; i++) {
        const float *c = C[i / 400];
        float t = (i % 400 + 1) / 400.f, u = 1.f - t;
        float x = u * u * u * c[0] + 3 * u * u * t * c[2] + 3 * u * t * t * c[4] + t * t * t * c[6];
        float y = u * u * u * c[1] + 3 * u * u * t * c[3] + 3 * u * t * t * c[5] + t * t * t * c[7];
        float a = atan2f(x, -y) * TURN / 3.14159265f, r = sqrtf(x * x + y * y);
        for (; at <= TURN && at <= a; at++) outline[at] = before_r + (r - before_r) * (a > before_a ? (at - before_a) / (a - before_a) : 0.f);
        before_a = a; before_r = r;
        float *wide = &half_width[(int)clampf(y + TALL / 2, 0, TALL)];
        if (x > *wide) *wide = x;
    }
    for (; at < TURN + 2; at++) outline[at] = 83.f;
}

/** The angle of (x, y) from the top, 0 to TURN, for x >= 0: within a hundredth of a step, and many times faster than atan2f on the board. */
static inline float turn_of(float x, float up) {
    float away = fabsf(up), z = x < away ? x / away : away / (x + 1e-6f), q = z * z;
    float a = z * (.9999772f + q * (-.3326235f + q * (.1935435f + q * (-.1164329f + q * (.0572658f - q * .0118586f)))));
    if (x >= away) a = 1.5707963f - a;
    return (up >= 0.f ? a : 3.1415927f - a) * TURN / 3.1415927f;
}

void draw_glass(uint16_t *px, const glass_t *g) {
    static const rgb_t BLACK = {0, 0, 0}, WHITE = {255, 255, 255}, TOP = {255, 252, 246}, LOW = {226, 216, 212};
    if (outline[0] == 0.f) trace_outline();
    float cx = V.x + g->cx * V.s, ground = V.y + g->ground * V.s, rx = g->rx * V.s, height = g->height * V.s, lean = g->lean * V.s;
    float ux = 92.f / rx, unit = (rx / 92.f + height / TALL) * .5f, soft = 9.f * V.s + 1.f;
    float deep = (soft + 1.f) / unit;  // how far in the edge is felt, in the outline's own units
    int x0 = (int)(cx - rx - fabsf(lean) - 2.f), x1 = (int)(cx + rx + fabsf(lean) + 2.f);
    if (x0 < 0) x0 = 0;
    if (x1 >= CANVAS_W) x1 = CANVAS_W - 1;
    // The ember's surface, column by column: tilted, and rippled while it sways.
    float surface = ground - height * g->level, blur = fmaxf(3.f * V.s, 1.f), reach = (fabsf(g->tilt) + fabsf(g->ripple)) * V.s + blur;
    static float top[CANVAS_W];
    for (int x = x0; x <= x1; x++) {
        float side = (x + .5f - cx) / rx;
        top[x] = surface - g->tilt * V.s * side + g->ripple * V.s * sinf(side * 7.f + g->phase);
    }
    for (int y = first_row(ground - height - 2.f), end_y = last_row(ground + 2.f); y <= end_y; y++) {
        float v = (y + .5f - (ground - height)) / height, qy = TALL * v - TALL / 2, middle = cx + lean * (1.f - v);
        float under = y + .5f - surface;  // how far below the surface, when it lies flat
        float lit = clampf(1.f + under / (height * .5f), 0.f, 1.f);  // the glass above it takes on its light
        rgb_t milk = draw_mix(draw_mix(draw_mix(TOP, LOW, v), g->ember, .34f * lit * lit), BLACK, g->dim), ember = draw_mix(draw_mix(g->ember, WHITE, .42f - .5f * under / (ground - surface + 1.f)), BLACK, g->dim);
        bool mixed = fabsf(under) < reach;
        uint16_t flat = rgb565(under > 0.f ? ember : milk);
        // From `in` to `out` every pixel lies deeper than the edge reaches: one colour, unless the surface runs through the row.
        int up = (int)(TALL * v - deep), low = (int)(TALL * v + deep) + 1;
        float inner = up < 0 || low > TALL ? -1.f : ((half_width[up] < half_width[low] ? half_width[up] : half_width[low]) - deep) / ux;
        int in = (int)ceilf(middle - inner), out = (int)floorf(middle + inner) - 1;
        for (int x = x0; x <= x1; x++) {
            uint16_t *p = &px[y * CANVAS_W + x];
            bool core = x >= in && x <= out;
            if (core && !mixed) {
                for (uint16_t *last = p + (out < x1 ? out : x1) - x; p <= last; p++) *p = flat;
                x = out;
                continue;
            }
            float d = -100.f;
            if (!core) {
                float qx = fabsf(x + .5f - middle) * ux, q = qx * qx + qy * qy;
                if (q > 104.f * 104.f) continue;
                float a = turn_of(qx, -qy);
                int i = (int)a;
                d = (sqrtf(q) - (outline[i] + (outline[i + 1] - outline[i]) * (a - i))) * unit;  // negative inside, in pixels
                if (d >= .5f) continue;
            }
            rgb_t c = mixed ? draw_mix(milk, ember, (y + .5f - top[x]) / (2.f * blur) + .5f) : under > 0.f ? ember : milk;
            if (core) {
                *p = rgb565(c);
                continue;
            }
            // Rounder toward its edge: a shade of its own colour.
            float s = clampf(1.f + d / soft, 0.f, 1.f);
            blend(px, x, y, draw_mix(c, BLACK, s * s * .34f), clampf(.5f - d, 0.f, 1.f));
        }
    }
}
