// The board's own parts: the chip's thermometer, and a check of everything that can be checked without a hand or an eye.
#pragma once

/** The chip's temperature in degrees, or 0 when it cannot be read. */
float hw_chip_c(void);
/** Takes the chip to be this warm from now on, to see what the device does about it (the console's `heat`); 0 is the real one again. */
void hw_pretend_c(float c);
/** Tries each part and prints what it found (the console's `hw`). Plays a tone for a second. */
void hw_check(void);
