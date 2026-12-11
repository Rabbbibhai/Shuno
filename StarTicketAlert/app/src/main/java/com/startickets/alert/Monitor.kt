package com.startickets.alert

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** One poll = one lightweight request (all movies) + dedupe-safe notifications. Never overlaps. */
object PollProcessor {
    private val mutex = Mutex()

    suspend fun poll(context: Context) {
        val app = context.applicationContext
        mutex.withLock {
            val prefs = Prefs(app)
            StatusStore.load(app)
            StatusStore.update { it.copy(checking = true) }
            try {
                val result = withContext(Dispatchers.IO) { StatusRepository.fetch(prefs) }
                val now = System.currentTimeMillis()
                when (result) {
                    is FetchResult.Fresh -> {
                        prefs.cachedJson = result.raw
                        StatusStore.update {
                            it.copy(movies = result.movies, networkError = null, lastAppCheckMs = now)
                        }
                        result.movies.forEach { maybeNotify(app, prefs, it) }
                    }
                    FetchResult.NotModified ->
                        StatusStore.update { it.copy(networkError = null, lastAppCheckMs = now) }
                    is FetchResult.Failure ->
                        StatusStore.update { it.copy(networkError = result.reason, lastAppCheckMs = now) }
                }
            } finally {
                StatusStore.update { it.copy(checking = false) }
            }
        }
    }

    /** Notify once per ticket release of each movie: keyed by the backend's event id. */
    private fun maybeNotify(app: Context, prefs: Prefs, movie: MovieStatus) {
        val eventId = movie.eventId ?: return
        if (!movie.isAvailable || !prefs.notificationsEnabled) return
        if (eventId == prefs.lastNotifiedEventId(movie.id)) return
        if (Notifier.notifyTicketsAvailable(app, movie.bookingUrl, movieId = movie.id)) {
            prefs.setLastNotifiedEventId(movie.id, eventId)
        }
    }
}

object MonitorController {
    private const val BACKUP_WORK = "backup_poll"

    fun start(context: Context) {
        val app = context.applicationContext
        Prefs(app).monitoringEnabled = true
        StatusStore.setMonitoring(true)
        try {
            ContextCompat.startForegroundService(app, Intent(app, MonitorService::class.java))
        } catch (e: Exception) {
            // Background start blocked by the OS; the WorkManager backup below still runs.
        }
        val request = PeriodicWorkRequestBuilder<BackupPollWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(app)
            .enqueueUniquePeriodicWork(BACKUP_WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    fun stop(context: Context) {
        val app = context.applicationContext
        Prefs(app).monitoringEnabled = false
        StatusStore.setMonitoring(false)
        app.stopService(Intent(app, MonitorService::class.java))
        WorkManager.getInstance(app).cancelUniqueWork(BACKUP_WORK)
    }
}

/**
 * Foreground service holding the single 60-second polling loop.
 * Android may still delay or kill it under Doze / battery optimisation / OEM task killers;
 * exact 60-second execution cannot be guaranteed, which is why a WorkManager backup exists.
 */
class MonitorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            MonitorController.stop(this)
            stopSelf()
            return START_NOT_STICKY
        }

        val type = when {
            Build.VERSION.SDK_INT >= 34 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            Build.VERSION.SDK_INT >= 29 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MANIFEST
            else -> 0
        }
        ServiceCompat.startForeground(this, Notifier.ID_MONITOR, Notifier.monitorNotification(this), type)
        running = true

        if (loop?.isActive != true) { // never more than one polling loop
            loop = scope.launch {
                val prefs = Prefs(applicationContext)
                while (isActive && prefs.monitoringEnabled) {
                    PollProcessor.poll(applicationContext)
                    delay(Config.POLL_INTERVAL_MS)
                }
                stopSelf()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.startickets.alert.STOP"

        @Volatile
        var running = false
    }
}

/** ~15-minute safety net (WorkManager minimum) used only when the foreground service is not alive. */
class BackupPollWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (MonitorService.running || !Prefs(applicationContext).monitoringEnabled) return Result.success()
        PollProcessor.poll(applicationContext)
        return Result.success()
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Prefs(context).monitoringEnabled) MonitorController.start(context)
    }
}
