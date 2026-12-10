package com.startickets.alert

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.OffsetDateTime

sealed interface FetchResult {
    data class Fresh(val movie: MovieStatus, val raw: String) : FetchResult
    object NotModified : FetchResult
    data class Failure(val reason: String) : FetchResult
}

/**
 * Reads the single cached movie row from Supabase (PostgREST) using the anon key.
 * It never contacts Star Cineplex. Uses If-None-Match so unchanged data costs ~0 bytes.
 */
object StatusRepository {
    private const val COLUMNS =
        "title,url,status,showtimes,booking_url,last_checked_at,last_changed_at,monitoring_status,event_id"

    /** Blocking; call from a background dispatcher. */
    fun fetch(prefs: Prefs): FetchResult {
        if (!Config.isConfigured) return FetchResult.Failure("Supabase is not configured in this build")
        val url = URL("${Config.supabaseUrl}/rest/v1/movie_state?id=eq.${Config.MOVIE_ID}&select=$COLUMNS")
        val conn = url.openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.requestMethod = "GET"
            conn.setRequestProperty("apikey", Config.anonKey)
            conn.setRequestProperty("Accept", "application/vnd.pgrst.object+json")
            val cachedEtag = prefs.etag
            if (cachedEtag != null && prefs.cachedJson != null) conn.setRequestProperty("If-None-Match", cachedEtag)

            when (val code = conn.responseCode) {
                304 -> FetchResult.NotModified
                200 -> {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    conn.getHeaderField("ETag")?.let { prefs.etag = it }
                    FetchResult.Fresh(parse(body), body)
                }
                else -> FetchResult.Failure("Server returned HTTP $code")
            }
        } catch (e: Exception) {
            FetchResult.Failure(e.message ?: e.javaClass.simpleName)
        } finally {
            conn.disconnect()
        }
    }

    fun parse(json: String): MovieStatus {
        val o = JSONObject(json)
        val arr = o.optJSONArray("showtimes")
        val times = buildList {
            if (arr != null) for (i in 0 until arr.length()) add(arr.optString(i))
        }
        return MovieStatus(
            title = if (o.isNull("title")) "Avengers: Doomsday" else o.getString("title"),
            url = if (o.isNull("url")) Config.MOVIE_URL else o.getString("url"),
            status = if (o.isNull("status")) "unknown" else o.getString("status"),
            showtimes = times,
            bookingUrl = if (o.isNull("booking_url")) null else o.getString("booking_url").ifBlank { null },
            lastCheckedAtMs = ts(o, "last_checked_at"),
            lastChangedAtMs = ts(o, "last_changed_at"),
            monitoringStatus = if (o.isNull("monitoring_status")) "ok" else o.getString("monitoring_status"),
            eventId = if (o.isNull("event_id")) null else o.getLong("event_id"),
        )
    }

    private fun ts(o: JSONObject, key: String): Long? =
        if (o.isNull(key)) null
        else runCatching { OffsetDateTime.parse(o.getString(key)).toInstant().toEpochMilli() }.getOrNull()
}
