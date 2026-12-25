// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2026. See android/NOTICE.
package dev.niro.phone.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeTest {
    private val all = SmartActionsConfig(enabled = true)

    private fun signals(
        pkg: String = "com.example", category: String? = null, template: String = "", chrono: Boolean = false, whenMs: Long = 0,
        max: Int = 0, progress: Int = 0, indeterminate: Boolean = false, ongoing: Boolean = false,
        title: String = "", text: String = "",
    ) = Live.Signals(pkg, category, template, chrono, whenMs, max, progress, indeterminate, ongoing, null, title, text, "", "")

    @Test fun otpIsFoundNextToItsKeyword() {
        val found = SmartActionsExtractor.extract("Your verification code is 482 913. Do not share it.", all)
        assertEquals(SmartActionType.OTP, found.first().type)
        assertEquals("482913", found.first().target)
    }

    @Test fun aZipCodeIsNotAnOtp() {
        assertTrue(SmartActionsExtractor.extract("Your zip code 28001 is saved", all).none { it.type == SmartActionType.OTP })
    }

    @Test fun nothingIsReadWhileOff() {
        assertTrue(SmartActionsExtractor.extract("code 123456", SmartActionsConfig(enabled = false)).isEmpty())
    }

    @Test fun aLinkAndAPhoneNumber() {
        val kinds = SmartActionsExtractor.extract("Call +34 612 345 678 or see https://example.com/a", all, maxActions = 4).map { it.type }
        assertTrue(SmartActionType.URL in kinds && SmartActionType.PHONE in kinds)
    }

    @Test fun aDiscountIsNotProgress() {
        assertNull(TextPercentageExtractor.extract("Store", "50% off today"))
        assertEquals(42, TextPercentageExtractor.extract("Downloading", "42%"))
    }

    @Test fun kindsAreTold() {
        assertEquals(Live.Kind.NAVIGATION, Live.kind(signals(category = "navigation")))
        assertEquals(Live.Kind.NAVIGATION, Live.kind(signals(pkg = "com.google.android.apps.maps", ongoing = true)))
        assertNull(Live.kind(signals(pkg = "com.google.android.apps.maps"))) // a maps notification that is no route
        assertEquals(Live.Kind.TIMER, Live.kind(signals(chrono = true, whenMs = 1)))
        assertEquals(Live.Kind.PROGRESS, Live.kind(signals(max = 100, progress = 5)))
        assertNull(Live.kind(signals(template = "android.app.Notification\$MediaStyle", max = 100)))
        assertNull(Live.kind(signals(title = "Hello", text = "Lunch?")))
    }

    @Test fun progressReadsTheBarThenTheText() {
        assertEquals(25, Live.progress(signals(max = 200, progress = 50)).percent)
        assertEquals(60, Live.progress(signals(title = "Updating", text = "60%", indeterminate = true)).percent)
        assertTrue(Live.progress(signals(max = 10, progress = 10)).finished)
        assertTrue(Live.progress(signals(text = "Download completed")).finished)
        // Still running, whatever the words say; and a count in bytes does not overflow.
        assertTrue(!Live.progress(signals(text = "2 of 5 downloaded", max = 5, progress = 2)).finished)
        assertTrue(!Live.progress(signals(text = "Verifying downloaded files", indeterminate = true)).finished)
        assertEquals(50, Live.progress(signals(max = 2_000_000_000, progress = 1_000_000_000)).percent)
        assertTrue(Live.progress(signals(indeterminate = true)).indeterminate)
    }

    @Test fun aChatOrANoticeIsNoDownload() {
        for (s in listOf(signals(title = "Budi", text = "Udah transfer 50% ya"), signals(title = "News", text = "Subic Bay: 82% chance of rain"),
            signals(pkg = "com.android.chrome", title = "Shop", text = "70% of the update is here"),
            signals(title = "USB file transfer turned on", ongoing = true), signals(title = "31° Jakarta", text = "Updated 14:05", ongoing = true),
        )) assertNull(s.title, Live.kind(s))
        for (s in listOf(signals(pkg = "com.android.vending", title = "An app", text = "Downloading 42%", ongoing = true),
            signals(title = "file.zip", indeterminate = true), signals(pkg = "com.android.updater", title = "System update", ongoing = true),
        )) assertEquals(s.title, Live.Kind.PROGRESS, Live.kind(s))
    }

    @Test fun aDownloadThatStoppedIsDoneOnlyIfItSaysSo() {
        for (text in listOf("Download complete", "Unduhan selesai.", "Successfully installed", "Berhasil diinstal")) assertTrue(text, Live.done(signals(text = text), 17))
        for (text in listOf("Download paused", "Unduhan dijeda", "Download failed", "Download incomplete", "Not completed", "Couldn’t be completed", "Belum selesai", "1.2 GB"))
            assertTrue(text, !Live.done(signals(title = "film.mp4", text = text), 17))
        // As good as there needs no words, but some still say it is not.
        assertTrue(Live.done(signals(title = "film.mp4", text = "1.2 GB"), 97))
        assertTrue(!Live.done(signals(title = "Download paused", text = "film.mp4"), 97))
    }

    @Test fun navSplitsDistanceAndInstruction() {
        val n = Live.nav("200 m · Turn left onto Main St", "", "", "12:45 · ETA", 100, 30, "Maps")
        assertEquals("200 m", n.distance)
        assertEquals("Turn left onto Main St", n.instruction)
        assertEquals("12:45 · ETA", n.eta)
        assertEquals(30, n.percent)
        assertEquals("Maps", Live.nav("", "", "", "", 0, 0, "Maps").instruction)
    }

    @Test fun aCodeIsMaskedHoweverItIsSpaced() {
        assertEquals("Your code is ••••.", Sensitive.code("Your code is 482 913.", "482913"))
        assertEquals("Your code is ••••.", Sensitive.code("Your code is 482913.", "482913"))
    }

    @Test fun aBanksSumsAndAccountsAreMasked() {
        assertEquals("Transfer •••• ke •••• berhasil", Sensitive.money("Transfer Rp1.500.000,00 ke 1234567890 berhasil"))
        assertEquals("Saldo ••••", Sensitive.money("Saldo IDR 25.000"))
        assertEquals("Pembayaran berhasil 10:45", Sensitive.money("Pembayaran berhasil 10:45"))
    }

    @Test fun banksAreKnownAndChatsAreNot() {
        assertTrue(Sensitive.finance("com.bca"))
        assertTrue(!Sensitive.finance("com.whatsapp"))
    }

    private fun item(key: String, weight: Activities.Weight, at: Long = 0) = Activities.Item(key, weight, at, key)
    private val going = listOf(item("song", Activities.Weight.MUSIC), item("file", Activities.Weight.PROGRESS),
        item("route", Activities.Weight.NAVIGATION), item("old", Activities.Weight.TIMER, 1), item("new", Activities.Weight.TIMER, 2))

    @Test fun activitiesGoByWeightAndTheNewestFirst() {
        assertEquals(listOf("route", "new", "old", "song", "file"), Activities.order(going, null).map { it.key })
    }

    @Test fun aSwipedToActivityLeadsButNeverACall() {
        assertEquals(listOf("song", "route"), Activities.order(going, "song").map { it.key }.take(2))
        assertEquals(listOf("call", "song"), Activities.order(going + item("call", Activities.Weight.CALL), "song").map { it.key }.take(2))
        assertEquals("route", Activities.order(going, "gone").first().key)
    }

    @Test fun swipingGoesRoundAll() {
        var chosen: String? = null
        val seen = (1..5).map { chosen = Activities.next(Activities.order(going, chosen), 1); chosen }
        assertEquals(setOf("route", "new", "old", "song", "file"), seen.toSet())
        assertNull(Activities.next(listOf(going[0]), 1))
    }

    @Test fun theArrowFollowsTheWords() {
        mapOf("Turn left onto Main Street" to Live.Turn.LEFT, "Belok kanan ke Jl. Sudirman" to Live.Turn.RIGHT,
            "Keep left at the fork" to Live.Turn.SLIGHT_LEFT, "Serong ke kanan" to Live.Turn.SLIGHT_RIGHT,
            "Belok tajam ke kiri" to Live.Turn.SHARP_LEFT, "Make a U-turn" to Live.Turn.UTURN, "Putar balik" to Live.Turn.UTURN,
            "Lurus, lalu belok kiri" to Live.Turn.STRAIGHT, "Your destination is on the right" to Live.Turn.ARRIVE,
            "At the roundabout, take the exit on the left" to Live.Turn.ROUNDABOUT,
        ).forEach { (words, turn) -> assertEquals(words, turn, Live.turn(words)) }
        assertNull(Live.turn("Wright Street"))
    }

    @Test fun quietNightsSleepFromTenToSix() {
        assertEquals(listOf(21, 22, 23, 0, 5, 6).map { Profile.at(it, true, Profile.WORK) },
            listOf(Profile.WORK, Profile.SLEEP, Profile.SLEEP, Profile.SLEEP, Profile.SLEEP, Profile.WORK))
        assertEquals(Profile.WORK, Profile.at(23, false, Profile.WORK))
    }

    @Test fun noProfileSilencesCallsAndTheOnesThatQuietEverythingKeepTimers() {
        Profile.entries.forEach { assertTrue(it.title, IslandSettings.Feature.CALLS !in it.off) }
        listOf(Profile.GAMING, Profile.DRIVING, Profile.SLEEP, Profile.WORK, Profile.BATTERY).forEach { assertTrue(it.title, IslandSettings.Feature.TIMERS !in it.off) }
    }

    @Test fun profilesQuietWhatTheySay() {
        assertTrue(Profile.DEFAULT.off.isEmpty() && Profile.DEFAULT.idle && !Profile.DEFAULT.hideContent)
        assertTrue(IslandSettings.Feature.ALERTS in Profile.GAMING.off && IslandSettings.Feature.ALERTS in Profile.SLEEP.off)
        assertTrue(IslandSettings.Feature.NAVIGATION !in Profile.DRIVING.off && IslandSettings.Feature.MUSIC !in Profile.DRIVING.off)
        assertTrue(Profile.PRIVACY.hideContent && !Profile.SLEEP.idle && !Profile.BATTERY.idle)
        assertEquals(Profile.DEFAULT, Profile.named("gone"))
        assertEquals(Profile.SLEEP, Profile.named("SLEEP"))
    }

    @Test fun anOrderDrawnByItsAppIsReadFromItsLines() {
        // Grab's views and words as a phone showed them; the shop and the times are made up.
        val order = Delivery.drawn(listOf("tv_live_activity_top_right_mex_name" to "Sample Kitchen", "tv_live_activity_content_title" to "18:05 - 18:20",
            "tv_live_activity_content_text" to "On time · Restaurant's preparing your order",
            "tv_live_activity_cross_sell_countdown_title" to "Order from another store, pay less", "chronometer_live_activity_cross_sell_countdown" to "09:30"))!!
        assertEquals(Delivery.Stage.PREPARING, Delivery.stage(order.status))
        assertEquals(listOf("Restaurant's preparing your order", "18:20", "18:05 - 18:20", "Sample Kitchen"), listOf(order.status, order.arrival, order.window, order.place))
        assertEquals(listOf("On time"), order.about)
        // Words it does not know are still shown, without a stage; a ride under way is not "on the way to you".
        val ride = Delivery.drawn(listOf("tv_live_activity_content_title" to "8 min", "tv_live_activity_content_text" to "You're on your way to the office"))!!
        assertEquals("8 min", ride.arrival); assertNull(Delivery.stage(ride.status))
        assertEquals("You're on your way to the office", ride.status)
        assertNull(Delivery.drawn(listOf("x_cross_sell_title" to "Order again")))
        assertNull(Delivery.drawn(emptyList()))
    }

    @Test fun anOrderKeepsSayingWhenOnceTheDriverHasIt() {
        // The sentence is one Grab's app has for food that was collected; which view carries it was not seen.
        for ((words, at) in listOf("Arriving by 18:20" to "18:20", "Estimated arrival time: 6:20 PM" to "6:20 PM", "Tiba sekitar pukul 18.20" to "18.20", "Perkiraan tiba 18:05 - 18:20" to "18:20",
            "8 mins away" to "8 min", "Tiba dalam 1 jam 5 menit" to "65 min", "18:20" to "18:20", "Ordered at 17:40" to null, "Arriving soon. Ordered at 17:40" to null, "Total Rp 18.500" to null))
            assertEquals(words, at, Delivery.arrival(words))
        val order = Delivery.drawn(listOf("tv_live_activity_header_title" to "Arriving by 18:20", "tv_live_activity_content_text" to "Driver is on the way to you · 8 min"))!!
        assertEquals(listOf("Driver is on the way to you", "18:20", ""), listOf(order.status, order.arrival, order.window))
        assertTrue(order.about.isEmpty())
        assertEquals("Arriving by 18:20", Delivery.drawn(listOf("tv_live_activity_small_content_title" to "Arriving by 18:20"))!!.status)
        // Kept for an update that no longer says it.
        assertEquals(listOf("18:20", "00:03", "18:20"), listOf(Delivery.clock("8 min", 18 * 60 + 12), Delivery.clock("8 min", 23 * 60 + 55), Delivery.clock("18:20", 0)))
    }

    @Test fun whatAnAppAsksToKeepInSightIsKept() {
        fun live(promoted: Boolean, ongoing: Boolean) = Live.Signals("a.b", null, "", false, 0, 0, 0, false, ongoing, null, "Boarding", "Gate 4", "", "", promoted)
        assertEquals(Live.Kind.PROGRESS, Live.kind(live(promoted = true, ongoing = true)))
        assertTrue(Live.progress(live(promoted = true, ongoing = true)).indeterminate)
        assertNull(Live.kind(live(promoted = false, ongoing = true))) // a service that only runs is no news
    }

    @Test fun aShopsOwnAppIsReadForPickingUp() {
        val shop = Delivery.SHOPS.first()
        assertTrue(shop in Delivery.APPS)
        assertEquals(Delivery.Stage.PREPARING, Delivery.stage("Pesananmu sedang dibuat", shop))
        assertEquals(Delivery.Stage.READY, Delivery.stage("Pesananmu siap diambil!", shop))
        assertEquals(Delivery.Stage.READY, Delivery.stage("Your order is ready for pickup", shop))
        assertNull(Delivery.stage("Pesanan kamu telah diterima", shop)) // by the shop: not over, only begun
        assertEquals(Delivery.Stage.PREPARING, Delivery.stage("Pesanan telah diterima dan sedang disiapkan", shop))
        assertEquals(Delivery.Stage.ARRIVED.fraction, Delivery.Stage.READY.fraction, 0f)
        assertEquals(5 / 6f, Delivery.Stage.READY.fraction, 0f)
        assertTrue(Delivery.offers("moe_default_channel") && Delivery.offers("Offers From Grab"))
        assertTrue(!Delivery.offers("channel_coffe") && !Delivery.offers("live_activity_channel_01") && !Delivery.offers("Transaction") && !Delivery.offers(null))
    }

    @Test fun anOrdersStageIsReadFromItsWords() {
        mapOf("Mencari driver untuk pesananmu" to Delivery.Stage.FINDING, "Driver menuju restoran" to Delivery.Stage.ACCEPTED,
            "Your driver is heading to the restaurant" to Delivery.Stage.ACCEPTED, "Pesanan sedang disiapkan" to Delivery.Stage.PREPARING,
            "Driver dalam perjalanan ke lokasimu" to Delivery.Stage.DELIVERING, "Your order is on the way" to Delivery.Stage.DELIVERING,
            "Driver telah tiba" to Delivery.Stage.ARRIVED, "Pesanan telah diterima" to Delivery.Stage.DELIVERED, "Order delivered" to Delivery.Stage.DELIVERED,
            "Your order has been delivered" to Delivery.Stage.DELIVERED, "Your order is being delivered" to Delivery.Stage.DELIVERING,
        ).forEach { (words, stage) -> assertEquals(words, stage, Delivery.stage(words)) }
        listOf("Your order will be delivered by 18:20", "Your order could not be delivered", "It hasn't been delivered", "Not yet delivered")
            .forEach { assertNull(it, Delivery.stage(it)) }
        assertTrue(Delivery.stage("Driver telah tiba di restoran") != Delivery.Stage.ARRIVED)
        assertEquals("B 1234 XYZ", Delivery.plate("Driver B1234XYZ sedang menuju lokasimu"))
        assertEquals(null, Delivery.plate("Pesanan 12345 sedang diantar"))
        assertEquals("8 min", Delivery.eta("Tiba dalam 8 menit"))
        assertNull(Delivery.stage("Dapatkan diskon 50% hari ini"))
        assertTrue(Delivery.Stage.DELIVERED.fraction == 1f && Delivery.Stage.FINDING.fraction < Delivery.Stage.PREPARING.fraction)
    }

    @Test fun offersAreToldApartFromOrders() {
        assertTrue(Delivery.promo("Gratis ongkir untuk kamu!") && Delivery.promo("Diskon 50% hari ini") && Delivery.promo("Flash sale dimulai"))
        assertTrue(!Delivery.promo("Driver dalam perjalanan") && !Delivery.promo("Your order is being prepared"))
    }

    @Test fun anOrderRanksBetweenATimerAndMusic() {
        assertTrue(Activities.Weight.TIMER.value > Activities.Weight.DELIVERY.value && Activities.Weight.DELIVERY.value > Activities.Weight.MUSIC.value)
    }

    @Test fun rainIsSaidOnlyWhenLikelyAndNotFalling() {
        assertEquals(70, Rain.soon(listOf(20, 70), code = 3)) // overcast, rain likely next hour
        assertEquals(-1, Rain.soon(listOf(20, 40), code = 3))
        assertEquals(-1, Rain.soon(listOf(90, 90), code = 63)) // it rains already
        assertEquals(51.51, Rain.round(51.5074), 0.0)
    }

    @Test fun aQuietUpdateOpensNoCard() {
        assertTrue(Live.quiet(said = true, once = true, group = null))
        assertTrue(!Live.quiet(said = false, once = true, group = null)) // the first time is news
        assertTrue(!Live.quiet(said = true, once = false, group = "chats")) // a new message in the same chat
        assertTrue(Live.quiet(said = false, once = false, group = "silent"))
    }

    @Test fun aCardOpenedWholeSaysAllOfIt() {
        val chat = (1..8).map { "Rani" to "pesan $it" }
        assertEquals((3..8).map { "pesan $it" }, Live.full(chat, group = false, lines = listOf("x"), long = "y"))
        assertEquals(listOf("Rani: halo", "ya"), Live.full(listOf("Rani" to "halo", "" to "ya", "Budi" to ""), group = true, lines = emptyList(), long = ""))
        assertEquals(listOf("satu", "dua"), Live.full(emptyList(), group = false, lines = listOf("satu", " ", "dua"), long = "y"))
        assertEquals(listOf("panjang"), Live.full(emptyList(), group = false, lines = emptyList(), long = "panjang"))
        assertEquals(emptyList<String>(), Live.full(emptyList(), group = false, lines = emptyList(), long = " "))
    }

    @Test fun aMessageNotReadWaitsOnThePill() {
        val w = Waiting<Long>(3) { it }
        w.closed(listOf("a" to 1L, "b" to 2L))
        assertEquals(2L, w.newest)
        w.seen("b"); w.closed(listOf("a" to 1L, "b" to 2L)) // b was opened, a only stood behind it
        assertEquals(listOf("a" to 1L), w.all)
        w.closed(listOf("b" to 5L)) // it wrote again: news, whatever was read before
        assertEquals(5L, w.newest)
        assertTrue(w.update("a", 6L) && !w.update("z", 9L))
        assertEquals(listOf("b", "a"), w.all.map { it.first })
        w.add("c", 7L); w.add("d", 8L) // one too many: the oldest goes
        assertEquals(listOf("a", "c", "d"), w.all.map { it.first })
        assertTrue(w.remove("c") && !w.remove("c") && "c" !in w)
    }

    @Test fun aChargeSaysWhatItGave() {
        assertEquals("+35% in 48 min", Charge.gained(47, 82, 48 * 60_000L))
        assertEquals("+60% in 1 h 5 min", Charge.gained(20, 80, 65 * 60_000L))
        assertEquals("+1% in 1 min", Charge.gained(50, 51, 20_000L)) // never "0 min"
        assertEquals("", Charge.full(-1)) // Android has no estimate yet
        assertEquals("Full in 52 min", Charge.full(52 * 60_000L))
        assertEquals("Full in 1 h 23 min", Charge.full(83 * 60_000L))
        assertEquals("", Charge.gained(80, 80, 60_000L))
        assertEquals("", Charge.gained(80, 79, 60_000L))
    }

    @Test fun theChargeReminderSpeaksOnceFromBelow() {
        assertTrue(Charge.reached(80, 79, 80))
        assertTrue(!Charge.reached(80, 80, 81)) // already said
        assertTrue(!Charge.reached(80, -1, 85)) // plugged in above it: nothing to say
        assertTrue(!Charge.reached(0, 50, 100)) // off
        assertTrue(Charge.reached(100, 99, 100))
    }

    @Test fun aBrokenCalibrationStaysOnScreen() {
        val c = Calibration(x = 999, y = -999, camera = -5, height = 3, side = 500).safe()
        assertEquals(Calibration(x = Calibration.X.last, y = Calibration.Y.first, camera = 0, height = Calibration.HEIGHTS.first, side = Calibration.SIDES.last), c)
        assertEquals(Calibration(), Calibration().safe())
    }

    @Test fun aBrokenLookKeepsTheStatusBarsScale() {
        val l = Look(text = 0, weight = 450, icon = 999, picture = -1, textY = 99, iconY = -99, pad = 0, bars = 999, clear = 99).safe()
        assertEquals(Look.TEXTS.first, l.text)
        assertEquals(Look.WEIGHT, l.weight) // not one of the four weights: the recommended one
        assertEquals(Look.ICONS.last, l.icon)
        assertEquals(Look.ICONS.first, l.picture)
        assertEquals(Look.OFFSETS.last, l.textY)
        assertEquals(Look.OFFSETS.first, l.iconY)
        assertEquals(Look.PADS.first, l.pad)
        assertEquals(Look.CLEARS.last, l.clear)
        assertEquals(Look(), Look().safe())
    }
}
