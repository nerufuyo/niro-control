#!/bin/bash
# Builds and runs mic_test.c, for a microphone on the left slot (the board's) and one on the right.
# Needs ESP-IDF (IDF_PATH, default ~/esp/esp-idf) and gcc.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
IDF="${IDF_PATH:-$HOME/esp/esp-idf}/components"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
touch "$OUT/sdkconfig.h"  # the settings come from the command line
for right in 0 1; do
    gcc -O2 -w -o "$OUT/mic_test" "$HERE/mic_test.c" "$HERE/../../main/mic.c" \
        -DCONFIG_IDF_TARGET_ESP32S3=1 -DCONFIG_NIRO_MIC_SHIFT=14 -DCONFIG_NIRO_MIC_RIGHT=$right -I"$OUT" -I"$HERE/../../main" \
        -I"$IDF/esp_driver_i2s/include" -I"$IDF/hal/include" -I"$IDF/hal/esp32s3/include" -I"$IDF/soc/include" \
        -I"$IDF/soc/esp32s3/include" -I"$IDF/esp_common/include" -I"$IDF/esp_hw_support/include" -I"$IDF/esp_rom/include" -I"$HERE/stub"
    "$OUT/mic_test"
done
