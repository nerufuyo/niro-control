// The firmware's own link.c and pair.c, built for the PC and driven from the command line, so the daemon's test can
// pair and connect with them over a real socket.
//   device_sim pair  HOST PORT CODE DEVICE_ID NAME   -> "OK <daemon id hex> <device key hex>" or "FAIL <n>"
//   device_sim hello HOST PORT KEY_HEX DEVICE_ID     -> "CONNECTED", then "MSG <json>" for each message until the end; an
//                                                       update is taken by update.c: "UPDATE <result> <bytes> <sum>"
#include <arpa/inet.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/select.h>

#include "esp_random.h"
#include "adpcm.h"
#include "esp_ota_ops.h"
#include "link.h"
#include "pair.h"
#include "update.h"

static unsigned long long rng = 88172645463325252ULL;
static unsigned long long next(void) { rng ^= rng << 13; rng ^= rng >> 7; rng ^= rng << 17; return rng; }
void esp_fill_random(void *buf, size_t len) {
    FILE *f = fopen("/dev/urandom", "rb");
    if (f && fread(buf, 1, len, f) == len) { fclose(f); return; }
    if (f) fclose(f);
    unsigned char *p = buf;
    for (size_t i = 0; i < len; i++) p[i] = (unsigned char)(next() >> 24);
}
uint32_t esp_random(void) { uint32_t v; esp_fill_random(&v, sizeof v); return v; }

// The other slot of the flash. An image that ends in 0xEE is taken for a damaged one, as the real esp_ota_end would find.
static const esp_partition_t slot = {0x300000};
static size_t written;
static uint32_t sum;
static uint8_t last;
static int bootable;
const esp_partition_t *esp_ota_get_next_update_partition(const esp_partition_t *from) { (void)from; return &slot; }
esp_err_t esp_ota_begin(const esp_partition_t *p, size_t size, esp_ota_handle_t *out) { (void)p; (void)size; *out = 1; return ESP_OK; }
esp_err_t esp_ota_write(esp_ota_handle_t h, const void *data, size_t size) {
    (void)h;
    for (size_t i = 0; i < size; i++) sum = sum * 31 + (last = ((const uint8_t *)data)[i]);
    written += size;
    return ESP_OK;
}
esp_err_t esp_ota_end(esp_ota_handle_t h) { (void)h; return last == 0xEE ? ESP_FAIL : ESP_OK; }
esp_err_t esp_ota_abort(esp_ota_handle_t h) { (void)h; return ESP_OK; }
esp_err_t esp_ota_set_boot_partition(const esp_partition_t *p) { (void)p; bootable = 1; return ESP_OK; }
const char *esp_err_to_name(esp_err_t err) { return err == ESP_ERR_INVALID_SIZE ? "ESP_ERR_INVALID_SIZE" : "ESP_FAIL"; }
static void shown(int percent) { (void)percent; }

static int dial(const char *host, int port) {
    int fd = socket(AF_INET, SOCK_STREAM, 0);
    struct sockaddr_in a = {.sin_family = AF_INET, .sin_port = htons((uint16_t)port)};
    inet_pton(AF_INET, host, &a.sin_addr);
    if (connect(fd, (struct sockaddr *)&a, sizeof a) != 0) { perror("connect"); return -1; }
    return fd;
}

int main(int argc, char **argv) {
    if (argc < 6) return 2;
    int fd = dial(argv[2], atoi(argv[3]));
    if (fd < 0) return 3;
    if (!strcmp(argv[1], "pair")) {
        uint8_t daemon_id[16], key[32];
        pair_result_t r = pair_with_daemon(fd, argv[4], argv[5], argc > 6 ? argv[6] : "Sim", daemon_id, key);
        if (r != PAIR_OK) { printf("FAIL %d\n", (int)r); return 1; }
        char a[33], b[65];
        niro_hex_encode(daemon_id, 16, a);
        niro_hex_encode(key, 32, b);
        printf("OK %s %s\n", a, b);
        return 0;
    }
    uint8_t key[32];
    if (niro_hex_decode(argv[4], key, 32) != 32) return 2;
    link_t link;
    if (link_open(&link, fd, key, argv[5]) != 0) { printf("REFUSED\n"); return 1; }
    printf("CONNECTED\n"); fflush(stdout);
    link_send(&link, "{\"t\":\"status\",\"battery\":255,\"charging\":false,\"temp_c\":0.0,\"rssi\":-55,\"fw\":\"sim\"}");
    link_send(&link, "{\"t\":\"ping\"}");
    if (getenv("NIRO_SIM_TALK")) {
        // A tap on the talk button: too short to be a question, through the firmware's own audio framing.
        int16_t pcm[320] = {0};
        link_send(&link, "{\"t\":\"listen.start\",\"lang\":\"\",\"codec\":\"adpcm\",\"rate\":16000}");
        adpcm_t coder = {0, 0};
        uint8_t packed[3 + 160];
        for (int i = 0; i < 5; i++) link_send_audio(&link, packed, adpcm_encode(&coder, pcm, 320, packed));
        link_send(&link, "{\"t\":\"listen.stop\"}");
    }
    for (;;) {
        char text[LINK_PAYLOAD_MAX + 1]; size_t len = 0;
        int got = link_recv(&link, text, sizeof text, &len, 8000);
        if (got < 0) { printf("END\n"); return 0; }
        if (got == 2) { int16_t pcm[480]; printf("AUDIO %d\n", adpcm_decode((const uint8_t *)text, len, pcm, 480)); fflush(stdout); }
        if (got == 1 && strstr(text, "\"t\":\"update\"")) {
            int result = update_receive(&link, text, shown);
            printf("UPDATE %d %zu %u %s\n", result, written, sum, bootable ? "starts" : "stays");
            fflush(stdout);
            if (result) return 0;
            continue;
        }
        if (got == 1 && len) { printf("MSG %s\n", text); fflush(stdout); }
        if (got == 0) { printf("IDLE\n"); return 0; }
    }
}
