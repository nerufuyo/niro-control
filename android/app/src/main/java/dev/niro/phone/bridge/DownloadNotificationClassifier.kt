// SPDX-License-Identifier: Apache-2.0
// Adapted from HyperBridge (https://github.com/D4vidDf/HyperBridge), Copyright D4vidDf, Apache License 2.0
// (android/LICENSES/Apache-2.0.txt). Changed by Niro Control, 2026: package, the system updater's package name inlined,
// and a notification without a progress bar counts only while it is ongoing and has a percentage.
package dev.niro.phone.bridge

/**
 * Decides whether a notification is a download and whether it carries progress.
 *
 * There are two kinds of download evidence, and they are not worth the same:
 *  - the **package** looks like an app that downloads things (a browser, a store, an installer).
 *    That is only a hint: those apps post plenty of notifications that are not downloads.
 *  - the **notification itself** says so: a download/install channel, or a download word in its
 *    title/text.
 *
 * Both are only words, and everyday ones: a notification with no progress extras counts as progress
 * only when it is ongoing *and* has a percentage in its text. A chat's "Udah transfer 50% ya" is not
 * ongoing, and "USB file transfer turned on" says no percentage.
 *
 * Pure Kotlin so it can be unit-tested without an Android runtime.
 */
object DownloadNotificationClassifier {
    /** The system updater app of Xiaomi phones (upstream's SystemUpdaterClassifier). */
    private const val SYSTEM_UPDATER = "com.android.updater"


    data class Signals(
        val packageName: String,
        val channelId: String? = null,
        val title: String = "",
        val text: String = "",
        val subText: String = "",
        val infoText: String = "",
        val progressMax: Int = 0,
        val isIndeterminate: Boolean = false,
        val isOngoing: Boolean = false,
        val textPercent: Int? = null
    )

    private val DOWNLOAD_PACKAGE_HINTS = listOf(
        "download", "downloader", "chrome", "browser", "firefox", "market", "vending",
        "play.store", "playstore", "store", "fdroid", "samsungapps", "mipicks", "venezia",
        "packageinstaller", "installer", "gms"
    )

    private val DOWNLOAD_CHANNEL_HINTS = listOf("download", "install")

    private val DOWNLOAD_KEYWORDS = listOf(
        // English
        "download", "install", "update", "updat", "upload", "transfer",
        // Spanish / Portuguese / Italian / French
        "descarg", "baix", "telecharg", "instal", "actuali", "carg", "subi", "transf",
        // German
        "laden", "gelad", "aktualis",
        // Polish
        "pobier", "pobran", "aktual",
        // Russian / Ukrainian
        "скач", "загруз", "устан", "обнов"
    )

    /** The app is one that usually downloads or installs things. A hint, not proof. */
    fun isDownloadPackage(packageName: String): Boolean {
        val pkg = packageName.lowercase()
        return pkg == SYSTEM_UPDATER || DOWNLOAD_PACKAGE_HINTS.any { pkg.contains(it) }
    }

    /** The notification itself reads as a download: its channel, or a word in its content. */
    fun hasDownloadContent(signals: Signals): Boolean {
        val channelId = signals.channelId?.lowercase().orEmpty()
        if (DOWNLOAD_CHANNEL_HINTS.any { channelId.contains(it) }) return true
        val fields = listOf(signals.title, signals.text, signals.subText, signals.infoText).map { it.lowercase() }
        return DOWNLOAD_KEYWORDS.any { keyword -> fields.any { it.contains(keyword) } }
    }

    /** Picks the DOWNLOAD layout over the generic PROGRESS one. */
    fun isDownload(signals: Signals): Boolean =
        isDownloadPackage(signals.packageName) || hasDownloadContent(signals)

    fun hasProgress(signals: Signals): Boolean =
        signals.progressMax > 0 ||
            signals.isIndeterminate ||
            // The system updater needs no percentage: its package is matched exactly, so it is not a guess.
            (signals.isOngoing && (signals.packageName.lowercase() == SYSTEM_UPDATER || (signals.textPercent != null && isDownload(signals))))
}
