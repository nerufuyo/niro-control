// The Niro Device: an assistant with a screen and three buttons that pairs with one user's Niro by a code and then
// shows its notifications. See docs/device-protocol.md, docs/device-hardware.md.
#include <stdio.h>
#include <math.h>
#include <string.h>

#include "board.h"
#include "battery.h"
#include "buttons.h"
#include "cJSON.h"
#include "console.h"
#include "esp_app_desc.h"
#include "esp_log.h"
#include "esp_mac.h"
#include "esp_ota_ops.h"
#include "esp_system.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "driver/gpio.h"
#include "freertos/task.h"
#include "gfx.h"
#include "hw.h"
#include "link.h"
#include "adpcm.h"
#include "mic.h"
#include "spk.h"
#include "lwip/sockets.h"
#include "net.h"
#include "pair.h"
#include "store.h"
#include "ui.h"
#include "update.h"

static const char *TAG = "niro";
#define FIRMWARE "0.8.1"

static QueueHandle_t buttons;
static bool wake_on;          // the daemon wants the microphone sent, to wait for "Momo Niro" (its `config` says so)
static int64_t think_until;   // a question was asked and no answer has come: give up on it at this time
static char device_id[18];    // the MAC, as the daemon is told it
static char device_name[24];  // "Niro Device 9D34"
static char firmware[24];     // "0.3.0 a5923ae5": the version and the build, so the computer can tell two builds apart
static int64_t trial_until;   // new firmware has until then to connect, or the one before it comes back; 0 when it is not on trial

static int64_t now_ms(void) { return esp_timer_get_time() / 1000; }

static void sleep_ms(int ms) { vTaskDelay(pdMS_TO_TICKS(ms)); }

static bool next_button(button_event_t *event, int wait_ms) { return xQueueReceive(buttons, event, pdMS_TO_TICKS(wait_ms)) == pdTRUE; }

/** Tries the code on the daemon that has one open, and says how it went. */
static void run_pairing(const char *code) {
    ui_mood(FACE_SEARCHING, "Looking for your PC");
    daemon_t daemon;
    bool found = false;
    for (int attempt = 0; attempt < 4 && !found; attempt++) found = net_find_daemon(NULL, true, &daemon);
    if (!found) {
        ui_mood(FACE_SAD, "No PC is pairing now");
        sleep_ms(4000);
        return;
    }
    int fd = net_connect(&daemon);
    if (fd < 0) {
        ui_mood(FACE_SAD, "Can’t reach your PC");
        sleep_ms(3000);
        return;
    }
    ui_mood(FACE_THINKING, "Allow it on your PC");
    uint8_t daemon_id[16], key[32];
    pair_result_t result = pair_with_daemon(fd, code, device_id, device_name, daemon_id, key);
    close(fd);
    switch (result) {
    case PAIR_OK:
        store_set_pairing(daemon_id, key);
        ui_mood(FACE_HAPPY, "Paired");
        break;
    case PAIR_CODE: ui_mood(FACE_SAD, "Wrong code"); break;
    case PAIR_DENIED: ui_mood(FACE_SAD, "Not allowed"); break;
    case PAIR_NETWORK: ui_mood(FACE_SAD, "Can’t reach your PC"); break;
    default: ui_mood(FACE_SAD, "Pairing failed"); break;
    }
    sleep_ms(2500);
}

/** Six digits typed with the buttons: up and down change one, BOOT moves on, a long BOOT gives up. */
static void enter_code(void) {
    xQueueReset(buttons);
    uint8_t digits[6] = {0};
    int cursor = 0;
    for (;;) {
        ui_code_entry(digits, cursor);
        button_event_t event;
        if (!next_button(&event, 60000)) return;
        if (event.kind == PRESS_LONG && event.id == BTN_BOOT) return;
        if (event.kind != PRESS_SHORT) continue;
        if (event.id == BTN_UP) digits[cursor] = (digits[cursor] + 1) % 10;
        else if (event.id == BTN_DOWN) digits[cursor] = (digits[cursor] + 9) % 10;
        else if (++cursor == 6) {
            char code[7];
            for (int i = 0; i < 6; i++) code[i] = (char)('0' + digits[i]);
            code[6] = 0;
            run_pairing(code);
            return;
        }
    }
}

static void unpaired(void) {
    ui_mood(FACE_CURIOUS, "Press BOOT to pair");
    button_event_t event;
    if (next_button(&event, 1000) && event.id == BTN_BOOT && event.kind == PRESS_SHORT) enter_code();
}

/** The mood a `face` message names, or -1. */
static int face_in(const char *json) {
    cJSON *msg = cJSON_Parse(json);
    const cJSON *name = msg ? cJSON_GetObjectItem(msg, "name") : NULL;
    int found = cJSON_IsString(name) ? face_from_name(name->valuestring) : -1;
    cJSON_Delete(msg);
    return found;
}

/** What the user set on the device's page in Island. */
static void config_in(const char *json) {
    cJSON *msg = cJSON_Parse(json);
    const cJSON *volume = msg ? cJSON_GetObjectItem(msg, "volume") : NULL;
    const cJSON *brightness = msg ? cJSON_GetObjectItem(msg, "brightness") : NULL;
    if (cJSON_IsNumber(volume)) spk_set_volume(volume->valueint);
    if (cJSON_IsNumber(brightness)) ui_brightness(brightness->valueint);
    // A daemon from before the keyword says nothing of it: the microphone is then only for the button.
    const cJSON *wake = msg ? cJSON_GetObjectItem(msg, "wake") : NULL;
    wake_on = cJSON_IsTrue(wake);
    // Nor of these, one from before 0.5.0: they stay as they are.
    const cJSON *after = cJSON_GetObjectItem(msg, "dim_after_s"), *to = cJSON_GetObjectItem(msg, "dim_to"), *page = cJSON_GetObjectItem(msg, "page_s");
    if (cJSON_IsNumber(after) && cJSON_IsNumber(to) && cJSON_IsNumber(page)) ui_idle(after->valueint, to->valueint, page->valueint);
    const cJSON *turn = cJSON_GetObjectItem(msg, "turn");
    if (cJSON_IsNumber(turn) && turn->valueint >= 0 && turn->valueint < 4 && turn->valueint != store_get_turn()) {
        store_set_turn(turn->valueint);
        ui_turn(turn->valueint);
    }
    ESP_LOGI(TAG, "settings: %s", json);
    cJSON_Delete(msg);
}

/** How the mascot greets a notification: its mood and a few words, by what it is about and whether it is urgent. */
static void greet(const char *json) {
    cJSON *msg = cJSON_Parse(json);
    const cJSON *kind = msg ? cJSON_GetObjectItem(msg, "kind") : NULL;
    const char *k = cJSON_IsString(kind) ? kind->valuestring : "";
    bool urgent = cJSON_IsTrue(msg ? cJSON_GetObjectItem(msg, "urgent") : NULL);
    if (!strcmp(k, "agent")) ui_mood(urgent ? FACE_ALERT : FACE_HAPPY, urgent ? "An AI needs you" : "An AI is done");
    else if (!strcmp(k, "reminder")) ui_mood(FACE_ALERT, "Reminder");
    else if (!strcmp(k, "meeting")) ui_mood(FACE_ALERT, "Meeting soon");
    else if (!strcmp(k, "battery")) ui_mood(urgent ? FACE_SAD : FACE_LOVE, urgent ? "PC battery low" : "PC is charged");
    else ui_mood(urgent ? FACE_ALERT : FACE_HAPPY, urgent ? "Look at this" : "Something new");
    cJSON_Delete(msg);
}

static void words(char *out, size_t cap, const cJSON *msg, const char *key) {
    const cJSON *v = cJSON_GetObjectItem(msg, key);
    strlcpy(out, cJSON_IsString(v) ? v->valuestring : "", cap);
}

/** A `notify` message in `out`; true when it is to be shown, false when it was told before and is only for the page of AI sessions. */
static bool notification_in(const char *json, told_t *out) {
    cJSON *msg = cJSON_Parse(json);
    if (!msg) return false;
    const cJSON *id = cJSON_GetObjectItem(msg, "id"), *ago = cJSON_GetObjectItem(msg, "ago");
    memset(out, 0, sizeof *out);
    out->id = cJSON_IsNumber(id) ? (uint32_t)(uint64_t)id->valuedouble : 0;
    out->at_ms = now_ms() - (cJSON_IsNumber(ago) ? (int64_t)ago->valuedouble * 1000 : 0);
    out->urgent = cJSON_IsTrue(cJSON_GetObjectItem(msg, "urgent"));
    words(out->kind, sizeof out->kind, msg, "kind");
    words(out->from, sizeof out->from, msg, "from");
    words(out->title, sizeof out->title, msg, "title");
    words(out->body, sizeof out->body, msg, "body");
    bool show = !cJSON_IsNumber(ago);
    cJSON_Delete(msg);
    return show;
}

/** What the daemon sent: 1 a notification, 2 goodbye, 3 a face, 4 an answer, 5 the end of speech, 6 the settings, 7 new firmware, 8 what the pages show, 0 anything else. */
static int kind_of(const char *json) {
    cJSON *msg = cJSON_Parse(json);
    const cJSON *t = msg ? cJSON_GetObjectItem(msg, "t") : NULL;
    int kind = 0;
    if (cJSON_IsString(t)) kind = !strcmp(t->valuestring, "notify") ? 1 : !strcmp(t->valuestring, "bye") ? 2 : !strcmp(t->valuestring, "face") ? 3 : !strcmp(t->valuestring, "answer") ? 4 : !strcmp(t->valuestring, "audio.end") ? 5 : !strcmp(t->valuestring, "config") ? 6 : !strcmp(t->valuestring, "update") ? 7 : !strcmp(t->valuestring, "info") ? 8 : !strcmp(t->valuestring, "computer") ? 9 : !strcmp(t->valuestring, "lyric") ? 10 : 0;
    cJSON_Delete(msg);
    return kind;
}

/** How loud a stretch of sound is, 0 to about 1 for a voice close by. */
static float loudness(const int16_t *pcm, int n) {
    int64_t sum = 0;
    for (int i = 0; i < n; i++) sum += (int32_t)pcm[i] * pcm[i];
    return sqrtf((float)(sum / n)) / 2500.f;
}

/** Holding UP asks a question: the microphone's audio goes to the daemon until the button is let go (or 15 seconds).
 * 0 when it went well, -1 when the connection failed. */
static int talk(link_t *link) {
    if (mic_init() != 0 || mic_start() != 0) {
        ui_mood(FACE_SAD, "No microphone");
        sleep_ms(2000);
        return 0;
    }
    ui_mood(FACE_LISTENING, NULL);  // the sound bars under the face say it
    if (link_send(link, "{\"t\":\"listen.start\",\"lang\":\"\",\"codec\":\"adpcm\",\"rate\":16000}") != 0) {
        mic_stop();
        return -1;
    }
    int64_t began = now_ms();
    int rc = 0;
    int16_t pcm[320];  // 20 ms
    uint8_t packed[3 + 160];
    adpcm_t coder = {0, 0};
    while (gpio_get_level(PIN_BTN_UP) == 0 && now_ms() - began < 15000) {
        int n = mic_read(pcm, 320, 100);
        if (n > 0) ui_level(loudness(pcm, n));
        if (n > 0 && link_send_audio(link, packed, adpcm_encode(&coder, pcm, (size_t)n, packed)) != 0) {
            rc = -1;
            break;
        }
    }
    mic_stop();
    if (rc == 0 && link_send(link, "{\"t\":\"listen.stop\"}") != 0) rc = -1;
    ui_mood(FACE_THINKING, "Thinking");
    think_until = now_ms() + 30000;
    xQueueReset(buttons);
    return rc;
}

/** The words of an `answer`, copied into `out`; false when it has none. */
static bool answer_in(const char *json, char *out, size_t cap) {
    cJSON *msg = cJSON_Parse(json);
    const cJSON *text = msg ? cJSON_GetObjectItem(msg, "text") : NULL;
    bool ok = cJSON_IsString(text) && text->valuestring[0];
    if (ok) snprintf(out, cap, "%s", text->valuestring);
    cJSON_Delete(msg);
    return ok;
}

/** Tells the screen how the device is doing. */
static void show_status(void) { ui_status(net_rssi(), battery_percent(), battery_charging(), wake_on); }

/** Connects to the paired daemon and serves the connection until it ends. */
static void serve(const uint8_t daemon_id[16], const uint8_t key[32]) {
    static int refused;  // in a row; a daemon that no longer knows us gives no answer
    char id_hex[33];
    niro_hex_encode(daemon_id, 16, id_hex);
    daemon_t daemon;
    int fd = -1;
    if (net_find_daemon(id_hex, false, &daemon)) fd = net_connect(&daemon);
    link_t link;
    if (fd < 0 || link_open(&link, fd, key, device_id) != 0) {
        if (fd >= 0) {
            close(fd);
            refused++;
        }
        if (refused >= 4) {
            ui_mood(FACE_SAD, "Hold BOOT: forget PC");
            button_event_t event;
            if (next_button(&event, 5000) && event.id == BTN_BOOT && event.kind == PRESS_LONG) {
                store_clear_pairing();
                refused = 0;
            }
        } else {
            ui_mood(FACE_SAD, "Your PC is away");
            sleep_ms(5000);
        }
        return;
    }
    refused = 0;
    ESP_LOGI(TAG, "connected");
    if (trial_until) {
        // It can be reached, so it can be updated again: this firmware stays.
        esp_ota_mark_app_valid_cancel_rollback();
        trial_until = 0;
    }
    ui_mood(FACE_HAPPY, "Connected");
    int64_t connected_at = now_ms();

    int64_t last_ping = 0, last_status = -30000, shown_until = 0;
    bool notifying = false, answering = false;
    int64_t up_since = 0;
    char answer[1100];
    int page = 0, pages = 1;
    // Waiting for the keyword: the microphone goes to the daemon, which listens for "Momo Niro". It is not sent while the
    // speaker is talking (or the device would hear itself), nor while the button is asking.
    bool streaming = false, mic_ok = true;
    int64_t mute_until = 0, last_hud = 0;
    wake_on = false;
    think_until = 0;
    for (;;) {
        int64_t now = now_ms();
        if (now - last_hud >= 2000) {
            show_status();
            last_hud = now;
        }
        if (think_until && now > think_until) {
            think_until = 0;
            ui_mood(FACE_CURIOUS, "No answer");
            connected_at = now - 1000;  // calm again in a few seconds
        }
        bool want = wake_on && mic_ok && now >= mute_until && ui_heat() < HEAT_HOT;
        if (want && !streaming) {
            if (mic_init() == 0 && mic_start() == 0 &&
                link_send(&link, "{\"t\":\"listen.start\",\"lang\":\"\",\"codec\":\"adpcm\",\"rate\":16000,\"mode\":\"wake\"}") == 0) {
                streaming = true;
                show_status();
            } else {
                mic_stop();
                mic_ok = false;
            }
        } else if (!want && streaming) {
            mic_stop();
            streaming = false;
            show_status();
            if (link_send(&link, "{\"t\":\"listen.stop\"}") != 0) break;
        }
        if (streaming) {
            int16_t room[320];  // 20 ms
            int n = mic_read(room, 320, 30);
            if (n > 0) {
                ui_level(loudness(room, n));
                uint8_t packed[3 + 160];
                static adpcm_t room_coder;
                if (link_send_audio(&link, packed, adpcm_encode(&room_coder, room, (size_t)n, packed)) != 0) break;
            }
        }
        if (connected_at && now - connected_at > 4000) {
            connected_at = 0;
            if (!notifying) ui_mood(FACE_IDLE, NULL);
        }
        if (now - last_ping >= 15000) {
            if (link_send(&link, "{\"t\":\"ping\"}") != 0) break;
            last_ping = now;
        }
        if (now - last_status >= 30000) {
            char status[160];
            // 255 says the battery could not be read.
            snprintf(status, sizeof status, "{\"t\":\"status\",\"battery\":%u,\"charging\":%s,\"temp_c\":%.1f,\"rssi\":%d,\"fw\":\"%s\"}",
                     battery_percent(), battery_charging() ? "true" : "false", hw_chip_c(), net_rssi(), firmware);
            if (link_send(&link, status) != 0) break;
            last_status = now;
        }
        // UP held for a moment is a question; a slow tap is not.
        if (gpio_get_level(PIN_BTN_UP) == 0) {
            if (!up_since) up_since = now;
            else if (now - up_since >= 450) {
                ui_poke();
                notifying = answering = false;
                if (streaming) {
                    mic_stop();
                    streaming = false;
                    if (link_send(&link, "{\"t\":\"listen.stop\"}") != 0) break;
                }
                if (talk(&link) != 0) break;
                up_since = 0;
                last_ping = 0;
                continue;
            }
        } else {
            up_since = 0;
        }
        char text[LINK_PAYLOAD_MAX + 1];
        size_t len = 0;
        int got = link_recv(&link, text, sizeof text, &len, streaming ? 5 : 20);  // a button waits no longer than this
        if (got < 0) break;
        if (got == 2) {
            // A frame of speech: played as it comes, which also keeps the daemon from sending faster than it is heard.
            static int16_t speech[480];
            int n = adpcm_decode((const uint8_t *)text, len, speech, 480);
            if (n > 0 && spk_init() == 0) spk_play(speech, (size_t)n);
            mute_until = now_ms() + 1500;
            think_until = 0;
            ui_poke();
        } else if (got == 1 && len) {
            int kind = kind_of(text);
            if (kind == 2) break;
            if (kind == 5) {
                spk_stop();
                mute_until = now_ms() + 1200;  // the room is still ringing a little
            }
            if (kind == 3 || kind == 4) think_until = 0;
            if (kind == 6) config_in(text);
            if (kind == 7) {
                int updated = update_receive(&link, text, ui_update);
                if (updated < 0) break;
                if (updated) {
                    ui_mood(FACE_HAPPY, "Updated");
                    sleep_ms(1000);
                    esp_restart();
                }
                notifying = answering = false;
                ui_mood(FACE_SAD, "Update failed");
                connected_at = now_ms();  // calm again in a few seconds
            }
            if (kind == 8) ui_info(text);
            if (kind == 9) ui_computer(text);
            if (kind == 10) ui_lyric(text);
            if (kind == 3 || kind == 4) ui_poke();
            if (kind == 3) {
                int m = face_in(text);
                // "Momo Niro" was heard: what is on the screen makes room, as it does for the button.
                if (m == FACE_LISTENING || (m == FACE_THINKING && answering)) notifying = answering = false;
                if (m >= 0 && !notifying) ui_mood((face_mood_t)m, NULL);
            }
            if (kind == 4 && answer_in(text, answer, sizeof answer)) {
                page = 0;
                pages = ui_answer(answer);
                notifying = answering = true;
                shown_until = now_ms() + 120000;
            }
            if (kind == 1) {
                static told_t note;
                bool show = notification_in(text, &note);
                if (!strcmp(note.kind, "agent")) ui_told(&note);
                if (!show) continue;
                // The mascot reacts first, then the words; at once when a button is pressed.
                ui_poke();
                greet(text);
                button_event_t skip;
                next_button(&skip, 1400);
                ui_notification(&note);
                notifying = true;
                answering = false;
                shown_until = now_ms() + 30000;
            }
        }
        button_event_t event;
        while (next_button(&event, 0)) {
            ui_poke();
            if (event.id == BTN_UP) {
                if (event.kind == PRESS_SHORT) ui_next_page();  // held, it asks a question (above)
                continue;
            }
            if (!notifying && event.id == BTN_DOWN && event.kind == PRESS_SHORT && ui_older()) continue;
            if (!notifying) {
                // Nothing on the screen to close: the button is the user's, for the computer to bind (music, a timer).
                char press[80];
                snprintf(press, sizeof press, "{\"t\":\"button\",\"id\":%d,\"action\":\"%s\"}", (int)event.id, event.kind == PRESS_LONG ? "long" : "press");
                if (link_send(&link, press) != 0) break;
                continue;
            }
            if (answering && event.id == BTN_DOWN && event.kind == PRESS_SHORT && pages > 1) {
                page = (page + 1) % pages;
                ui_answer_page(page);
                continue;
            }
            notifying = answering = false;
            ui_mood(FACE_IDLE, NULL);
        }
        if (notifying && now_ms() > shown_until) {
            notifying = answering = false;
            ui_mood(FACE_IDLE, NULL);
        }
    }
    close(fd);
    ESP_LOGI(TAG, "disconnected");
    ui_mood(FACE_SAD, "Your PC is away");
    sleep_ms(3000);
}

void app_main(void) {
    store_init();
    battery_init();
    gfx_init(store_get_turn());
    uint8_t mac[6];
    esp_read_mac(mac, ESP_MAC_WIFI_STA);
    snprintf(device_id, sizeof device_id, "%02x:%02x:%02x:%02x:%02x:%02x", mac[0], mac[1], mac[2], mac[3], mac[4], mac[5]);
    snprintf(device_name, sizeof device_name, "Niro Device %02X%02X", mac[4], mac[5]);
    char build[9];
    esp_app_get_elf_sha256(build, sizeof build);
    snprintf(firmware, sizeof firmware, "%s %s", FIRMWARE, build);
    ESP_LOGI(TAG, "%s (%s) firmware %s", device_name, device_id, firmware);
    ui_start(device_name, firmware);
    ui_mood(FACE_WAKING, NULL);
    buttons = buttons_start();
    net_start();
    console_start();
    esp_ota_img_states_t state;
    if (esp_ota_get_state_partition(esp_ota_get_running_partition(), &state) == ESP_OK && state == ESP_OTA_IMG_PENDING_VERIFY)
        trial_until = now_ms() + 180000;

    for (;;) {
        if (trial_until && now_ms() > trial_until) esp_ota_mark_app_invalid_rollback_and_reboot();
        char ssid[33], pass[65] = "";
        if (!store_get_wifi(ssid, pass)) {
            ui_mood(FACE_SEARCHING, "Set Wi-Fi over USB");
            sleep_ms(2000);
            continue;
        }
        if (!net_connected()) {
            ui_mood(FACE_SEARCHING, "Joining Wi-Fi");
            sleep_ms(1500);
            continue;
        }
        uint8_t daemon_id[16], key[32];
        if (store_get_pairing(daemon_id, key)) serve(daemon_id, key);
        else unpaired();
    }
}
