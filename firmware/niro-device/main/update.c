#include "update.h"

#include <stdio.h>

#include "cJSON.h"
#include "esp_log.h"
#include "esp_ota_ops.h"

static const char *TAG = "update";

static int say(link_t *link, const char *state, int percent, const char *error) {
    char text[128];
    snprintf(text, sizeof text, "{\"t\":\"update\",\"state\":\"%s\",\"percent\":%d,\"error\":\"%s\"}", state, percent, error);
    return link_send(link, text);
}

static int refuse(link_t *link, esp_err_t err) {
    ESP_LOGE(TAG, "refused: %s", esp_err_to_name(err));
    return say(link, "failed", 0, esp_err_to_name(err)) == 0 ? 0 : -1;
}

int update_receive(link_t *link, const char *json, void (*shown)(int percent)) {
    cJSON *msg = cJSON_Parse(json);
    const cJSON *item = msg ? cJSON_GetObjectItem(msg, "size") : NULL;
    size_t size = cJSON_IsNumber(item) && item->valueint > 0 ? (size_t)item->valueint : 0;
    cJSON_Delete(msg);
    const esp_partition_t *slot = esp_ota_get_next_update_partition(NULL);
    if (!slot || !size || size > slot->size) return refuse(link, ESP_ERR_INVALID_SIZE);
    esp_ota_handle_t ota;
    // Erased as it is written: erasing the whole slot first would leave the connection silent for seconds.
    esp_err_t err = esp_ota_begin(slot, OTA_WITH_SEQUENTIAL_WRITES, &ota);
    if (err != ESP_OK) return refuse(link, err);
    shown(0);
    int rc = say(link, "ready", 0, "");
    size_t got = 0;
    int percent = 0;
    while (rc == 0 && err == ESP_OK && got < size) {
        char piece[LINK_PAYLOAD_MAX + 1];
        size_t len = 0;
        int kind = link_recv(link, piece, sizeof piece, &len, 15000);
        if (kind <= 0) rc = -1;
        if (kind != 3) continue;  // a face or a notification that came meanwhile is not shown
        err = len > size - got ? ESP_ERR_INVALID_SIZE : esp_ota_write(ota, piece, len);
        got += len;
        int now = (int)(got * 100 / size);
        if (err == ESP_OK && now / 5 != percent / 5) {
            shown(now);
            rc = say(link, "writing", now, "");  // which also tells the daemon the device is alive
        }
        percent = now;
    }
    if (rc != 0 || err != ESP_OK) {
        esp_ota_abort(ota);
        return rc != 0 ? -1 : refuse(link, err);
    }
    err = esp_ota_end(ota);  // checks the image's own checksum
    if (err == ESP_OK) err = esp_ota_set_boot_partition(slot);
    if (err != ESP_OK) return refuse(link, err);
    ESP_LOGI(TAG, "%u bytes written", (unsigned)size);
    say(link, "done", 100, "");
    return 1;
}
