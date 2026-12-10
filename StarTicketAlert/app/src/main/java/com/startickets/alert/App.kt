package com.startickets.alert

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

object Config {
    const val MOVIE_ID = "avengers-doomsday"
    const val MOVIE_URL = "https://starcineplex.com/movies/avengers-doomsday"
    const val POLL_INTERVAL_MS = 60_000L

    /** Backend heartbeat is ~5 min when nothing changes; beyond this the backend is considered stale. */
    const val STALE_AFTER_MS = 20 * 60_000L

    val supabaseUrl: String get() = BuildConfig.SUPABASE_URL
    val anonKey: String get() = BuildConfig.SUPABASE_ANON_KEY
    val isConfigured: Boolean get() = supabaseUrl.startsWith("https://") && anonKey.isNotBlank()
}

data class MovieStatus(
    val title: String,
    val url: String,
    val status: String, // unknown | coming_soon | available
    val showtimes: List<String>,
    val bookingUrl: String?,
    val lastCheckedAtMs: Long?,
    val lastChangedAtMs: Long?,
    val monitoringStatus: String, // ok | degraded | rate_limited | blocked
    val eventId: Long?,
) {
    val isAvailable: Boolean get() = status == "available"
}

class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("star_ticket_alert", Context.MODE_PRIVATE)

    var monitoringEnabled: Boolean
        get() = sp.getBoolean("monitoring", false)
        set(v) = sp.edit().putBoolean("monitoring", v).apply()

    var notificationsEnabled: Boolean
        get() = sp.getBoolean("notifications", true)
        set(v) = sp.edit().putBoolean("notifications", v).apply()

    /** Event id of the last ticket release we notified about (dedupe key). */
    var lastNotifiedEventId: Long
        get() = sp.getLong("last_event", -1L)
        set(v) = sp.edit().putLong("last_event", v).apply()

    var cachedJson: String?
        get() = sp.getString("cache", null)
        set(v) = sp.edit().putString("cache", v).apply()

    var etag: String?
        get() = sp.getString("etag", null)
        set(v) = sp.edit().putString("etag", v).apply()
}

data class Snapshot(
    val movie: MovieStatus? = null,
    val checking: Boolean = false,
    val networkError: String? = null,
    val lastAppCheckMs: Long = 0L,
)

/** Single in-process source of truth for the UI. Updated only by [PollProcessor]. */
object StatusStore {
    private val _state = MutableStateFlow(Snapshot())
    val state: StateFlow<Snapshot> = _state.asStateFlow()

    private val _monitoring = MutableStateFlow(false)
    val monitoring: StateFlow<Boolean> = _monitoring.asStateFlow()

    private var loaded = false

    @Synchronized
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val prefs = Prefs(context)
        _monitoring.value = prefs.monitoringEnabled
        prefs.cachedJson?.let { raw ->
            runCatching { StatusRepository.parse(raw) }.onSuccess { m -> _state.value = Snapshot(movie = m) }
        }
    }

    fun update(f: (Snapshot) -> Snapshot) = _state.update(f)

    fun setMonitoring(enabled: Boolean) {
        _monitoring.value = enabled
    }
}
