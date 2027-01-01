#pragma once
#define vTaskDelay(ticks) ((void)(ticks))
#define xTaskCreatePinnedToCore(task, name, stack, arg, priority, handle, core) ((void)(task))
