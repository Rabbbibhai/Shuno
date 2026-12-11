package com.startickets.alert

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.OffsetDateTime

sealed interface FetchResult {
    data class Fresh(val movies: List<MovieStatus>, val raw: String) : FetchResult
    object NotModified : FetchResult
    data class Failure(val reason: String) : FetchResult
}

/**
 * Reads the cached movie rows from Supabase (PostgREST) using the anon key, in ONE request.
 * It never contacts Star Cineplex. Uses If-None-Match so unchanged data costs ~0 bytes.
 */
object StatusRepository {
    private const val COLUMNS =
        "id,title,url,status,showtimes,booking_url,last_checked_at,last_changed_at,monitoring_status,event_id"

    /** Blocking; call from a background dispatcher. */
    fun fetch(prefs: Prefs): FetchResult {
        if (!Config.isConfigured) return FetchResult.Failure("Supabase is not configured in this build")
        val ids = Config.MOVIES.joinToString(",") { it.id }
        val url = URL("${Config.supabaseUrl}/rest/v1/movie_state?id=in.($ids)&select=$COLUMNS")
        val conn = url.openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.requestMethod = "GET"
            conn.setRequestProperty("apikey", Config.anonKey)
            conn.setRequestProperty("Accept", "application/json")
            val cachedEtag = prefs.etag
            if (cachedEtag != null && prefs.cachedJson != null) conn.setRequestProperty("If-None-Match", cachedEtag)

            when (val code = conn.responseCode) {
                304 -> FetchResult.NotModified
                200 -> {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val movies = parseList(body)
                    conn.getHeaderField("ETag")?.let { prefs.etag = it }
                    FetchResult.Fresh(movies, body)
                }
                else -> FetchResult.Failure("Server returned HTTP $code")
            }
        } catch (e: Exception) {
            FetchResult.Failure(e.message ?: e.javaClass.simpleName)
        } finally {
            conn.disconnect()
        }
    }

    /** Parses the JSON array and returns movies in the order of [Config.MOVIES]. */
    fun parseList(json: String): List<MovieStatus> {
        val arr = JSONArray(json)
        val byId = HashMap<String, MovieStatus>()
        for (i in 0 until arr.length()) {
            val m = parseOne(arr.getJSONObject(i))
            byId[m.id] = m
        }
        return Config.MOVIES.mapNotNull { byId[it.id] }
    }

    private fun parseOne(o: JSONObject): MovieStatus {
        val arr = o.optJSONArray("showtimes")
        val times = buildList {
            if (arr != null) for (i in 0 until arr.length()) add(arr.optString(i))
        }
        val id = o.getString("id")
        val def = Config.movieDef(id)
        return MovieStatus(
            id = id,
            title = if (o.isNull("title")) def.title else o.getString("title"),
            url = if (o.isNull("url")) def.url else o.getString("url"),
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
