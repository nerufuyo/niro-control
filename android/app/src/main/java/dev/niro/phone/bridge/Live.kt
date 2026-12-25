// SPDX-License-Identifier: Apache-2.0
// Adapted from HyperBridge (https://github.com/D4vidDf/HyperBridge), Copyright D4vidDf, Apache License 2.0
// (android/LICENSES/Apache-2.0.txt). Changed by Niro Control, 2026: the rules of detectNotificationType and
// the progress and navigation parsing of its ProgressTranslator and NavTranslator, as plain functions of the
// notification's fields (no Android classes, so a JVM test runs them).
package dev.niro.phone.bridge

/**
 * The notifications that stay and change while something goes on: a route, a timer, a download. They
 * are not alerts (a few seconds); the island keeps one for as long as the notification lives.
 */
object Live {
    enum class Kind { NAVIGATION, TIMER, PROGRESS, DELIVERY }

    /** What [kind] needs of a notification. Times are in milliseconds since the epoch. */
    class Signals(
        val pkg: String,
        val category: String?,
        /** The notification's template class name (`android.app.Notification$MediaStyle`...). */
        val template: String,
        val showsChronometer: Boolean,
        val whenMs: Long,
        val progressMax: Int,
        val progress: Int,
        val indeterminate: Boolean,
        val ongoing: Boolean,
        val channelId: String?,
        val title: String,
        val text: String,
        val subText: String,
        val infoText: String,
    )

    /** Navigation, then timer, then progress: a route that also counts down is a route. Null for anything else. */
    fun kind(s: Signals): Kind? {
        // Music has its own source (the media sessions); a call its own card.
        if (s.template.contains("MediaStyle") || s.category == "transport" || s.category == "call") return null
        // Upstream took any notification of an app named "maps" or "waze"; those post plenty that are not a route.
        val route = s.category == "navigation" || (s.ongoing && (s.pkg.contains("maps") || s.pkg.contains("waze")))
        if (route) return Kind.NAVIGATION
        if ((s.showsChronometer || (s.category == "alarm" && s.ongoing)) && s.whenMs > 0) return Kind.TIMER
        if (hasProgress(s)) return Kind.PROGRESS
        return null
    }

    private fun hasProgress(s: Signals) = DownloadNotificationClassifier.hasProgress(
        DownloadNotificationClassifier.Signals(
            packageName = s.pkg, channelId = s.channelId, title = s.title, text = s.text, subText = s.subText,
            infoText = s.infoText, progressMax = s.progressMax, isIndeterminate = s.indeterminate, isOngoing = s.ongoing,
            textPercent = TextPercentageExtractor.extract(s.title, s.text),
        ),
    )

    private val FINISHED = Regex("\\b(?:downloaded|completed?|finished|installed|done|successful(?:ly)?|succeeded|selesai|berhasil)\\b", RegexOption.IGNORE_CASE)
    /** Why it stopped, or that one of the words above is not so ("not completed", "belum selesai"). */
    private val STOPPED = Regex("paus|jeda|fail|gagal|cancel|batal|error|unable|n['’]t|\\b(?:not|belum|tidak)\\b", RegexOption.IGNORE_CASE)

    /** [percent] 0..100; [indeterminate] when nothing says how far; [finished] at 100 or when the text says it is done. */
    class Progress(val percent: Int, val indeterminate: Boolean, val finished: Boolean)

    fun progress(s: Signals): Progress {
        val textPercent = TextPercentageExtractor.extract(s.title, s.text)
        // Some apps count bytes: times 100 that is past an Int.
        val percent = (if (s.progressMax > 0) (s.progress * 100L / s.progressMax).toInt() else textPercent ?: 0).coerceIn(0, 100)
        // The words only count where nothing says it still runs: "2 of 5 downloaded" at 40% is not done.
        val counted = s.progressMax > 0 || textPercent != null || s.indeterminate
        val finished = percent >= 100 || (!counted && FINISHED.containsMatchIn(s.text))
        return Progress(percent, s.indeterminate && textPercent == null && s.progressMax <= 0, finished)
    }

    /** Whether a download that stopped showing progress, last at [percent], is done: it was as good as there, or it says so. */
    fun done(s: Signals, percent: Int) =
        !STOPPED.containsMatchIn("${s.title}\n${s.text}") && (percent >= 95 || FINISHED.containsMatchIn(s.text))

    /** A route's next step: what to do, how far, and when you arrive (each possibly empty), and how much of the route is done. */
    class Nav(val instruction: String, val distance: String, val eta: String, val percent: Int)

    private val TIME = Regex("(\\d{1,2}:\\d{2})|(\\d+h\\s*\\d+m)", RegexOption.IGNORE_CASE)
    private val DISTANCE = Regex("^\\d+([,.]\\d+)?\\s*(m|km|ft|mi|yd|yards|miles|meters)", RegexOption.IGNORE_CASE)
    private val ARRIVAL = listOf("arrival", "arrive", "eta", "reaching", "destination")

    fun nav(title: String, text: String, bigText: String, subText: String, progressMax: Int, progress: Int, fallback: String): Nav {
        fun clean(v: String) = v.replace("\n", " ").trim()
        val (t, x, b, sub) = listOf(title, text, bigText, subText).map(::clean)
        fun isTime(v: String) = TIME.containsMatchIn(v) || ARRIVAL.any { v.contains(it, true) }
        fun isDistance(v: String) = DISTANCE.containsMatchIn(v)
        val eta = if (isTime(sub)) sub else if (isTime(x) && !isDistance(x)) x else ""
        val source = listOf(b, t, x).filter { it.isNotEmpty() }.firstOrNull(::isDistance) ?: t.ifEmpty { x }
        var instruction = source
        var distance = ""
        DISTANCE.find(source)?.let {
            distance = it.value
            instruction = source.replace(distance, "").trim { c -> c == '·' || c == '-' || c.isWhitespace() }
        }
        val percent = if (progressMax > 0) (progress * 100L / progressMax).toInt().coerceIn(0, 100) else -1
        return Nav(instruction.ifEmpty { fallback }, distance, eta, percent)
    }

    /** Where the next step of a route goes, [degrees] clockwise from straight on. */
    enum class Turn(val degrees: Int, words: String) {
        // The first of two that start at the same word wins, so the fuller phrases come first.
        UTURN(0, "u-?turn|(?:putar|berputar) balik|balik arah"),
        ROUNDABOUT(0, "roundabout|bundaran"),
        ARRIVE(0, "arriv\\w*|destination|tiba|sampai di|tujuan"),
        SLIGHT_LEFT(-45, "(?:slight|bear|keep)(?: to the)? left|(?:serong|agak|sedikit|tetap)(?: belok)?(?: ke| di)?(?: sebelah)? kiri"),
        SLIGHT_RIGHT(45, "(?:slight|bear|keep)(?: to the)? right|(?:serong|agak|sedikit|tetap)(?: belok)?(?: ke| di)?(?: sebelah)? kanan"),
        SHARP_LEFT(-135, "sharp left|(?:belok )?tajam(?: ke)? kiri"),
        SHARP_RIGHT(135, "sharp right|(?:belok )?tajam(?: ke)? kanan"),
        LEFT(-90, "left|(?:belok )?(?:ke )?kiri"),
        RIGHT(90, "right|(?:belok )?(?:ke )?kanan"),
        STRAIGHT(0, "straight|continue|lurus|terus");

        val pattern = Regex("\\b(?:$words)\\b", RegexOption.IGNORE_CASE)
    }

    /** The turn an instruction names first ("Turn left, then right" is left), in English or Indonesian; null when it names none. */
    fun turn(instruction: String): Turn? =
        Turn.entries.mapNotNull { t -> t.pattern.find(instruction)?.let { t to it.range.first } }.minByOrNull { it.second }?.first
}
