package com.startickets.alert

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

object Notifier {
    const val CH_ALERT = "ticket_alerts"
    const val CH_MONITOR = "monitoring"
    const val ID_MONITOR = 1001
    const val ID_ALERT_BASE = 2100 // + movie index, so each movie has its own notification
    const val ID_TEST = 2002

    const val BODY = "Tickets are now available at Star Cineplex."

    fun alertTitle(movieTitle: String) = "$movieTitle Tickets Available!"

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERT, "Ticket alerts", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Alerts when monitored movies' tickets become available"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_MONITOR, "Monitoring status", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Persistent notification shown while monitoring is running"
            }
        )
    }

    fun hasPermission(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun canNotify(ctx: Context): Boolean =
        hasPermission(ctx) && NotificationManagerCompat.from(ctx).areNotificationsEnabled()

    /** Only ever open https Star Cineplex pages; anything else falls back to the movie page. */
    fun safeBookingUrl(url: String?, fallback: String = Config.MOVIES[0].url): String {
        if (url == null || !url.startsWith("https://")) return fallback
        val host = runCatching { Uri.parse(url).host }.getOrNull() ?: return fallback
        return if (host == "starcineplex.com" || host.endsWith(".starcineplex.com")) url else fallback
    }

    @SuppressLint("MissingPermission")
    fun notifyTicketsAvailable(
        ctx: Context,
        bookingUrl: String?,
        test: Boolean = false,
        movieId: String = Config.MOVIES[0].id,
    ): Boolean {
        if (!canNotify(ctx)) return false
        ensureChannels(ctx)
        val def = Config.movieDef(movieId)
        val index = Config.MOVIES.indexOfFirst { it.id == def.id }.coerceAtLeast(0)
        val open = Intent(Intent.ACTION_VIEW, Uri.parse(safeBookingUrl(bookingUrl, def.url)))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(
            ctx, if (test) 100 else index, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(ctx, CH_ALERT)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(alertTitle(def.title))
            .setContentText(BODY)
            .setStyle(NotificationCompat.BigTextStyle().bigText(BODY))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_EVENT)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        NotificationManagerCompat.from(ctx).notify(if (test) ID_TEST else ID_ALERT_BASE + index, n)
        return true
    }

    fun monitorNotification(ctx: Context): Notification {
        ensureChannels(ctx)
        val openApp = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            ctx, 0,
            Intent(ctx, MonitorService::class.java).setAction(MonitorService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(ctx, CH_MONITOR)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Watching ${Config.MOVIES.size} movies")
            .setContentText("${Config.MOVIES.joinToString(" · ") { it.title }} — checked every 60 s")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp)
            .addAction(0, "Stop", stop)
            .build()
    }
}
