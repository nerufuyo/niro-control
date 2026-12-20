// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone.bridge

/** What the island must not show to whoever looks over a shoulder: sign-in codes, and what a bank says. */
object Sensitive {
    const val MASK = "••••"

    /** shortcut: the common banks, wallets and exchanges by name; an app not listed shows like any other until turned off. */
    private val FINANCE = setOf(
        "com.bca", "com.bca.mybca.omni.android", "id.co.bri.brimo", "id.bmri.livin", "com.btpn.dc", "src.com.bni", "id.bni.wondr",
        "id.dana", "ovo.id", "com.gojek.gopay", "com.shopeepay.id", "com.paypal.android.p2pmobile",
        "com.binance.dev", "com.bybit.app",
    )

    /** A bank, wallet or exchange: off the island until the person turns it on. */
    fun finance(pkg: String) = pkg in FINANCE

    private val MONEY = Regex("""(?i)(?:\b(?:rp|idr|usd|usdt|sgd|eur)|[$€£])\.?\s?\d[\d.,]*|\d[\d.,]*\s?(?:idr|usdt?|btc|eth)\b""")
    private val ACCOUNT = Regex("""[\dxX*•](?:[ -]?[\dxX*•]){5,}""")
    private val DIGIT = Regex("""\d""")

    /** [text] without amounts, balances and account numbers. */
    fun money(text: String) = text.replace(MONEY, MASK).replace(ACCOUNT) { if (DIGIT.containsMatchIn(it.value)) MASK else it.value }

    /** [text] without the sign-in code in it, however its digits are spaced. */
    fun code(text: String, code: String) =
        if (code.isEmpty()) text else text.replace(Regex(code.map { Regex.escape(it.toString()) }.joinToString("[ -]?")), MASK)
}
