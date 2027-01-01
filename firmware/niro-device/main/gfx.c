#include "gfx.h"

#include "board.h"
#include "driver/gpio.h"
#include "driver/ledc.h"
#include "driver/spi_master.h"
#include "esp_heap_caps.h"
#include "esp_lcd_panel_io.h"
#include "esp_lcd_panel_ops.h"
#include "esp_lcd_panel_vendor.h"
#include "esp_log.h"
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"
#include "sdkconfig.h"

static const char *TAG = "gfx";

// A Kconfig bool that is off is not defined at all, so it is read with #ifdef.
#ifdef CONFIG_NIRO_LCD_INVERT
#define LCD_INVERT true
#else
#define LCD_INVERT false
#endif
static esp_lcd_panel_handle_t panel;
static uint16_t *fb;
static SemaphoreHandle_t sent;

static bool on_sent(esp_lcd_panel_io_handle_t io, esp_lcd_panel_io_event_data_t *data, void *ctx) {
    BaseType_t woken = pdFALSE;
    xSemaphoreGiveFromISR(sent, &woken);
    return woken == pdTRUE;
}

void gfx_init(int turn) {
    gpio_deep_sleep_hold_dis();  // after gfx_off
    gpio_hold_dis(PIN_LCD_BL);
    ledc_timer_config_t timer = {
        .speed_mode = LEDC_LOW_SPEED_MODE, .duty_resolution = LEDC_TIMER_10_BIT, .timer_num = LEDC_TIMER_0,
        .freq_hz = 5000, .clk_cfg = LEDC_AUTO_CLK,
    };
    ESP_ERROR_CHECK(ledc_timer_config(&timer));
    ledc_channel_config_t channel = {
        .gpio_num = PIN_LCD_BL, .speed_mode = LEDC_LOW_SPEED_MODE, .channel = LEDC_CHANNEL_0,
        .timer_sel = LEDC_TIMER_0, .duty = 0, .hpoint = 0,
    };
    ESP_ERROR_CHECK(ledc_channel_config(&channel));

    spi_bus_config_t bus = {
        .mosi_io_num = PIN_LCD_MOSI, .miso_io_num = -1, .sclk_io_num = PIN_LCD_SCLK,
        .quadwp_io_num = -1, .quadhd_io_num = -1, .max_transfer_sz = LCD_W * LCD_H * 2,
    };
    ESP_ERROR_CHECK(spi_bus_initialize(SPI2_HOST, &bus, SPI_DMA_CH_AUTO));

    sent = xSemaphoreCreateBinary();
    esp_lcd_panel_io_handle_t io;
    esp_lcd_panel_io_spi_config_t io_config = {
        .cs_gpio_num = PIN_LCD_CS, .dc_gpio_num = PIN_LCD_DC, .spi_mode = 3, .pclk_hz = 80 * 1000 * 1000,
        .trans_queue_depth = 10, .lcd_cmd_bits = 8, .lcd_param_bits = 8,
        .on_color_trans_done = on_sent,
    };
    ESP_ERROR_CHECK(esp_lcd_new_panel_io_spi((esp_lcd_spi_bus_handle_t)SPI2_HOST, &io_config, &io));

    esp_lcd_panel_dev_config_t panel_config = {
        .reset_gpio_num = PIN_LCD_RST, .rgb_ele_order = LCD_RGB_ELEMENT_ORDER_RGB, .bits_per_pixel = 16,
    };
    ESP_ERROR_CHECK(esp_lcd_new_panel_st7789(io, &panel_config, &panel));
    ESP_ERROR_CHECK(esp_lcd_panel_reset(panel));
    ESP_ERROR_CHECK(esp_lcd_panel_init(panel));
    ESP_ERROR_CHECK(esp_lcd_panel_invert_color(panel, LCD_INVERT));
    gfx_turn(turn);

    fb = heap_caps_calloc(LCD_W * LCD_H, 2, MALLOC_CAP_DMA | MALLOC_CAP_INTERNAL);
    if (!fb) {
        ESP_LOGE(TAG, "no memory for the frame buffer");
        abort();
    }
    gfx_flush(0, LCD_H);
    ESP_ERROR_CHECK(esp_lcd_panel_disp_on_off(panel, true));
    gfx_backlight(100);
    ESP_LOGI(TAG, "display ready: %dx%d", LCD_W, LCD_H);
}

void gfx_turn(int turn) {
    // The ST7789 has 320 rows and the panel shows the first 240: read from the other end, the picture starts 80 in.
    static const struct {
        bool swap, mirror_x, mirror_y;
        int gap_x, gap_y;
    } turns[4] = {{false, false, false, 0, 0}, {true, true, false, 0, 0}, {false, true, true, 0, 80}, {true, false, true, 80, 0}};
    ESP_ERROR_CHECK(esp_lcd_panel_swap_xy(panel, turns[turn].swap));
    ESP_ERROR_CHECK(esp_lcd_panel_mirror(panel, turns[turn].mirror_x, turns[turn].mirror_y));
    ESP_ERROR_CHECK(esp_lcd_panel_set_gap(panel, turns[turn].gap_x, turns[turn].gap_y));
}

void gfx_backlight(int percent) {
    if (percent < 0) percent = 0;
    if (percent > 100) percent = 100;
    ledc_set_duty(LEDC_LOW_SPEED_MODE, LEDC_CHANNEL_0, (uint32_t)(1023 * percent / 100));
    ledc_update_duty(LEDC_LOW_SPEED_MODE, LEDC_CHANNEL_0);
}

void gfx_off(void) {
    esp_lcd_panel_disp_on_off(panel, false);
    ledc_stop(LEDC_LOW_SPEED_MODE, LEDC_CHANNEL_0, 0);
    // Held low while the chip sleeps, or the pin would float and the light come on.
    gpio_hold_en(PIN_LCD_BL);
    gpio_deep_sleep_hold_en();
}

uint16_t *gfx_canvas(void) { return fb; }

void gfx_flush(int from, int to) {
    // The panel takes its colours big endian; swapped two pixels at a time. Every row is drawn anew before it is sent, so nothing is swapped back.
    uint32_t *two = (uint32_t *)(fb + from * LCD_W);
    for (int i = 0; i < LCD_W * (to - from) / 2; i++) two[i] = (two[i] & 0x00FF00FF) << 8 | (two[i] >> 8 & 0x00FF00FF);
    ESP_ERROR_CHECK(esp_lcd_panel_draw_bitmap(panel, 0, from, LCD_W, to, fb + from * LCD_W));
    xSemaphoreTake(sent, pdMS_TO_TICKS(1000));
}
