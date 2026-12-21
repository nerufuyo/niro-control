package dev.niro.phone

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.niro.phone.bridge.Rain
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Rain soon: when the screen comes on, at most every 30 minutes, asks Open-Meteo (free, no account) about the next
 * hours at the phone's rough place (to about 1 km) and says so once when rain is likely. Nothing is kept or logged.
 */
internal class Weather(private val context: Context, private val said: (chance: Int, celsius: Double) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private var last = 0L
    private var told = false // once a rainy spell; again after a dry answer

    fun check() {
        val now = SystemClock.elapsedRealtime()
        if (last != 0L && now - last < 30 * 60_000L) return
        if (context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        last = now
        val places = context.getSystemService(LocationManager::class.java)
        val known = runCatching { places.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) ?: places.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER) }.getOrNull()
        if (known != null) ask(known)
        else runCatching { places.getCurrentLocation(LocationManager.NETWORK_PROVIDER, null, context.mainExecutor) { it?.let(::ask) } }
    }

    private fun ask(place: Location) {
        val url = "https://api.open-meteo.com/v1/forecast?latitude=${Rain.round(place.latitude)}&longitude=${Rain.round(place.longitude)}" +
            "&current=temperature_2m,weather_code&hourly=precipitation_probability&forecast_hours=2"
        Thread {
            val answer = runCatching {
                (URL(url).openConnection() as HttpURLConnection).run {
                    connectTimeout = 10_000; readTimeout = 10_000
                    try { JSONObject(inputStream.bufferedReader().readText()) } finally { disconnect() }
                }
            }.getOrNull() ?: return@Thread
            val current = answer.optJSONObject("current") ?: return@Thread
            val hours = answer.optJSONObject("hourly")?.optJSONArray("precipitation_probability")
            val chance = Rain.soon((0 until (hours?.length() ?: 0)).map { hours!!.optInt(it) }, current.optInt("weather_code"))
            val celsius = current.optDouble("temperature_2m")
            main.post {
                if (chance < 0) told = false
                else if (!told) { told = true; said(chance, celsius) }
            }
        }.start()
    }
}
