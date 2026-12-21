// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone.bridge

/**
 * Where an order from a delivery app stands, read from the words of its notification (English and Indonesian),
 * and which notifications of those apps are only offers. Nothing is asked of the apps and nothing leaves the phone.
 */
object Delivery {
    /** shortcut: apps known by package name, the ones this was written against; any other app's notifications are ordinary ones. */
    val APPS = setOf("com.gojek.app", "com.grabtaxi.passenger", "com.shopee.id", "com.tokopedia.tkpd", "com.lazada.android")

    enum class Stage(val label: String, words: String) {
        FINDING("Finding a driver", "mencari (?:driver|pengemudi|mitra)|finding (?:a |your )?driver|looking for (?:a |your )?driver"),
        ACCEPTED("Driver heading to the shop", "menuju (?:ke )?(?:restoran|resto|toko|merchant)|(?:heading|on (?:his|her|their|the) way) to (?:the )?(?:restaurant|store|merchant|shop)|menerima pesanan"),
        PREPARING("Preparing your order", "sedang (?:disiapkan|dimasak|diproses|dikemas)|preparing|being prepared"),
        DELIVERING("On the way to you", "dalam perjalanan|sedang (?:diantar|mengantar)|mengantar pesanan|on (?:its|the) way|out for delivery|is delivering"),
        ARRIVED("Driver has arrived", "(?:telah|sudah) (?:tiba|sampai)(?! di (?:restoran|resto|toko|merchant))|has arrived(?! at (?:the )?(?:restaurant|store|merchant|shop))"),
        DELIVERED("Delivered", "telah diterima|sudah diterima|pesanan selesai|delivered|order completed");

        val pattern = Regex(words, RegexOption.IGNORE_CASE)

        /** How far along an order is, of six steps. */
        val fraction get() = (ordinal + 1) / entries.size.toFloat()
    }

    /** Latest stage first: "arrived" says more than "on the way" when both are in the text. */
    private val LATEST_FIRST = listOf(Stage.DELIVERED, Stage.ARRIVED, Stage.ACCEPTED, Stage.PREPARING, Stage.DELIVERING, Stage.FINDING)

    fun stage(text: String): Stage? = LATEST_FIRST.firstOrNull { it.pattern.containsMatchIn(text) }

    private val PROMO = Regex("""\b(?:promo|diskon|voucher|cashback|gratis ongkir|flash sale|kupon|coupon|hemat|% off)\b|\d\s?%""", RegexOption.IGNORE_CASE)

    fun promo(text: String) = PROMO.containsMatchIn(text)

    // An Indonesian number plate: area letters, up to four figures, up to three letters ("B 1234 XYZ").
    private val PLATE = Regex("""\b([A-Z]{1,2}) ?(\d{1,4}) ?([A-Z]{1,3})\b""")
    private val MINUTES = Regex("""(\d{1,3}) ?(?:min(?:ute)?s?|menit|mnt)\b""", RegexOption.IGNORE_CASE)

    /** The driver's plate when an order's words carry one, as "B 1234 XYZ". */
    fun plate(text: String): String? = PLATE.find(text)?.destructured?.let { (area, n, end) -> "$area $n $end" }

    /** Minutes to arrival when the words say them ("tiba dalam 8 menit"), as "8 min". */
    fun eta(text: String): String? = MINUTES.find(text)?.groupValues?.get(1)?.let { "$it min" }
}
