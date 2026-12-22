// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone.direct

import org.junit.Assert.assertEquals
import org.junit.Test

class RelayTest {
    /** The relay (crates/niro-relay) and the computer (crates/niro-phone) make the same. */
    @Test fun aProofIsTheRelays() = assertEquals("20fc1746fa401cb83c25e280f77896c28eef6fb0b6d0469ab3b2c134d788f4a2",
        DirectRelay.proof("test-token-0123456789", "niro-relay 2 dial 0123456789abcdef0123456789abcdef", "00112233445566778899aabbccddeeff"))
}
