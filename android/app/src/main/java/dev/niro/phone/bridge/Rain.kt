package dev.niro.phone.bridge

/** Whether rain is coming within the hour, from Open-Meteo's hourly chances and the weather code for now. */
object Rain {
    const val LIKELY = 60

    /** WMO weather codes for drizzle, rain, showers and thunderstorms. */
    fun raining(code: Int) = code in 51..67 || code in 80..82 || code in 95..99

    /** The chance worth a card (at least [LIKELY] in the hours given), or -1: none, or it rains already. */
    fun soon(chances: List<Int>, code: Int): Int = if (raining(code)) -1 else chances.maxOrNull()?.takeIf { it >= LIKELY } ?: -1

    /** A place to two decimals (about 1 km): the service never gets more. */
    fun round(degrees: Double) = Math.round(degrees * 100) / 100.0
}
