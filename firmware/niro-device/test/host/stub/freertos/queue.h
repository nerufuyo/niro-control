#pragma once
typedef void *QueueHandle_t;
#define pdTRUE 1
int xQueueReceive(QueueHandle_t queue, void *out, int wait);
void xQueueReset(QueueHandle_t queue);
