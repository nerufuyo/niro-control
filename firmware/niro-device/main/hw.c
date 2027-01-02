#include "hw.h"

#include <math.h>
#include <stdio.h>

#include "battery.h"
#include "board.h"
#include "driver/gpio.h"
#include "driver/temperature_sensor.h"
#include "esp_flash.h"
#include "esp_heap_caps.h"
#include "esp_ota_ops.h"
#include "esp_psram.h"
#include "esp_system.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "mic.h"
#include "net.h"
#include "spk.h"
#include "ui.h"

static float pretended;
void hw_pretend_c(float c) { pretended = c; }

float hw_chip_c(void) {
    if (pretended > 0.f) return pretended;
    static temperature_sensor_handle_t sensor;
    if (!sensor) {
        temperature_sensor_config_t config = TEMPERATURE_SENSOR_CONFIG_DEFAULT(20, 100);  // the range of heat.h
        if (temperature_sensor_install(&config, &sensor) != ESP_OK) return 0.f;
        temperature_sensor_enable(sensor);
    }
    float c = 0.f;
    // Outside its range it reports an error, and the degrees all the same: too hot to measure is still hot.
    return temperature_sensor_get_celsius(sensor, &c) == ESP_OK || c > 100.f ? c : 0.f;
}

#define RATE 16000
#define TONE 1000
/** Hears the room for a second, with or without a tone from the speaker: how loud it is in all, and at the tone's pitch. */
static void hear(bool tone, float *loud, float *at_tone, int *peak) {
    static int16_t out[320], in[320];
    double sum = 0;
    float c = 2.f * cosf(6.2831853f * TONE / RATE), s1 = 0, s2 = 0;
    int heard = 0, phase = 0;
    *peak = 0;
    for (int n = 0; n < 60; n++) {
        if (tone) {
            for (int i = 0; i < 320; i++, phase++) out[i] = (int16_t)(12000.f * sinf(6.2831853f * (phase % (RATE / TONE)) * TONE / RATE));
            spk_play(out, 320);
        }
        int got = mic_read(in, 320, 60);
        if (n < 10) continue;  // both need a moment to start
        for (int i = 0; i < got; i++) {
            float v = in[i], s0 = v + c * s1 - s2;
            s2 = s1; s1 = s0;
            sum += (double)v * v;
            if (abs(in[i]) > *peak) *peak = abs(in[i]);
        }
        heard += got > 0 ? got : 0;
    }
    if (tone) spk_stop();
    *loud = heard ? sqrtf((float)(sum / heard)) : -1.f;
    *at_tone = heard ? 2.f * sqrtf(fmaxf(s1 * s1 + s2 * s2 - c * s1 * s2, 0.f)) / heard : 0.f;
}

void hw_check(void) {
    static const char *WHY[] = {[ESP_RST_POWERON] = "power on", [ESP_RST_SW] = "asked to", [ESP_RST_PANIC] = "CRASHED", [ESP_RST_INT_WDT] = "HUNG", [ESP_RST_TASK_WDT] = "HUNG",
                                [ESP_RST_WDT] = "HUNG", [ESP_RST_BROWNOUT] = "THE POWER SAGGED"};
    int why = esp_reset_reason();
    const char *said = why >= 0 && why < (int)(sizeof WHY / sizeof *WHY) ? WHY[why] : NULL;
    printf("running  %lld s, started because: %s (%d)\n", esp_timer_get_time() / 1000000, said ? said : "unknown", why);
    uint32_t flash = 0;
    esp_flash_get_size(NULL, &flash);
    printf("flash    %lu MB, running %s\n", (unsigned long)(flash >> 20), esp_ota_get_running_partition()->label);
    printf("psram    %u MB, %u KB free\n", (unsigned)(esp_psram_get_size() >> 20), (unsigned)(heap_caps_get_free_size(MALLOC_CAP_SPIRAM) >> 10));
    printf("memory   %u KB free, %u KB at the least, %u KB in one piece\n", (unsigned)(heap_caps_get_free_size(MALLOC_CAP_INTERNAL) >> 10),
           (unsigned)(heap_caps_get_minimum_free_size(MALLOC_CAP_INTERNAL) >> 10), (unsigned)(heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL) >> 10));
    printf("chip     %.1f C\n", hw_chip_c());
    printf("wifi     %d dBm, %s\n", net_rssi(), net_connected() ? "connected" : "not connected");
    int ms, fps;
    ui_speed(&ms, &fps);
    printf("screen   %d ms to draw, %d frames in the last second\n", ms, fps);
    printf("buttons  up %d, boot %d, down %d (0 is pressed)\n", gpio_get_level(PIN_BTN_UP), gpio_get_level(PIN_BTN_BOOT), gpio_get_level(PIN_BTN_DOWN));
    int lo = 99999, hi = 0, low = 0;
    for (int i = 0; i < 100; i++) {
        int mv = battery_mv();
        if (mv < lo) lo = mv;
        if (mv > hi) hi = mv;
        low += gpio_get_level(PIN_CHARGING) == 0;
        vTaskDelay(pdMS_TO_TICKS(20));
    }
    printf("battery  pin %d to %d mV in 2 s, charge pin low %d%% of it; shown as %d (255 is none)\n", lo, hi, low, battery_percent());
    // shortcut: "Momo Niro" switched on during these seconds still shares the microphone, until that has one owner.
    if (mic_on()) {
        printf("mic      in use, not tested: turn \"Momo Niro\" off first\n");
        return;
    }
    if (mic_init() != 0 || mic_start() != 0) {
        printf("mic      does not start\n");
        return;
    }
    float quiet, quiet_tone, loud, loud_tone;
    int quiet_peak, loud_peak;
    hear(false, &quiet, &quiet_tone, &quiet_peak);
    printf("mic      the room is at %.0f, peak %d: %s\n", quiet, quiet_peak, quiet < 0 ? "NO DATA" : quiet_peak == 0 ? "ONLY SILENCE, not wired as thought" : quiet_peak >= 32767 ? "CLIPS" : "ok");
    if (spk_init() != 0) printf("speaker  does not start\n");
    else {
        hear(true, &loud, &loud_tone, &loud_peak);
        printf("speaker  the microphone hears its tone at %.0f, %.0f without it (in all %.0f, %.0f without): %s\n", loud_tone, quiet_tone, loud, quiet,
               loud_tone > 4.f * quiet_tone + 20.f ? "ok, both work" : "NOT HEARD");
    }
    mic_stop();
}
