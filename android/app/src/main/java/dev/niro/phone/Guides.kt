// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone

/**
 * The guides on Niro's website (site/guides/index.html), as the computers' Settings list
 * them (Guide.all in core; a test keeps the two in step). Each id is a section on that page.
 */
object Guides {
    /** [link] for a page of Niro's own; otherwise the guide's section on Nearside's site. */
    data class Guide(val id: String, val title: String, val summary: String, val link: String? = null) {
        val url get() = link ?: "https://ramiejleh.github.io/Nearside/guides/#$id" // Nearside's own guides: they apply to Niro as is
    }

    val all = listOf(
        Guide("xiaomi", "Xiaomi, Redmi and POCO phones", "Two developer switches these phones need before setup."),
        Guide("install-blocked", "If Android blocks installing Niro", "Play Protect and Advanced Protection, without Wireless debugging."),
        Guide("not-found", "If your computer can't find the phone", "Wi-Fi, Wireless debugging and networks that keep devices apart."),
        Guide("background", "Keep Niro running in the background", "So Android doesn't pause it."),
        Guide("setups", "With or without Wireless debugging", "What each way does, and how to switch without pairing again."),
        Guide("report", "Report a problem", "Save the logs and open an issue."),
    )
}
