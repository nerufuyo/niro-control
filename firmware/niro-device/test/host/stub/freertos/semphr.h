#pragma once
typedef int SemaphoreHandle_t;  // 1 while it is held: taking it twice would hang the board
#define xSemaphoreCreateMutex() 0
#define xSemaphoreTake(s, wait) ((s) ? abort() : (void)((s) = 1))
#define xSemaphoreGive(s) ((s) = 0)
