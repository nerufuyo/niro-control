// As much of FreeRTOS as main/ui.c needs, for one thread: ui_test.c calls its task's rounds itself.
#pragma once
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#define pdMS_TO_TICKS(ms) (ms)
#define portMAX_DELAY 0
