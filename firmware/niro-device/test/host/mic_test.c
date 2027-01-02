// Runs the firmware's own microphone code (main/mic.c) on the PC, on ESP-IDF's real I2S header for the ESP32-S3: only the
// driver behind it is made up here. It hands over what the chip does, every slot that is switched on, one after the other;
// the microphone speaks in one of them and the other is empty. An empty sample between every two real ones is a sound that
// is as loud as the voice and in which no speech is found.
//
//   firmware/niro-device/test/host/mic_test.sh
#include <assert.h>
#include <stdio.h>

#include "driver/i2s_std.h"
#include "mic.h"

static i2s_std_config_t used;
static int ticks;  // periods of the word select so far: 16000 a second
static int voice(int tick) { return (tick * 37) % 2000 - 1000; }

esp_err_t i2s_new_channel(const i2s_chan_config_t *config, i2s_chan_handle_t *tx, i2s_chan_handle_t *rx) {
    *rx = (i2s_chan_handle_t)&used;
    return ESP_OK;
}
esp_err_t i2s_channel_init_std_mode(i2s_chan_handle_t rx, const i2s_std_config_t *config) {
    used = *config;
    return ESP_OK;
}
esp_err_t i2s_channel_enable(i2s_chan_handle_t rx) { return ESP_OK; }
esp_err_t i2s_channel_disable(i2s_chan_handle_t rx) { return ESP_OK; }
esp_err_t i2s_del_channel(i2s_chan_handle_t rx) { return ESP_OK; }
esp_err_t i2s_channel_read(i2s_chan_handle_t rx, void *out, size_t size, size_t *got, uint32_t timeout_ms) {
    int32_t *words = out;
    size_t n = 0;
    for (; n < size / sizeof *words; ticks++) {
        int32_t said = voice(ticks) * (1 << CONFIG_NIRO_MIC_SHIFT);
        if (used.slot_cfg.slot_mask & I2S_STD_SLOT_LEFT) words[n++] = CONFIG_NIRO_MIC_RIGHT ? 0 : said;
        if (used.slot_cfg.slot_mask & I2S_STD_SLOT_RIGHT) words[n++] = CONFIG_NIRO_MIC_RIGHT ? said : 0;
    }
    *got = n * sizeof *words;
    return ESP_OK;
}

int main(void) {
    int16_t pcm[320];
    assert(mic_init() == 0 && mic_start() == 0);
    assert(used.clk_cfg.sample_rate_hz == 16000);
    assert(mic_read(pcm, 320, 100) == 320);
    for (int i = 0; i < 320; i++)
        if (pcm[i] != voice(i)) {
            printf("sample %d is %d, the microphone said %d: an empty slot is read as sound\n", i, pcm[i], voice(i));
            return 1;
        }
    if (ticks != 320) {
        printf("320 samples took %d periods: not 16000 a second\n", ticks);
        return 1;
    }
    puts(CONFIG_NIRO_MIC_RIGHT ? "ok: only the right slot is read" : "ok: only the left slot is read");
}
