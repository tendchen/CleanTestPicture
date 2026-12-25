package com.tendchen.cleantestpicture.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.max

/**
 * Unified cross-platform usage statistics snapshot distinguishing Android (手機版)
 * and Web (網頁版) daily counts, cumulative totals, and unique users.
 */
data class UsageStatsSnapshot(
    val dateKey: String,
    val androidToday: Long = 0L,
    val androidTotal: Long = 0L,
    val androidUsers: Long = 0L,
    val webToday: Long = 0L,
    val webTotal: Long = 0L,
    val webUsers: Long = 0L,
    val syncEndpoint: String = "",
    val isCloudSynced: Boolean = false,
    val syncStatusMessage: String = "本機統計模式（填入 Cloudflare Worker API 網址後即可跨裝置即時同步）"
) {
    val combinedToday: Long get() = androidToday + webToday
    val combinedTotal: Long get() = androidTotal + webTotal
    val combinedUsers: Long get() = androidUsers + webUsers
}

/**
 * Pure-Kotlin helpers for formatting dates, rolling over daily counts, and parsing
 * both Firebase Realtime Database JSON and the bundled Node.js `/api/stats` JSON.
 */
internal object UsageStatsCodec {

    fun todayKey(nowMillis: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(nowMillis))

    fun isFirebaseRtdbUrl(url: String): Boolean {
        val lower = url.trim().lowercase(Locale.US)
        return lower.contains("firebaseio.com") || lower.contains("firebasedatabase.app")
    }

    fun normalizeBaseUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        return if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }

    /**
     * Parses a unified stats JSON returned by `web/server.js` (`/api/stats` or `/api/stats/hit`).
     */
    fun parseServerStatsJson(
        jsonText: String,
        todayKey: String,
        syncEndpoint: String
    ): UsageStatsSnapshot {
        val root = JSONObject(jsonText)
        val androidObj = root.optJSONObject("android") ?: JSONObject()
        val webObj = root.optJSONObject("web") ?: JSONObject()

        return UsageStatsSnapshot(
            dateKey = root.optString("date", todayKey).ifBlank { todayKey },
            androidToday = androidObj.optLong("today", 0L),
            androidTotal = androidObj.optLong("total", 0L),
            androidUsers = androidObj.optLong("users", 0L),
            webToday = webObj.optLong("today", 0L),
            webTotal = webObj.optLong("total", 0L),
            webUsers = webObj.optLong("users", 0L),
            syncEndpoint = syncEndpoint,
            isCloudSynced = true,
            syncStatusMessage = "已與雲端統計伺服器即時同步"
        )
    }

    /**
     * Parses a Firebase Realtime Database `/usage_stats.json` payload.
     */
    fun parseFirebaseStatsJson(
        jsonText: String,
        todayKey: String,
        syncEndpoint: String
    ): UsageStatsSnapshot {
        val clean = jsonText.trim()
        val root = if (clean.isEmpty() || clean == "null") JSONObject() else JSONObject(clean)

        val androidObj = root.optJSONObject("android") ?: JSONObject()
        val webObj = root.optJSONObject("web") ?: JSONObject()

        val androidDaily = androidObj.optJSONObject("daily")
        val webDaily = webObj.optJSONObject("daily")
        val androidUserMap = androidObj.optJSONObject("users")
        val webUserMap = webObj.optJSONObject("users")

        return UsageStatsSnapshot(
            dateKey = todayKey,
            androidToday = androidDaily?.optLong(todayKey, 0L) ?: 0L,
            androidTotal = androidObj.optLong("total", 0L),
            androidUsers = (androidUserMap?.length() ?: 0).toLong(),
            webToday = webDaily?.optLong(todayKey, 0L) ?: 0L,
            webTotal = webObj.optLong("total", 0L),
            webUsers = (webUserMap?.length() ?: 0).toLong(),
            syncEndpoint = syncEndpoint,
            isCloudSynced = true,
            syncStatusMessage = "已與 Firebase 即時資料庫同步"
        )
    }
}

/**
 * Tracks Android usage counts locally and optionally synchronizes cross-platform
 * (Android + Web) usage counts & unique user counts with either:
 * 1. The bundled Node.js web/stats server (`http(s)://<host>/api/stats`), or
 * 2. A Firebase Realtime Database REST URL (`https://<project>.firebasedatabase.app`).
 */
class UsageStatsRepository(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    companion object {
        /**
         * Optional default Cloudflare Worker URL (e.g. "https://clean-exam-stats.yourname.workers.dev").
         * Leave blank to let users enter/override it inside the ⓘ Info dialog at runtime.
         */
        const val DEFAULT_STATS_API_URL = "https://cleantestpicture.tend-chen.workers.dev"

        private const val PREFS_NAME = "clean_exam_usage_stats"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_SYNC_ENDPOINT = "sync_endpoint"
        private const val KEY_LAST_DATE = "last_date"
        private const val KEY_LOCAL_ANDROID_TODAY = "local_android_today"
        private const val KEY_LOCAL_ANDROID_TOTAL = "local_android_total"
        private const val KEY_CACHED_WEB_DATE = "cached_web_date"
        private const val KEY_CACHED_WEB_TODAY = "cached_web_today"
        private const val KEY_CACHED_WEB_TOTAL = "cached_web_total"
        private const val KEY_CACHED_WEB_USERS = "cached_web_users"
        private const val KEY_CACHED_ANDROID_USERS = "cached_android_users"

        private const val CONNECT_TIMEOUT_MS = 8_000
        private const val READ_TIMEOUT_MS = 10_000
    }

    fun getOrCreateDeviceId(): String {
        val existing = prefs.getString(KEY_DEVICE_ID, null)
        if (!existing.isNullOrBlank()) return existing
        val created = "and_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        prefs.edit { putString(KEY_DEVICE_ID, created) }
        return created
    }

    fun getSyncEndpoint(): String {
        val saved = prefs.getString(KEY_SYNC_ENDPOINT, "").orEmpty()
        return saved.ifBlank { DEFAULT_STATS_API_URL }
    }

    fun saveSyncEndpoint(rawUrl: String): String {
        val normalized = UsageStatsCodec.normalizeBaseUrl(rawUrl)
        prefs.edit { putString(KEY_SYNC_ENDPOINT, normalized) }
        return normalized
    }

    /**
     * Loads the immediately available local/cached snapshot without network I/O.
     */
    fun loadCachedSnapshot(): UsageStatsSnapshot {
        val today = UsageStatsCodec.todayKey()
        val lastDate = prefs.getString(KEY_LAST_DATE, "").orEmpty()
        val androidToday = if (lastDate == today) prefs.getLong(KEY_LOCAL_ANDROID_TODAY, 0L) else 0L
        val androidTotal = prefs.getLong(KEY_LOCAL_ANDROID_TOTAL, 0L)
        val androidUsers = max(1L, prefs.getLong(KEY_CACHED_ANDROID_USERS, 1L))

        val cachedWebDate = prefs.getString(KEY_CACHED_WEB_DATE, "").orEmpty()
        val webToday = if (cachedWebDate == today) prefs.getLong(KEY_CACHED_WEB_TODAY, 0L) else 0L
        val webTotal = prefs.getLong(KEY_CACHED_WEB_TOTAL, 0L)
        val webUsers = prefs.getLong(KEY_CACHED_WEB_USERS, 0L)

        val endpoint = getSyncEndpoint()
        return UsageStatsSnapshot(
            dateKey = today,
            androidToday = androidToday,
            androidTotal = androidTotal,
            androidUsers = androidUsers,
            webToday = webToday,
            webTotal = webTotal,
            webUsers = webUsers,
            syncEndpoint = endpoint,
            isCloudSynced = false,
            syncStatusMessage = if (endpoint.isBlank()) {
                "本機統計模式（填入雲端同步網址即可即時合計手機版與網頁版）"
            } else {
                "正在連線同步中…"
            }
        )
    }

    /**
     * Records a new Android usage session locally, and if a sync endpoint is configured,
     * increments and fetches the live combined Android + Web counts.
     */
    suspend fun recordSessionAndSync(): UsageStatsSnapshot = withContext(Dispatchers.IO) {
        val today = UsageStatsCodec.todayKey()
        val deviceId = getOrCreateDeviceId()

        // 1. Always increment local counters first so offline use is never lost
        val lastDate = prefs.getString(KEY_LAST_DATE, "").orEmpty()
        val newLocalToday = if (lastDate == today) {
            prefs.getLong(KEY_LOCAL_ANDROID_TODAY, 0L) + 1L
        } else {
            1L
        }
        val newLocalTotal = prefs.getLong(KEY_LOCAL_ANDROID_TOTAL, 0L) + 1L

        prefs.edit {
            putString(KEY_LAST_DATE, today)
            putLong(KEY_LOCAL_ANDROID_TODAY, newLocalToday)
            putLong(KEY_LOCAL_ANDROID_TOTAL, newLocalTotal)
            if (prefs.getLong(KEY_CACHED_ANDROID_USERS, 0L) < 1L) {
                putLong(KEY_CACHED_ANDROID_USERS, 1L)
            }
        }

        val endpoint = getSyncEndpoint()
        if (endpoint.isBlank()) {
            return@withContext loadCachedSnapshot()
        }

        try {
            val remote = if (UsageStatsCodec.isFirebaseRtdbUrl(endpoint)) {
                recordAndFetchFirebase(endpoint, deviceId, today)
            } else {
                recordAndFetchCustomServer(endpoint, deviceId, today)
            }
            cacheRemoteSnapshot(remote)
            remote
        } catch (e: Exception) {
            loadCachedSnapshot().copy(
                isCloudSynced = false,
                syncStatusMessage = "同步失敗（改顯示本機快取）：${e.localizedMessage ?: "請檢查網址或網路"}"
            )
        }
    }

    /**
     * Fetches the latest cross-platform counts without incrementing the counter.
     */
    suspend fun refreshStats(): UsageStatsSnapshot = withContext(Dispatchers.IO) {
        val today = UsageStatsCodec.todayKey()
        val endpoint = getSyncEndpoint()
        if (endpoint.isBlank()) {
            return@withContext loadCachedSnapshot()
        }

        try {
            val remote = if (UsageStatsCodec.isFirebaseRtdbUrl(endpoint)) {
                val body = httpRequest("$endpoint/usage_stats.json", "GET", null)
                UsageStatsCodec.parseFirebaseStatsJson(body, today, endpoint)
            } else {
                val body = httpRequest("$endpoint/api/stats?date=$today", "GET", null)
                UsageStatsCodec.parseServerStatsJson(body, today, endpoint)
            }
            cacheRemoteSnapshot(remote)
            remote
        } catch (e: Exception) {
            loadCachedSnapshot().copy(
                isCloudSynced = false,
                syncStatusMessage = "無法連線同步伺服器：${e.localizedMessage ?: "請檢查網路或網址"}"
            )
        }
    }

    private fun recordAndFetchCustomServer(
        baseUrl: String,
        deviceId: String,
        today: String
    ): UsageStatsSnapshot {
        val payload = JSONObject()
            .put("platform", "android")
            .put("deviceId", deviceId)
            .put("date", today)
            .toString()
        val body = httpRequest("$baseUrl/api/stats/hit", "POST", payload)
        return UsageStatsCodec.parseServerStatsJson(body, today, baseUrl)
    }

    private fun recordAndFetchFirebase(
        baseUrl: String,
        deviceId: String,
        today: String
    ): UsageStatsSnapshot {
        val currentText = httpRequest("$baseUrl/usage_stats.json", "GET", null)
        val current = UsageStatsCodec.parseFirebaseStatsJson(currentText, today, baseUrl)

        val nextAndroidToday = current.androidToday + 1L
        val nextAndroidTotal = current.androidTotal + 1L

        val patchBody = JSONObject()
            .put("total", nextAndroidTotal)
            .put("daily/$today", nextAndroidToday)
            .put("users/$deviceId", true)
            .toString()

        httpRequest("$baseUrl/usage_stats/android.json", "PATCH", patchBody)

        val refreshedText = httpRequest("$baseUrl/usage_stats.json", "GET", null)
        return UsageStatsCodec.parseFirebaseStatsJson(refreshedText, today, baseUrl)
    }

    private fun cacheRemoteSnapshot(remote: UsageStatsSnapshot) {
        prefs.edit {
            putString(KEY_LAST_DATE, remote.dateKey)
            putLong(KEY_LOCAL_ANDROID_TODAY, max(remote.androidToday, prefs.getLong(KEY_LOCAL_ANDROID_TODAY, 0L)))
            putLong(KEY_LOCAL_ANDROID_TOTAL, max(remote.androidTotal, prefs.getLong(KEY_LOCAL_ANDROID_TOTAL, 0L)))
            putLong(KEY_CACHED_ANDROID_USERS, max(1L, remote.androidUsers))
            putString(KEY_CACHED_WEB_DATE, remote.dateKey)
            putLong(KEY_CACHED_WEB_TODAY, remote.webToday)
            putLong(KEY_CACHED_WEB_TOTAL, remote.webTotal)
            putLong(KEY_CACHED_WEB_USERS, remote.webUsers)
        }
    }

    private fun httpRequest(urlString: String, method: String, jsonBody: String?): String {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doInput = true
            setRequestProperty("Accept", "application/json")
            if (method == "PATCH") {
                requestMethod = "POST"
                setRequestProperty("X-HTTP-Method-Override", "PATCH")
            } else {
                requestMethod = method
            }
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
        }

        try {
            if (jsonBody != null) {
                OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { writer ->
                    writer.write(jsonBody)
                    writer.flush()
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.let { input ->
                BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8)).use { it.readText() }
            }.orEmpty()
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code")
            }
            return text
        } finally {
            conn.disconnect()
        }
    }
}
