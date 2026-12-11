package com.startickets.alert

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class MovieDef(val id: String, val title: String, val url: String)

object Config {
    /** Monitored movies. The backend (check-tickets) checks the same list every minute. */
    val MOVIES = listOf(
        MovieDef("avengers-doomsday", "Avengers: Doomsday", "https://starcineplex.com/movies/avengers-doomsday"),
        MovieDef("dune-part-three", "Dune: Part Three", "https://starcineplex.com/movies/dune-part-three"),
    )
    const val POLL_INTERVAL_MS = 60_000L

    /** Backend heartbeat is ~5 min when nothing changes; beyond this the backend is considered stale. */
    const val STALE_AFTER_MS = 20 * 60_000L

    fun movieDef(id: String): MovieDef = MOVIES.firstOrNull { it.id == id } ?: MOVIES[0]

    val supabaseUrl: String get() = BuildConfig.SUPABASE_URL
    val anonKey: String get() = BuildConfig.SUPABASE_ANON_KEY
    val isConfigured: Boolean get() = supabaseUrl.startsWith("https://") && anonKey.isNotBlank()
}

data class MovieStatus(
    val id: String,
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

    /** Event id of the last ticket release we notified about, per movie (dedupe key). */
    fun lastNotifiedEventId(movieId: String): Long = sp.getLong("last_event_$movieId", -1L)

    fun setLastNotifiedEventId(movieId: String, eventId: Long) {
        sp.edit().putLong("last_event_$movieId", eventId).apply()
    }

    var cachedJson: String?
        get() = sp.getString("cache_v2", null)
        set(v) = sp.edit().putString("cache_v2", v).apply()

    var etag: String?
        get() = sp.getString("etag_v2", null)
        set(v) = sp.edit().putString("etag_v2", v).apply()
}

data class Snapshot(
    val movies: List<MovieStatus> = emptyList(),
    val checking: Boolean = false,
    val networkError: String? = null,
    val lastAppCheckMs: Long = 0L,
) {
    fun movie(id: String): MovieStatus? = movies.firstOrNull { it.id == id }
}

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
            runCatching { StatusRepository.parseList(raw) }.onSuccess { list -> _state.value = Snapshot(movies = list) }
        }
    }

    fun update(f: (Snapshot) -> Snapshot) = _state.update(f)

    fun setMonitoring(enabled: Boolean) {
        _monitoring.value = enabled
    }
}
