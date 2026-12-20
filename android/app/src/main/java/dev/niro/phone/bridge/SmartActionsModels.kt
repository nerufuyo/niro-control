// SPDX-License-Identifier: Apache-2.0
// Adapted from HyperBridge (https://github.com/D4vidDf/HyperBridge), Copyright D4vidDf, Apache License 2.0
// (android/LICENSES/Apache-2.0.txt). Changed by Niro Control, 2026: only the types and config Niro uses (no per-app overrides).
package dev.niro.phone.bridge

/** Kinds of actionable content Smart Actions can pull out of notification text. */
enum class SmartActionType { OTP, TRACKING, NAVIGATION, URL, PHONE }

/**
 * One extracted entity plus the target its button acts on.
 *
 * - OTP: [value] = digits only, [target] = the same digits (copied to the clipboard)
 * - URL: [value] = the text as written, [target] = absolute URL (https:// prepended when missing)
 * - PHONE: [value] = the number as written, [target] = dialable number (`+34612345678`)
 * - TRACKING: [value] = tracking id, [target] = carrier tracking page URL, [carrier] = human name
 * - NAVIGATION: [value] = the address or map link as written, [target] = what to open: the map link
 *   itself (so the owning app handles it) or a `geo:0,0?q=` search for a street address
 */
data class SmartAction(
    val type: SmartActionType,
    val value: String,
    val target: String,
    val carrier: String? = null
)

/** Which kinds Smart Actions look for. Off by default: no text is scanned while [enabled] is false. */
data class SmartActionsConfig(
    val enabled: Boolean = false,
    val otp: Boolean = true,
    val url: Boolean = true,
    val phone: Boolean = true,
    val tracking: Boolean = true,
    val navigation: Boolean = true,
)
