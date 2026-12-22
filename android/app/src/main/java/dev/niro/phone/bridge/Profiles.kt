// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone.bridge

import dev.niro.phone.bridge.IslandSettings.Feature
import dev.niro.phone.bridge.IslandSettings.Feature.*

/**
 * A way of using the phone, chosen by hand: what it turns off over the person's own switches (it never turns
 * one on), whether notifications show only the app's name, and whether the empty pill stays. Calls and
 * timers (an alarm is one) are never turned off, except where it says so here.
 */
enum class Profile(val title: String, val about: String, val off: Set<Feature> = emptySet(), val hideContent: Boolean = false, val idle: Boolean = true) {
    DEFAULT("Default", "Everything you have turned on."),
    WORK("Work", "No music, downloads or charging.", setOf(MUSIC, PROGRESS, CHARGING)),
    GAMING("Gaming", "Calls and timers only.", setOf(WATER, STAND, STEPS, ALERTS, DELIVERY, DEVICES, MUSIC, PROGRESS, CHARGING, NAVIGATION, OTP, LINKS, PHONES, TRACKING, DIRECTIONS)),
    DRIVING("Driving", "Calls, routes and music; no notifications.", setOf(WATER, STAND, STEPS, ALERTS, PROGRESS, CHARGING, OTP, LINKS, PHONES, TRACKING, DIRECTIONS)),
    SLEEP("Sleep", "Calls and timers only, and no empty pill.", setOf(WATER, STAND, STEPS, ALERTS, DELIVERY, DEVICES, MUSIC, PROGRESS, CHARGING, NAVIGATION, OTP, LINKS, PHONES, TRACKING, DIRECTIONS), idle = false),
    PRIVACY("Privacy", "Notifications show only the app's name, with no buttons.", hideContent = true),
    BATTERY("Battery saver", "No music, downloads or charging, and no empty pill.", setOf(MUSIC, PROGRESS, CHARGING), idle = false);

    companion object {
        /** [chosen], or [SLEEP] while the nights are kept quiet: from 22:00 to 06:00. */
        fun at(hour: Int, quietNights: Boolean, chosen: Profile) = if (quietNights && (hour >= 22 || hour < 6)) SLEEP else chosen

        fun named(name: String?) = entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}
