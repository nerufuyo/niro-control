// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone

/**
 * Names that differ between the released app (dev.niro.phone) and debug builds ("Niro Dev",
 * dev.niro.phone.dev), so both install side by side, each with its own helper and sockets. The
 * computer's side is core/Sources/NiroCore/Flavor.swift; the two must agree.
 */
object Ids {
    const val PACKAGE = BuildConfig.APPLICATION_ID
    private val suffix = if (PACKAGE.endsWith(".dev")) "-dev" else ""
    val HELPER = "niro-helper$suffix"
    val DISPLAY = "niro-display$suffix"

    /** Either build: neither lists itself, or the other, as a phone app. */
    fun isNiro(pkg: String?) = pkg == "dev.niro.phone" || pkg == "dev.niro.phone.dev"
}
