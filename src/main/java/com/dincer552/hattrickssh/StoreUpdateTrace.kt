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
 * The global timeline is independent from update sessions so queue clicks,
 * Activity lifecycle, PackageInstaller callbacks, DownloadManager HTTP status
 * codes, worker callbacks and exceptions are always recorded.
 */
object StoreUpdateTrace {
    private const val TAG = "MyAppStoreDiagnostics"
    private const val PREFS = "store_update_trace"
    private const val KEY_SESSIONS = "sessions"
    private const val KEY_TIMELINE = "timeline"
    private const val MAX_SESSIONS = 16
    private const val MAX_SESSION_EVENTS = 160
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
        event(
            context, "session_start", "ok", "Pipeline started ($reason)",
            extra = mapOf(
                "appId" to appId,
                "packageName" to packageName,
                "versionName" to versionName,
                "versionCode" to versionCode,
                "startedAtMs" to now
            )
        )
        return id
    }

    /** Records an event whether or not an update session is active. */
    fun record(
        context: Context,
        stage: String,
        status: String,
        message: String = "",
        code: Int? = null,
        extra: Map<String, Any?> = emptyMap(),
        explicitSessionId: String? = null
    ) {
        val now = System.currentTimeMillis()
        val sid = explicitSessionId ?: activeSessionId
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
        // Attach lightweight queue snapshot when callers don't supply one.
        if (!extra.containsKey("queueState")) {
            val queueSnapshot = readQueueSummary(context)
            if (queueSnapshot != null) entry.put("queueState", queueSnapshot)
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
        extra: Map<String, Any?> = emptyMap(),
        explicitSessionId: String? = null
    ) = record(context, stage, status, message, code, extra, explicitSessionId)

    /** Structured lifecycle event helper carrying all diagnostic fields requested. */
    fun pipelineEvent(
        context: Context,
        stage: String,
        status: String,
        message: String,
        appId: String? = null,
        packageName: String? = null,
        versionCode: Long? = null,
        downloadId: Long? = null,
        installerSessionId: Int? = null,
        startedAtMs: Long? = null,
        endedAtMs: Long? = null,
        httpCode: Int? = null,
        installStatusCode: Int? = null,
        errorDetail: String? = null,
        queueState: String? = null,
        extra: Map<String, Any?> = emptyMap(),
        explicitSessionId: String? = null
    ) {
        val merged = LinkedHashMap<String, Any?>()
        if (appId != null) merged["appId"] = appId
        if (packageName != null) merged["packageName"] = packageName
        if (versionCode != null) merged["versionCode"] = versionCode
        if (downloadId != null && downloadId > 0L) merged["downloadId"] = downloadId
        if (installerSessionId != null && installerSessionId > 0) merged["installerSessionId"] = installerSessionId
        if (startedAtMs != null && startedAtMs > 0L) merged["startedAtMs"] = startedAtMs
        if (endedAtMs != null && endedAtMs > 0L) {
            merged["endedAtMs"] = endedAtMs
            if (startedAtMs != null && startedAtMs > 0L) {
                merged["durationMs"] = (endedAtMs - startedAtMs).coerceAtLeast(0L)
            }
        }
        if (httpCode != null) merged["httpCode"] = httpCode
        if (installStatusCode != null) merged["installStatusCode"] = installStatusCode
        if (!errorDetail.isNullOrBlank()) merged["errorDetail"] = errorDetail
        if (!queueState.isNullOrBlank()) merged["queueState"] = queueState
        merged.putAll(extra)
        val primaryCode = installStatusCode ?: httpCode
        record(context, stage, status, message, code = primaryCode, extra = merged, explicitSessionId = explicitSessionId)
    }

    fun exception(
        context: Context,
        stage: String,
        error: Throwable,
        extra: Map<String, Any?> = emptyMap(),
        explicitSessionId: String? = null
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
        record(
            context, stage, "exception",
            error.message ?: error.javaClass.simpleName,
            extra = details,
            explicitSessionId = explicitSessionId
        )
    }

    fun endSession(context: Context, status: String, message: String = "", explicitSessionId: String? = null) {
        val endedAt = System.currentTimeMillis()
        val targetId = explicitSessionId ?: activeSessionId
        event(
            context, "session_end", status, message,
            extra = mapOf(
                "startedAtMs" to sessionStartedAt.takeIf { it > 0L },
                "endedAtMs" to endedAt,
                "durationMs" to if (sessionStartedAt > 0L) (endedAt - sessionStartedAt).coerceAtLeast(0L) else null
            ),
            explicitSessionId = targetId
        )
        synchronized(lock) {
            if (targetId != null) {
                val sessions = loadSessions(context)
                for (i in 0 until sessions.length()) {
                    val session = sessions.optJSONObject(i) ?: continue
                    if (session.optString("id") == targetId) {
                        session.put("endedAt", iso(endedAt))
                        session.put("endedAtMs", endedAt)
                        session.put("finalStatus", status)
                        session.put("finalMessage", message)
                        rewriteSession(context, session)
                        break
                    }
                }
            }
            if (explicitSessionId == null || explicitSessionId == activeSessionId) {
                activeSessionId = null
                sessionStartedAt = 0L
            }
        }
    }

    fun exportJson(context: Context): String {
        val queuePrefs = context.getSharedPreferences("store_manual_update_queue", Context.MODE_PRIVATE)
        val updatePrefs = context.getSharedPreferences(StoreUpdateNotifications.PREFS, Context.MODE_PRIVATE)
        val coordinatorRaw = queuePrefs.getString("coordinator_snapshot_json", null)
        val coordinator = StoreQueueCoordinator.fromJson(coordinatorRaw)
        val ready = StoreUpdateNotifications.readyAppIds(context)
        val pendingObject = try {
            JSONObject(updatePrefs.getString(StoreUpdateNotifications.PENDING, "{}") ?: "{}")
        } catch (_: Exception) {
            JSONObject()
        }
        val pending = JSONArray()
        val pendingKeys = pendingObject.keys()
        while (pendingKeys.hasNext()) {
            val key = pendingKeys.next()
            val item = pendingObject.optJSONObject(key) ?: continue
            pending.put(
                JSONObject()
                    .put("key", key)
                    .put("downloadId", item.optLong("downloadId"))
                    .put("appId", item.optString("appId"))
                    .put("packageName", item.optString("packageName"))
                    .put("versionCode", item.optLong("versionCode"))
            )
        }
        val snap = coordinator.snapshot()
        val root = JSONObject()
            .put("schemaVersion", 3)
            .put("exportedAt", iso(System.currentTimeMillis()))
            .put("storeVersion", BuildConfig.VERSION_NAME)
            .put("storeVersionCode", BuildConfig.VERSION_CODE)
            .put("sdk", Build.VERSION.SDK_INT)
            .put("release", Build.VERSION.RELEASE)
            .put("manufacturer", Build.MANUFACTURER)
            .put("device", Build.MODEL)
            .put("appPackage", context.packageName)
            .put(
                "canRequestPackageInstalls",
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.packageManager.canRequestPackageInstalls() else true
            )
            .put("activeSessionId", activeSessionId ?: JSONObject.NULL)
            .put(
                "queueState",
                JSONObject()
                    .put("queuedAppIds", JSONArray(snap.downloadQueue))
                    .put("activeDownloadId", snap.activeDownload?.downloadId ?: JSONObject.NULL)
                    .put("activeDownloadAppId", snap.activeDownload?.appId ?: JSONObject.NULL)
                    .put("validatingAppId", snap.validatingAppId ?: JSONObject.NULL)
                    .put("installingAppId", snap.activeInstall?.appId ?: JSONObject.NULL)
                    .put("installingSessionId", snap.activeInstall?.sessionId ?: JSONObject.NULL)
                    .put("installStartedAtMs", snap.activeInstall?.startedAtMs ?: 0L)
                    .put("installQueueActive", snap.installQueueActive)
                    .put("readyAppIds", JSONArray(ready))
                    .put("perAppErrors", JSONObject(snap.perAppErrors))
                    .put("pendingBackgroundDownloads", pending)
            )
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

    private fun readQueueSummary(context: Context): String? = try {
        val queuePrefs = context.getSharedPreferences("store_manual_update_queue", Context.MODE_PRIVATE)
        val raw = queuePrefs.getString("coordinator_snapshot_json", null) ?: return null
        val snap = StoreQueueCoordinator.fromJson(raw).snapshot()
        "dlQ=${snap.downloadQueue.size},readyQ=${snap.readyQueue.size},dl=${snap.activeDownload?.appId ?: "-"},val=${snap.validatingAppId ?: "-"},ins=${snap.activeInstall?.appId ?: "-"},active=${snap.installQueueActive}"
    } catch (_: Exception) {
        null
    }

    private fun appendTimeline(context: Context, entry: JSONObject) {
        val timeline = loadTimeline(context)
        timeline.put(entry)
        val next = if (timeline.length() > MAX_TIMELINE_EVENTS) {
            val trimmed = JSONArray()
            val start = timeline.length() - MAX_TIMELINE_EVENTS
            for (i in start until timeline.length()) {
                trimmed.put(timeline.get(i))
            }
            trimmed
        } else {
            timeline
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_TIMELINE, next.toString()).apply()
    }

    private fun appendToSession(context: Context, sessionId: String, entry: JSONObject) {
        val sessions = loadSessions(context)
        val session = (0 until sessions.length())
            .mapNotNull { sessions.optJSONObject(it) }
            .firstOrNull { it.optString("id") == sessionId } ?: return
        val events = session.optJSONArray("events") ?: JSONArray()
        events.put(JSONObject(entry.toString()))
        val nextEvents = if (events.length() > MAX_SESSION_EVENTS) {
            val trimmed = JSONArray()
            val start = events.length() - MAX_SESSION_EVENTS
            for (i in start until events.length()) {
                trimmed.put(events.get(i))
            }
            trimmed
        } else {
            events
        }
        session.put("events", nextEvents)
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
