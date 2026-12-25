// What the device does about its own warmth: it runs from USB without a break, in a small case. The degrees are the chip's own
// thermometer; at rest it reads 50 to 60. Pure, so it is tested on the PC (test/host/screen_preview.c).
#pragma once

typedef enum {
    HEAT_FINE,
    HEAT_WARM,    // fewer frames, a dimmer screen, a slower chip
    HEAT_HOT,     // almost no frames, a dark screen, no listening for the keyword
    HEAT_DANGER,  // the device sleeps until it has cooled
} heat_t;

/** The next state from the one before and the temperature. It goes back only once 6 degrees cooler, so it does not flip to and fro. */
static inline heat_t heat_next(heat_t was, float c) {
    static const float FROM[] = {0.f, 72.f, 82.f, 92.f};
    while (was > HEAT_FINE && c <= FROM[was] - 6.f) was--;
    while (was < HEAT_DANGER && c >= FROM[was + 1]) was++;
    return was;
}
