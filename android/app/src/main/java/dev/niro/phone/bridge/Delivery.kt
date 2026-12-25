// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone.bridge

/**
 * Where an order from a delivery app stands, read from the words of its notification (English and Indonesian),
 * and which notifications of those apps are only offers. Nothing is asked of the apps and nothing leaves the phone.
 */
object Delivery {
    /** shortcut: apps known by package name, the ones this was written against; any other app's notifications are ordinary ones. */
    val APPS = setOf("com.gojek.app", "com.grabtaxi.passenger", "com.shopee.id", "com.tokopedia.tkpd", "com.lazada.android", "com.kopikenangan")

    /**
     * Shops with an app of their own: each step is a notification of its own (the newest is the order), and "your order
     * has been received" is the shop's word for a new order, not for one you hold.
     */
    val SHOPS = setOf("com.kopikenangan")

    private val OFFERS = Regex("^moe_|offer|promo|marketing", RegexOption.IGNORE_CASE)

    /** A channel only offers come through: Grab's "Offers From Grab", the one of MoEngage (a marketing service) in others. */
    fun offers(channelId: String?) = channelId != null && OFFERS.containsMatchIn(channelId)

    enum class Stage(val label: String, words: String) {
        FINDING("Finding a driver", "mencari (?:driver|pengemudi|mitra)|finding (?:a |your )?driver|looking for (?:a |your )?driver"),
        ACCEPTED("Driver heading to the shop", "menuju (?:ke )?(?:restoran|resto|toko|merchant)|(?:heading|on (?:his|her|their|the) way) to (?:the )?(?:restaurant|store|merchant|shop)|menerima pesanan"),
        PREPARING("Preparing your order", "sedang (?:disiapkan|dimasak|dibuat|diracik|diproses|dikemas)|preparing|being prepared"),
        DELIVERING("On the way to you", "dalam perjalanan|sedang (?:diantar|mengantar)|mengantar pesanan|on (?:its|the) way|out for delivery|is delivering|being delivered"),
        ARRIVED("Driver has arrived", "(?:telah|sudah) (?:tiba|sampai)(?! di (?:restoran|resto|toko|merchant))|has arrived(?! at (?:the )?(?:restaurant|store|merchant|shop))"),
        /** Collected at the shop: where a driver would have arrived. */
        READY("Ready to pick up", "siap (?:untuk )?(?:di)?(?:ambil|pick ?up)|(?:bisa|dapat|silakan) (?:di)?ambil|ready (?:for|to) (?:be )?(?:pick(?:ed)?[ -]?up|collect)"),
        /** Not "will be delivered by 18:20", "is being delivered" or "could not be delivered". */
        DELIVERED("Delivered", "telah diterima|sudah diterima|pesanan selesai|(?<!(?:\\bbe|\\bbeing|\\bnot|\\bnot yet|(?:\\bnot|n['’]t)(?: yet)? been) )delivered|order completed");

        val pattern = Regex(words, RegexOption.IGNORE_CASE)

        /** How far along an order is, of [STEPS]. */
        val fraction get() = (if (this >= READY) ordinal else ordinal + 1) / STEPS.toFloat()
    }

    const val STEPS = 6

    /** Latest stage first: "arrived" says more than "on the way" when both are in the text. */
    private val LATEST_FIRST = listOf(Stage.DELIVERED, Stage.ARRIVED, Stage.READY, Stage.ACCEPTED, Stage.PREPARING, Stage.DELIVERING, Stage.FINDING)

    /** A ride under way is on its way too, but not to you. */
    private val RIDING = Regex("(?:you(?:['’]re| are)|kamu|anda) (?:sedang )?(?:on (?:the|your) way|dalam perjalanan)|on (?:the|your) way to (?:your )?(?:destination|drop)|menuju (?:ke )?(?:tujuan|destinasi)", RegexOption.IGNORE_CASE)

    private val RECEIVED = Regex("(?:telah|sudah) diterima", RegexOption.IGNORE_CASE)

    fun stage(text: String, pkg: String = ""): Stage? {
        if (RIDING.containsMatchIn(text)) return null
        val words = if (pkg in SHOPS) text.replace(RECEIVED, "") else text
        return LATEST_FIRST.firstOrNull { it.pattern.containsMatchIn(words) }
    }

    private val PROMO = Regex("""\b(?:promo|diskon|voucher|cashback|gratis ongkir|flash sale|kupon|coupon|hemat|% off)\b|\d\s?%""", RegexOption.IGNORE_CASE)

    fun promo(text: String) = PROMO.containsMatchIn(text)

    // An Indonesian number plate: area letters, up to four figures, up to three letters ("B 1234 XYZ").
    private val PLATE = Regex("""\b([A-Z]{1,2}) ?(\d{1,4}) ?([A-Z]{1,3})\b""")
    private val MINUTES = Regex("""(?:(\d{1,2}) ?(?:hours?|hrs?|h|jam) ?)?(\d{1,3}) ?(?:min(?:ute)?s?|menit|mnt)\b""", RegexOption.IGNORE_CASE)

    /** The driver's plate when an order's words carry one, as "B 1234 XYZ". */
    fun plate(text: String): String? = PLATE.find(text)?.destructured?.let { (area, n, end) -> "$area $n $end" }

    private const val CLOCK = """\d{1,2}[:.]\d{2}(?: ?[AaPp][Mm])?"""
    private val WINDOW = Regex("""($CLOCK) ?[-–—] ?($CLOCK)""")
    private val TIME = Regex("""\b$CLOCK""")
    /** A time inside a sentence counts only where the words before it say it is the arrival: "Arriving by 18:20", not "Ordered at 17:40". */
    private val BY = Regex("""\b(?:arriv(?:e|es|ing|al)|eta|estimat\w*|estimasi|perkiraan|tiba|sampai|latest by|deliver(?:y|ed|ing)? by)\b[ :]+(?:\p{L}+[ :]+){0,3}($CLOCK)""", RegexOption.IGNORE_CASE)

    /**
     * An order whose app draws its own notification: [status] in the app's words, [arrival] the latest it says
     * ("8 min", or "18:20" of "18:05 - 18:20"), [window] those words whole, [about] the rest ("On time"), [place] the shop.
     */
    class Order(val status: String, val arrival: String, val window: String, val about: List<String>, val place: String)

    // Grab puts an offer with a countdown under the order ("...cross_sell_countdown_title").
    private val OFFER = Regex("cross_?sell|countdown|banner|promo|advert")

    /** The order in the [lines] a drawn notification shows (each with its view's name), or null when none says how it goes. */
    fun drawn(lines: List<Pair<String, String>>): Order? {
        val own = lines.filter { (id, text) -> !OFFER.containsMatchIn(id) && !promo(text) }
        val (times, words) = own.partition { (_, text) -> stage(text) == null && arrival(text) != null }
        val said = words.firstOrNull { stage(it.second) != null } ?: words.firstOrNull { it.first.endsWith("content_text") }
            ?: times.firstOrNull { it.first.endsWith("content_title") } ?: times.firstOrNull() ?: return null
        val parts = said.second.split(" · ", " • ").filter { it.isNotBlank() }
        val status = parts.firstOrNull { stage(it) != null } ?: parts.last()
        val window = own.firstNotNullOfOrNull { WINDOW.find(it.second)?.value }.orEmpty()
        val arrival = (times + words).firstNotNullOfOrNull { arrival(it.second) }.orEmpty()
        return Order(status, arrival, window.takeIf { it != status }.orEmpty(), (parts - status).filter { arrival(it) == null }, words.firstOrNull { it.first.endsWith("mex_name") }?.second.orEmpty())
    }

    /** Minutes to arrival when the words say them ("tiba dalam 8 menit"), as "8 min". */
    fun eta(text: String): String? = minutes(text)?.let { "$it min" }

    private fun minutes(text: String): Int? = MINUTES.find(text)?.destructured?.let { (h, m) -> (h.toIntOrNull() ?: 0) * 60 + m.toInt() }

    /** When it comes, as the words say it: the minutes left, the end of "18:05 - 18:20", a time that is all they say, or one they call the arrival. */
    fun arrival(text: String): String? =
        eta(text) ?: WINDOW.find(text)?.groupValues?.get(2) ?: TIME.matchEntire(text.trim())?.value ?: BY.find(text)?.groupValues?.get(1)

    /** An [arrival] said at [minuteOfDay], as a time that stays true: "8 min" said at 18:12 is "18:20". */
    fun clock(arrival: String, minuteOfDay: Int): String =
        minutes(arrival)?.let { ((minuteOfDay + it) % 1440).let { at -> "%02d:%02d".format(at / 60, at % 60) } } ?: arrival
}
