// The slot an update is written to, in memory: device_sim.c has the functions. The trial of new firmware is main.c's: main_test.c has it.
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
typedef int esp_ota_img_states_t;
#define ESP_OTA_IMG_PENDING_VERIFY 1
const esp_partition_t *esp_ota_get_running_partition(void);
esp_err_t esp_ota_get_state_partition(const esp_partition_t *slot, esp_ota_img_states_t *out);
esp_err_t esp_ota_mark_app_valid_cancel_rollback(void);
esp_err_t esp_ota_mark_app_invalid_rollback_and_reboot(void);
