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

/** Blends `colour` into one pixel by `cover` (0..1). */
static inline void blend(uint16_t *px, int x, int y, rgb_t colour, float cover) {
    if (x < 0 || y < 0 || x >= CANVAS_W || y >= CANVAS_H || cover <= 0.f) return;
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
    for (int y = (int)(cy - hy - 2); y <= (int)(cy + hy + 2); y++) {
        float dy = fabsf(y + .5f - cy), all = dy <= hy - r ? hx - 1.f : dy <= hy - 1.f ? hx - r : -1.f;
        int from = (int)ceilf(cx - all - .5f), to = (int)floorf(cx + all - .5f);
        for (int x = (int)(cx - hx - 2); x <= (int)(cx + hx + 2); x++) {
            if (x == from && from <= to && y >= 0 && y < CANVAS_H) {
                for (uint16_t *p = &px[y * CANVAS_W + (from > 0 ? from : 0)], *end = &px[y * CANVAS_W + (to < CANVAS_W ? to : CANVAS_W - 1)]; p <= end; p++) *p = over(*p, ink);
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
    for (int y = (int)(cy - radius - 2); y <= (int)(cy + radius + 2); y++)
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
    for (int y = (int)(cy - ry - 2); y <= (int)(cy + ry + 2); y++) {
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
    int ya = (int)(fminf(y0, y1) - h - 2), yb = (int)(fmaxf(y0, y1) + h + 2);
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
    int ya = (int)(fminf(y, y + dir * s) - h - 2), yb = (int)(fmaxf(y, y + dir * s) + h + 2);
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

/** NULL for what the font lacks (an emoji): it is left out, not shown as a box. */
static const glyph_t *glyph_of(const font_t *font, uint32_t code) {
    int lo = 0, hi = font->count - 1;
    while (lo <= hi) {
        int mid = (lo + hi) / 2;
        if (font->glyphs[mid].code == code) return &font->glyphs[mid];
        if (font->glyphs[mid].code < code) lo = mid + 1;
        else hi = mid - 1;
    }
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
    int pen = (int)(x * 16.f);
    while (text < end) {
        const glyph_t *g = glyph_of(font, next_char(&text));
        if (!g) continue;
        const uint8_t *bits = font->data + g->at;
        int gx = (pen + 8) / 16 + g->x;
        for (int i = 0, n = g->w * g->h; i < n; i++) {
            int v = i & 1 ? bits[i / 2] & 15 : bits[i / 2] >> 4;
            if (v) blend(px, gx + i % g->w, y + g->y + i / g->w, colour, v / 15.f * alpha);
        }
        pen += g->advance;
    }
}

void draw_text(uint16_t *px, int x, int y, int width, text_align_t align, const font_t *font, rgb_t colour, float alpha, const char *text) {
    const char *end = text + strlen(text);
    int w = width_of(font, text, end);
    bool cut = w > width;
    if (cut) {
        int room = width - text_width(font, "\u2026");
        const char *fits = text;
        for (const char *p = text; p < end;) {
            next_char(&p);
            if (width_of(font, text, p) > room) break;
            fits = p;
        }
        while (fits > text && fits[-1] == ' ') fits--;
        end = fits;
        w = width_of(font, text, end) + text_width(font, "\u2026");
    }
    float at = align == TEXT_LEFT ? x : align == TEXT_RIGHT ? x + width - w : x + (width - w) / 2.f;
    run(px, at, y, font, colour, alpha, text, end);
    if (cut) run(px, at + width_of(font, text, end), y, font, colour, alpha, "\u2026", "\u2026" + 3);
}

int draw_paragraph(uint16_t *px, int x, int y, int width, int line_height, int skip, int max, text_align_t align, const font_t *font, rgb_t colour,
                   float alpha, const char *text) {
    int line = 0;
    while (*text) {
        while (*text == ' ' || *text == '\n') text++;
        if (!*text) break;
        const char *end = text, *p = text;  // the longest run of whole words that fits, or of letters when one word does not
        while (*p) {
            const char *word = p;
            while (*word == ' ') word++;
            while (*word && *word != ' ' && *word != '\n') next_char(&word);
            if (width_of(font, text, word) > width) break;
            end = p = word;
            if (*p == '\n') break;
        }
        if (end == text)
            for (p = text; *p; end = p) {
                next_char(&p);
                if (end > text && width_of(font, text, p) > width) break;
            }
        bool shown = px && line >= skip && line < skip + max, last = line == skip + max - 1;
        const char *rest = end;
        while (*rest == ' ' || *rest == '\n') rest++;
        if (shown && last && *rest && max > 1) {
            draw_text(px, x, y + (line - skip) * line_height, width, align, font, colour, alpha, text);  // more follows: it ends in an ellipsis
        } else if (shown) {
            int w = width_of(font, text, end);
            run(px, align == TEXT_LEFT ? x : x + (width - w) / 2.f, y + (line - skip) * line_height, font, colour, alpha, text, end);
        }
        line++;
        text = end;
    }
    return line;
}

// ---- The backdrop and the glass ---------------------------------------------------------------------------------------------
static inline rgb_t lerp_rgb(rgb_t a, rgb_t b, float t) {
    t = clampf(t, 0.f, 1.f);
    return (rgb_t){(uint8_t)(a.r + (b.r - a.r) * t), (uint8_t)(a.g + (b.g - a.g) * t), (uint8_t)(a.b + (b.b - a.b) * t)};
}

void draw_backdrop(uint16_t *px, bool soft) {
    static const rgb_t SKY = {190, 203, 214}, MIDDLE = {218, 219, 217}, LOW = {236, 217, 200}, SUN_TOP = {242, 86, 58}, SUN_LOW = {217, 58, 31};
    static const uint8_t DITHER[4][4] = {{0, 8, 2, 10}, {12, 4, 14, 6}, {3, 11, 1, 9}, {15, 7, 13, 5}};
    const float sy = soft ? 250.f : 268.f, sr = soft ? 96.f : 118.f;
    for (int y = 0; y < CANVAS_H; y++) {
        float v = y / (float)(CANVAS_H - 1);
        rgb_t sky = v < .5f ? lerp_rgb(SKY, MIDDLE, v * 2.f) : lerp_rgb(MIDDLE, LOW, v * 2.f - 1.f);
        rgb_t sun = lerp_rgb(SUN_TOP, SUN_LOW, (y - (sy - sr)) / (CANVAS_H - (sy - sr)));
        for (int x = 0; x < CANVAS_W; x++) {
            float dx = x + .5f - 120.f, dy = y + .5f - sy, d = sqrtf(dx * dx + dy * dy) - sr;
            float in = soft ? clampf(.5f - d / 90.f, 0.f, 1.f) : clampf(.5f - d, 0.f, 1.f);
            if (soft) in = in * in * (3.f - 2.f * in) * .8f;
            rgb_t c = lerp_rgb(sky, sun, in);
            // The screen has 5 or 6 bits a colour: dithered, the gradient shows no bands.
            float n = (DITHER[y & 3][x & 3] + .5f) / 16.f;
            int r = c.r + (int)(n * 8.f), g = c.g + (int)(n * 4.f), b = c.b + (int)(n * 8.f);
            px[y * CANVAS_W + x] = rgb565((rgb_t){(uint8_t)(r > 255 ? 255 : r), (uint8_t)(g > 255 ? 255 : g), (uint8_t)(b > 255 ? 255 : b)});
        }
    }
}

// The body's outline (docs/images/src/niro.js), as the distance from its middle by the angle from the top, half a turn of it.
#define TURN 128
static float outline[TURN + 2];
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
    static const rgb_t WHITE = {255, 255, 255}, EDGE = {16, 19, 26}, RED = {255, 69, 58};
    if (outline[0] == 0.f) trace_outline();
    float cx = V.x + g->cx * V.s, ground = V.y + g->ground * V.s, rx = g->rx * V.s, height = g->height * V.s, lean = g->lean * V.s;
    float ux = 92.f / rx, unit = (rx / 92.f + height / 166.f) * .5f;
    rgb_t light = lerp_rgb(WHITE, RED, g->warm * .16f), rim = lerp_rgb(EDGE, RED, g->warm), line = lerp_rgb(WHITE, RED, g->warm);
    float soft = 9.f * V.s;                                       // how far in the edge darkens
    float in = 83.f - soft / unit - 1.f, in_q = in * in, out_q = 104.f * 104.f;
    int x0 = (int)(cx - rx - fabsf(lean) - 2.f), x1 = (int)(cx + rx + fabsf(lean) + 2.f);
    for (int y = (int)(ground - height - 2.f); y <= (int)(ground + 2.f); y++) {
        if (y < 0 || y >= CANVAS_H) continue;
        float v = (y + .5f - (ground - height)) / height, qy = -83.f + 166.f * v, middle = cx + lean * (1.f - v);
        float body = (.96f - .2f * clampf(v, 0.f, 1.f)) * (1.f - g->dim);
        int keep = (int)((1.f - body) * 256.f), r = (int)(light.r * body), gr = (int)(light.g * body), b = (int)(light.b * body);
        for (int x = x0 < 0 ? 0 : x0; x <= x1 && x < CANVAS_W; x++) {
            float qx = fabsf(x + .5f - middle) * ux, q = qx * qx + qy * qy;
            if (q > out_q) continue;
            uint16_t *p = &px[y * CANVAS_W + x], under = *p;
            int ur = (under >> 8) & 0xF8, ug = (under >> 3) & 0xFC, ub = (under << 3) & 0xF8;
            rgb_t c = {(uint8_t)(r + (ur * keep >> 8)), (uint8_t)(gr + (ug * keep >> 8)), (uint8_t)(b + (ub * keep >> 8))};
            if (q < in_q) {
                *p = rgb565(c);
                continue;
            }
            float dist = sqrtf(q), a = turn_of(qx, -qy);
            int i = (int)a;
            float d = (dist - (outline[i] + (outline[i + 1] - outline[i]) * (a - i))) * unit;  // negative inside, in pixels
            if (d >= .5f) continue;
            float s = clampf(1.f + d / soft, 0.f, 1.f);
            c = lerp_rgb(c, rim, s * s * (.3f + .4f * g->warm));
            c = lerp_rgb(c, line, .85f * clampf(d / V.s + 2.3f, 0.f, 1.f));
            float cover = clampf(.5f - d, 0.f, 1.f);
            *p = rgb565(lerp_rgb((rgb_t){(uint8_t)ur, (uint8_t)ug, (uint8_t)ub}, c, cover));
        }
    }
}
