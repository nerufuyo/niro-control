// The slot an update is written to, in memory: device_sim.c has the functions.
#pragma once
#include <stddef.h>
#include "esp_err.h"
#define OTA_WITH_SEQUENTIAL_WRITES 0xfffffffe
typedef struct { size_t size; } esp_partition_t;
typedef int esp_ota_handle_t;
const esp_partition_t *esp_ota_get_next_update_partition(const esp_partition_t *from);
esp_err_t esp_ota_begin(const esp_partition_t *slot, size_t size, esp_ota_handle_t *out);
esp_err_t esp_ota_write(esp_ota_handle_t handle, const void *data, size_t size);
esp_err_t esp_ota_end(esp_ota_handle_t handle);
esp_err_t esp_ota_abort(esp_ota_handle_t handle);
esp_err_t esp_ota_set_boot_partition(const esp_partition_t *slot);
const char *esp_err_to_name(esp_err_t err);
