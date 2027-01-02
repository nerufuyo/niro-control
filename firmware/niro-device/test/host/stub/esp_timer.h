#pragma once
#include <stdint.h>
#include <time.h>
#ifdef NIRO_CLOCK
int64_t esp_timer_get_time(void);  // the test's own clock
#else
static inline int64_t esp_timer_get_time(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (int64_t)t.tv_sec * 1000000 + t.tv_nsec / 1000;
}
#endif
