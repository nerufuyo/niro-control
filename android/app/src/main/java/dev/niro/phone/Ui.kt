// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2027 Niro Control contributors.
package dev.niro.phone

import android.animation.ValueAnimator

/**
 * The sizes of the app's own screens, in one place; their colours are in res/values/colors.xml, and in values-night for a
 * phone set to dark. (The island over other apps has its own: [IslandTokens].)
 */
object Ui {
    // Words, in sp: a page's name, a part of it, a thing, what is said of it, what only goes with it.
    const val TITLE = 24f
    const val HEAD = 18f
    const val NAME = 16f
    const val BODY = 14.5f
    const val SMALL = 13f

    // Steps and corners, in dp: in from the page's edge, between two things, a card.
    const val EDGE = 16
    const val GAP = 12
    const val CORNER = 14

    /** False while the phone's own animations are off: then nothing here moves either. */
    val moves get() = ValueAnimator.areAnimatorsEnabled()
}
