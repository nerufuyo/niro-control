// New firmware over the paired connection: written to the slot that is not running, and started only when it is whole.
// The daemon's side is crates/island-daemon/src/device/update.rs.
#pragma once
#include "link.h"

/** Takes the image an `update` message (`json`) offers; `shown` is told the percentage as it grows. 1 when the new
 * firmware starts at the next restart, 0 when it was refused (the daemon is told why), -1 when the connection ended. */
int update_receive(link_t *link, const char *json, void (*shown)(int percent));
