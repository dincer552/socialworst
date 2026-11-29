package com.dincer552.hattrickssh

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Durable diagnostics for the complete My App Store lifecycle.
 *
 * The global timeline is intentionally independent from update sessions:
 * queue clicks, Activity lifecycle, worker callbacks and exceptions are kept
 * even when no update session is currently active.
 */
object StoreUpdateTrace {
    private const val TAG = "MyAppStoreDiagnostics"
    private const val PREFS = "store_update_trace"
    private const val KEY_SESSIONS = "sessions"
    private const val KEY_TIMELINE = "timeline"
    private const val MAX_SESSIONS = 12
    private const val MAX_SESSION_EVENTS = 140
    private const val MAX_TIMELINE_EVENTS = 900
    private const val MAX_STACK_CHARS = 9000
    private val lock = Any()

    @Volatile private var activeSessionId: String? = null
    @Volatile private var sessionStartedAt: Long = 0L

    fun startSession(
        context: Context,
        appId: String,
        packageName: String,
        versionName: String? = null,
        versionCode: Long? = null,
        reason: String = "user_tap"
    ): String {
        val id = UUID.randomUUID().toString().take(8)
        val now = System.currentTimeMillis()
        synchronized(lock) {
            activeSessionId = id
            sessionStartedAt = now
            val session = JSONObject()
                .put("id", id)
                .put("startedAt", iso(now))
                .put("startedAtMs", now)
                .put("appId", appId)
                .put("packageName", packageName)
                .put("versionName", versionName ?: JSONObject.NULL)
                .put("versionCode", versionCode ?: JSONObject.NULL)
                .put("reason", reason)
                .put("storeVersion", BuildConfig.VERSION_NAME)
                .put("storeVersionCode", BuildConfig.VERSION_CODE)
                .put("sdk", Build.VERSION.SDK_INT)
                .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
                .put("events", JSONArray())
            persistSession(context, session, prepend = true)
        }
        event(context, "session_start", "ok", "Pipeline started ($reason)", extra = mapOf(
            "appId" to appId, "packageName" to packageName,
            "versionName" to versionName, "versionCode" to versionCode
        ))
        return id
    }

    /** Records an event whether or not an update session is active. */
    fun record(
        context: Context,
        stage: String,
        status: String,
        message: String = "",
        code: Int? = null,
        extra: Map<String, Any?> = emptyMap()
    ) {
        val now = System.currentTimeMillis()
        val sid = activeSessionId
        val entry = JSONObject()
            .put("id", UUID.randomUUID().toString().take(8))
            .put("t", iso(now))
            .put("ms", now)
            .put("sessionId", sid ?: JSONObject.NULL)
            .put("stage", stage)
            .put("status", status)
            .put("message", message.take(3000))
        if (code != null) entry.put("code", code)
        extra.forEach { (key, value) ->
            when (value) {
                null -> entry.put(key, JSONObject.NULL)
                is Number, is Boolean, is String -> entry.put(key, value.toStringSafe())
                else -> entry.put(key, value.toString().take(2000))
            }
        }
        Log.i(TAG, "[$sid] $stage/$status code=$code $message")
        synchronized(lock) {
            appendTimeline(context, entry)
            if (sid != null) appendToSession(context, sid, entry)
        }
    }

    /** Update-session event; also always enters the global timeline. */
    fun event(
        context: Context,
        stage: String,
        status: String,
        message: String = "",
        code: Int? = null,
        extra: Map<String, Any?> = emptyMap()
    ) = record(context, stage, status, message, code, extra)

    fun exception(
        context: Context,
        stage: String,
        error: Throwable,
        extra: Map<String, Any?> = emptyMap()
    ) {
        val writer = StringWriter()
        error.printStackTrace(PrintWriter(writer))
        val details = LinkedHashMap<String, Any?>()
        details.putAll(extra)
        details["exceptionClass"] = error.javaClass.name
        details["exceptionMessage"] = error.message ?: "(no message)"
        details["stackTrace"] = writer.toString().take(MAX_STACK_CHARS)
        var cause = error.cause
        var depth = 0
        while (cause != null && depth < 5) {
            details["cause$depth"] = "${cause.javaClass.name}: ${cause.message}"
            cause = cause.cause
            depth++
        }
        record(context, stage, "exception", error.message ?: error.javaClass.simpleName, extra = details)
    }

    fun endSession(context: Context, status: String, message: String = "") {
        event(context, "session_end", status, message)
        synchronized(lock) {
            val sid = activeSessionId
            if (sid != null) {
                val sessions = loadSessions(context)
                for (i in 0 until sessions.length()) {
                    val session = sessions.optJSONObject(i) ?: continue
                    if (session.optString("id") == sid) {
                        session.put("endedAt", iso(System.currentTimeMillis()))
                        session.put("finalStatus", status)
                        session.put("finalMessage", message)
                        rewriteSession(context, session)
                        break
                    }
                }
            }
            activeSessionId = null
            sessionStartedAt = 0L
        }
    }

    fun exportJson(context: Context): String {
        val queuePrefs = context.getSharedPreferences("store_manual_update_queue", Context.MODE_PRIVATE)
        val updatePrefs = context.getSharedPreferences(StoreUpdateNotifications.PREFS, Context.MODE_PRIVATE)
        val queue = jsonArrayFromString(queuePrefs.getString("queue_ids", "[]"))
        val ready = StoreUpdateNotifications.readyAppIds(context)
        val pendingObject = try {
            JSONObject(updatePrefs.getString(StoreUpdateNotifications.PENDING, "{}") ?: "{}")
        } catch (_: Exception) { JSONObject() }
        val pending = JSONArray()
        val pendingKeys = pendingObject.keys()
        while (pendingKeys.hasNext()) {
            val key = pendingKeys.next()
            val item = pendingObject.optJSONObject(key) ?: continue
            pending.put(JSONObject()
                .put("key", key)
                .put("downloadId", item.optLong("downloadId"))
                .put("appId", item.optString("appId"))
                .put("packageName", item.optString("packageName"))
                .put("versionCode", item.optLong("versionCode")))
        }
        val downloadId = queuePrefs.getLong("active_download_id", -1L)
        val root = JSONObject()
            .put("schemaVersion", 2)
            .put("exportedAt", iso(System.currentTimeMillis()))
            .put("storeVersion", BuildConfig.VERSION_NAME)
            .put("storeVersionCode", BuildConfig.VERSION_CODE)
            .put("sdk", Build.VERSION.SDK_INT)
            .put("release", Build.VERSION.RELEASE)
            .put("manufacturer", Build.MANUFACTURER)
            .put("device", Build.MODEL)
            .put("appPackage", context.packageName)
            .put("canRequestPackageInstalls", if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.packageManager.canRequestPackageInstalls() else true)
            .put("activeSessionId", activeSessionId ?: JSONObject.NULL)
            .put("queueState", JSONObject()
                .put("queuedAppIds", queue)
                .put("activeDownloadId", if (downloadId > 0) downloadId else JSONObject.NULL)
                .put("activeDownloadAppId", queuePrefs.getString("active_app_id", JSONObject.NULL.toString()))
                .put("installingAppId", queuePrefs.getString("installing_app_id", JSONObject.NULL.toString()))
                .put("installStartedAtMs", queuePrefs.getLong("install_started_at", 0L))
                .put("installQueueActive", queuePrefs.getBoolean("install_queue_active", false))
                .put("readyAppIds", JSONArray(ready))
                .put("pendingBackgroundDownloads", pending))
            .put("timeline", loadTimeline(context))
            .put("sessions", loadSessions(context))
        return root.toString(2)
    }

    fun timelineCount(context: Context): Int = synchronized(lock) { loadTimeline(context).length() }

    fun clear(context: Context) {
        synchronized(lock) {
            activeSessionId = null
            sessionStartedAt = 0L
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_SESSIONS, "[]")
                .putString(KEY_TIMELINE, "[]")
                .apply()
        }
        record(context, "diagnostics", "cleared", "Log history cleared by user")
    }

    /** Share a JSON file through FileProvider; avoids oversized Intent extras. */
    fun shareIntent(context: Context): Intent {
        val directory = File(context.cacheDir, "store-logs")
        if (!directory.exists() && !directory.mkdirs()) {
            throw IllegalStateException("Log paylaşım klasörü oluşturulamadı.")
        }
        val file = File(directory, "my-app-store-diagnostics-${System.currentTimeMillis()}.json")
        file.writeText(exportJson(context), Charsets.UTF_8)
        val uri: Uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        return Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_SUBJECT, "My App Store sistem tanılama logu")
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = android.content.ClipData.newUri(context.contentResolver, "My App Store log", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun appendTimeline(context: Context, entry: JSONObject) {
        val timeline = loadTimeline(context)
        timeline.put(entry)
        while (timeline.length() > MAX_TIMELINE_EVENTS) {
            val trimmed = JSONArray()
            for (i in timeline.length() - MAX_TIMELINE_EVENTS until timeline.length()) {
                trimmed.put(timeline.get(i))
            }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_TIMELINE, trimmed.toString()).apply()
            return
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_TIMELINE, timeline.toString()).apply()
    }

    private fun appendToSession(context: Context, sessionId: String, entry: JSONObject) {
        val sessions = loadSessions(context)
        val session = (0 until sessions.length())
            .mapNotNull { sessions.optJSONObject(it) }
            .firstOrNull { it.optString("id") == sessionId } ?: return
        val events = session.optJSONArray("events") ?: JSONArray()
        events.put(JSONObject(entry.toString()))
        while (events.length() > MAX_SESSION_EVENTS) {
            val trimmed = JSONArray()
            for (i in 1 until events.length()) trimmed.put(events.get(i))
            session.put("events", trimmed)
            break
        }
        if (events.length() <= MAX_SESSION_EVENTS) session.put("events", events)
        session.put("lastStage", entry.optString("stage"))
        session.put("lastStatus", entry.optString("status"))
        session.put("updatedAt", entry.optString("t"))
        rewriteSession(context, session)
    }

    private fun loadTimeline(context: Context): JSONArray {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TIMELINE, "[]") ?: "[]"
        return try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
    }

    private fun loadSessions(context: Context): JSONArray {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_SESSIONS, "[]") ?: "[]"
        return try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
    }

    private fun jsonArrayFromString(raw: String?): JSONArray =
        try { JSONArray(raw ?: "[]") } catch (_: Exception) { JSONArray() }

    private fun persistSession(context: Context, session: JSONObject, prepend: Boolean) {
        val sessions = loadSessions(context)
        val next = JSONArray()
        if (prepend) next.put(session)
        for (i in 0 until sessions.length()) {
            if (next.length() >= MAX_SESSIONS) break
            next.put(sessions.getJSONObject(i))
        }
        if (!prepend && next.length() < MAX_SESSIONS) next.put(session)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_SESSIONS, next.toString()).apply()
    }

    private fun rewriteSession(context: Context, session: JSONObject) {
        val sessions = loadSessions(context)
        val next = JSONArray()
        val id = session.optString("id")
        var replaced = false
        for (i in 0 until sessions.length()) {
            val current = sessions.getJSONObject(i)
            if (current.optString("id") == id) {
                next.put(session)
                replaced = true
            } else next.put(current)
        }
        if (!replaced) next.put(session)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_SESSIONS, next.toString()).apply()
    }

    private fun iso(ms: Long): String {
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return format.format(Date(ms))
    }

    private fun Any.toStringSafe(): Any = when (this) {
        is String -> take(4000)
        else -> this
    }
}
