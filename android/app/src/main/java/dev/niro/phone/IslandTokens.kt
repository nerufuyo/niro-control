// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 Niro Control contributors.
package dev.niro.phone

/**
 * The island's and its settings' colours and sizes, in one place: the overlay, its settings screens and the
 * samples take them from here and nowhere else. Sizes are in dp.
 */
object IslandTokens {
    // The island, always dark whatever the phone's theme: it continues the camera.
    const val ISLAND = 0xFF000000.toInt()
    const val EXPANDED = 0xFF0C0C0E.toInt()
    const val ELEVATED = 0xFF18181B.toInt()
    const val TEXT = 0xFFFFFFFF.toInt()
    const val TEXT_2 = 0xFFA1A1AA.toInt()
    const val TEXT_3 = 0xFF71717A.toInt()
    const val DIVIDER = 0x14FFFFFF
    const val SUCCESS = 0xFF30D158.toInt()
    const val WARNING = 0xFFFF9F0A.toInt()
    const val ERROR = 0xFFFF453A.toInt()
    const val INFO = 0xFF64A8FF.toInt()
    /** The one accent, where a thing needs one and has none of its own (a cover's colour, a charge's green). */
    const val ACCENT = 0xFF6C9CFF.toInt()

    /** The settings screens, following the phone's dark or light theme. */
    class Theme(val background: Int, val surface: Int, val elevated: Int, val text: Int, val text2: Int, val divider: Int)
    val DARK = Theme(0xFF000000.toInt(), 0xFF111113.toInt(), 0xFF1B1B1E.toInt(), 0xFFF5F5F7.toInt(), 0xFF929297.toInt(), 0x1FFFFFFF)
    val LIGHT = Theme(0xFFF5F5F7.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt(), 0xFF171719.toInt(), 0xFF737378.toInt(), 0x1F000000)

    // Corners.
    const val RADIUS_CONTROL = 12
    const val RADIUS_ART = 8
    const val RADIUS_GROUP = 20
    const val RADIUS_EXPANDED = 28
}
