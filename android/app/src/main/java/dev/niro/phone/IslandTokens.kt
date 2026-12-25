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
    /** An open card over blurred glass: how much of [EXPANDED] lies on it (enough for white words over a white app). */
    const val GLASS = 0.78f
    /** Words on an open card, lighter than [TEXT_2] and [TEXT_3]: what is behind the glass may be bright. */
    const val GLASS_TEXT_2 = 0xFFD2D2D8.toInt()
    const val GLASS_TEXT_3 = 0xFFC4C4CC.toInt()
    /** A button or a row on the glass. */
    const val CONTROL = 0x24FFFFFF
    const val ELEVATED = 0xFF18181B.toInt()
    const val TEXT = 0xFFFFFFFF.toInt()
    const val TEXT_2 = 0xFFA1A1AA.toInt()
    const val TEXT_3 = 0xFF71717A.toInt()
    /** What is left of a line that fills up. */
    const val TRACK = 0x2EFFFFFF
    const val DIVIDER = 0x14FFFFFF
    // Niro's own four, as light as each other on black so none shouts: mint, honey, crimson (further from the ember below), ice.
    const val SUCCESS = 0xFF52CFA0.toInt()
    const val WARNING = 0xFFFFBE5C.toInt()
    const val ERROR = 0xFFFF4D5E.toInt()
    const val INFO = 0xFF8DC6F5.toInt()
    /** [SUCCESS] behind a white picture (answering a call): dark enough to read it. */
    const val ANSWER = 0xFF1E9E69.toInt()
    /** Niro's red, light enough to be read on black: where a thing needs a colour and has none of its own (a cover's, a charge's green). */
    const val ACCENT = 0xFFFF6B47.toInt()

    /** An app's own colour, light enough to read on the black island; [none] when it has none. */
    fun onDark(color: Int, none: Int): Int {
        if (color == 0) return none
        val hsv = FloatArray(3).also { android.graphics.Color.colorToHSV(color, it) }
        hsv[1] = hsv[1].coerceAtMost(0.75f); hsv[2] = hsv[2].coerceAtLeast(0.85f)
        return android.graphics.Color.HSVToColor(hsv)
    }

    /** The settings screens, following the phone's dark or light theme. */
    class Theme(val background: Int, val surface: Int, val elevated: Int, val text: Int, val text2: Int, val divider: Int)
    val DARK = Theme(0xFF141418.toInt(), 0xFF2A2A2E.toInt(), 0xFF3A3A3F.toInt(), 0xFFFFFFFF.toInt(), 0xFFA8A8AE.toInt(), 0x14FFFFFF)
    val LIGHT = Theme(0xFFF5F5F7.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt(), 0xFF171719.toInt(), 0xFF66666B.toInt(), 0x14000000)

    // Corners.
    const val RADIUS_CONTROL = 12
    const val RADIUS_ART = 8
    const val RADIUS_GROUP = 20
    const val RADIUS_EXPANDED = 28
}
