// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * Android draws the status bar's icons over every app's window but one kind: that of an accessibility service
 * the person turned on. This is that service and nothing more. It asks for no events and no screen content
 * (res/xml/island_on_top.xml); [IslandOverlay] puts its window through it. Optional: without it the icons show through.
 */
class IslandOnTop : AccessibilityService() {
    companion object {
        /** Set while the person has it on. Main thread. */
        var instance: IslandOnTop? = null
            private set
    }

    override fun onServiceConnected() {
        instance = this
        NotificationMirror.instance?.redrawIsland()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        NotificationMirror.instance?.redrawIsland()
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit
}
