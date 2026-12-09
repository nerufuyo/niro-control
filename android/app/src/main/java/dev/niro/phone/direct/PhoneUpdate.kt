// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 The Nearside contributors (github.com/ramiejleh/Nearside).
// Modified for Niro Control, 2026: rebranded as Niro. See android/NOTICE.
package dev.niro.phone.direct

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import dev.niro.phone.R
import java.io.File

/**
 * Updates of the phone app in the setup without Wireless debugging. A computer sends a newer
 * Niro (DirectFiles, folder "update"); it's kept only if it's this app (same package, so
 * Android also insists on the same signing key) and newer than the one installed. Android
 * asks the user to confirm, and an app in the background can't show that itself: a
 * notification does, and tapping it opens Android's own install screen.
 */
object PhoneUpdate {
    private const val TAG = "Niro"
    private const val CHANNEL = "updates"
    private const val NOTIFICATION = 7302

    /** The update a computer sent, kept until it's installed (so a refused install can be tried again). */
    private fun pending(context: Context) = File(context.filesDir, "pending-update.apk")

    /** True if [apk] is a newer Niro: kept, and the install started. */
    fun offer(context: Context, apk: File): Boolean {
        if (version(context, apk) == null) {
            dev.niro.phone.Trace.note("update: refused one that isn't a newer Niro")
            apk.delete()
            return false
        }
        val kept = pending(context)
        runCatching { apk.copyTo(kept, overwrite = true) }
        apk.delete()
        return install(context)
    }

    /** What the app's "Update ready" row says: the update, and how to get past Android's block. */
    const val HELP = "A newer Niro from your computer is waiting. If Android blocks it: in the Play Store, tap your " +
        "profile picture, Play Protect, then the gear, and turn off Scan apps with Play Protect for this install " +
        "(with Advanced Protection on, pause it first). Turn them back on afterwards."

    /** The kept update's version, while it's newer than the one installed; null otherwise. */
    fun ready(context: Context): Long? = pending(context).takeIf { it.exists() }?.let { version(context, it) }
        ?: run { pending(context).delete(); null }

    /** The last file read (by path, size and time) and what it is: the screen asks every second. */
    private var read: Pair<String, Pair<String, Long>?>? = null

    private fun version(context: Context, apk: File): Long? {
        val pm = context.packageManager
        val key = "${apk.path}:${apk.length()}:${apk.lastModified()}"
        val archived = read?.takeIf { it.first == key }?.second
            ?: pm.getPackageArchiveInfo(apk.path, 0)?.let { it.packageName to it.longVersionCode }.also { read = key to it }
            ?: return null
        val installed = runCatching { pm.getPackageInfo(context.packageName, 0).longVersionCode }.getOrDefault(Long.MAX_VALUE)
        return archived.second.takeIf { archived.first == context.packageName && it > installed }
    }

    /** Starts installing the kept update: Android then asks the user (StatusReceiver). */
    fun install(context: Context): Boolean {
        val apk = pending(context)
        val version = ready(context) ?: return false
        return runCatching {
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(context.packageName)
            }
            val id = installer.createSession(params)
            installer.openSession(id).use { session ->
                session.openWrite("niro.apk", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) } }
                val status = PendingIntent.getBroadcast(context, id, Intent(context, StatusReceiver::class.java),
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                session.commit(status.intentSender)
            }
            dev.niro.phone.Trace.note("update: $version waiting for the user")
            true
        }.onFailure { dev.niro.phone.Trace.note("update: couldn't start: $it") }.getOrDefault(false)
    }

    private fun notify(context: Context, title: String, text: String, open: PendingIntent) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Niro updates", NotificationManager.IMPORTANCE_DEFAULT))
        manager.notify(NOTIFICATION, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build())
    }

    /** What the installer says: the confirmation to show, or how it went. */
    class StatusReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            val app = PendingIntent.getActivity(context, 1, Intent(context, dev.niro.phone.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            when (status) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                    val open = PendingIntent.getActivity(context, 0, confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                    notify(context, "Update Niro", "Your computer has a newer version. Tap to install it.", open)
                }
                PackageInstaller.STATUS_SUCCESS -> {
                    context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION)
                    File(context.filesDir, "pending-update.apk").delete()
                }
                PackageInstaller.STATUS_FAILURE_ABORTED -> // the user said no: it waits in the app
                    dev.niro.phone.Trace.note("update: not now")
                else -> {
                    val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
                    dev.niro.phone.Trace.note("update: not installed ($status): $message")
                    val text = if (status == PackageInstaller.STATUS_FAILURE_BLOCKED)
                        "Play Protect or Advanced Protection blocked it. Open Niro to see how to install it."
                    else "Android didn't install it. Open Niro to try again."
                    notify(context, "Niro couldn't update", text, app)
                }
            }
        }
    }
}
