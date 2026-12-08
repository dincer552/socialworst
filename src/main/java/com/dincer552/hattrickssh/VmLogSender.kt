package com.dincer552.hattrickssh

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object VmLogSender {
    private const val ENDPOINT = "https://signer.dinceryuksek.com/v1/diagnostics/logs"
    private val main = Handler(Looper.getMainLooper())


    private const val MAX_LOG_TEXT_BYTES = 800_000

    /**
     * Keep the diagnostic export valid JSON. Character-based takeLast() could cut
     * off the opening object, causing the VM to store pretty-printed JSON as
     * unstructured INFO lines instead of structured timeline events.
     */
    private fun compactLogExport(raw: String): String {
        val root = try {
            JSONObject(raw)
        } catch (error: Exception) {
            throw IllegalArgumentException("My App Store tanılama çıktısı geçerli JSON değil.", error)
        }
        val timeline = root.optJSONArray("timeline") ?: JSONArray()
        val sessions = root.optJSONArray("sessions") ?: JSONArray()
        var timelineLimit = timeline.length()
        var sessionLimit = sessions.length()
        var sessionEventLimit = 140

        while (true) {
            root.put("timeline", tailArray(timeline, timelineLimit))
            root.put("sessions", firstSessions(sessions, sessionLimit, sessionEventLimit))
            val sessionEventsTrimmed = (0 until minOf(sessionLimit, sessions.length())).any { index ->
                (sessions.optJSONObject(index)?.optJSONArray("events")?.length() ?: 0) > sessionEventLimit
            }
            val truncated = timelineLimit < timeline.length() ||
                sessionLimit < sessions.length() || sessionEventsTrimmed
            root.put("uploadTruncated", truncated)

            val encoded = root.toString()
            if (encoded.toByteArray(Charsets.UTF_8).size <= MAX_LOG_TEXT_BYTES) {
                return encoded
            }

            val hasSessionEvents = (0 until minOf(sessionLimit, sessions.length())).any { index ->
                (sessions.optJSONObject(index)?.optJSONArray("events")?.length() ?: 0) > 0
            }
            when {
                hasSessionEvents && sessionEventLimit > 20 -> sessionEventLimit -= 20
                sessionLimit > 2 -> sessionLimit = (sessionLimit - 2).coerceAtLeast(2)
                timelineLimit > 100 -> timelineLimit -= 100
                timelineLimit > 20 -> timelineLimit = 20
                else -> {
                    root.put("sessions", JSONArray())
                    root.put("timeline", tailArray(timeline, 20))
                    root.put("uploadTruncated", true)
                    val minimal = root.toString()
                    if (minimal.toByteArray(Charsets.UTF_8).size > MAX_LOG_TEXT_BYTES) {
                        throw IllegalArgumentException("Tanılama logu güvenli yükleme sınırına sığmıyor.")
                    }
                    return minimal
                }
            }
        }
    }

    private fun tailArray(source: JSONArray, count: Int): JSONArray {
        val result = JSONArray()
        val keep = count.coerceAtLeast(0)
        val start = (source.length() - keep).coerceAtLeast(0)
        for (index in start until source.length()) {
            result.put(source.get(index))
        }
        return result
    }

    /** Session order is newest-first; retain recent sessions and their latest events. */
    private fun firstSessions(source: JSONArray, count: Int, eventLimit: Int): JSONArray {
        val result = JSONArray()
        val keep = minOf(source.length(), count.coerceAtLeast(0))
        for (index in 0 until keep) {
            val original = source.optJSONObject(index) ?: continue
            val session = JSONObject(original.toString())
            val events = session.optJSONArray("events")
            if (events != null && events.length() > eventLimit) {
                session.put("events", tailArray(events, eventLimit))
            }
            result.put(session)
        }
        return result
    }

    fun send(context: Context, logText: String, callback: (Result<Int>) -> Unit) {
        val app = context.applicationContext
        Thread({
            val result = runCatching {
                val info = app.packageManager.getPackageInfo(app.packageName, 0)
                val versionCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
                val body = JSONObject()
                    .put("app_id", "socialworst")
                    .put("package_name", app.packageName)
                    .put("version_name", info.versionName ?: "unknown")
                    .put("version_code", versionCode)
                    .put("android_version", Build.VERSION.RELEASE)
                    .put("device", JSONObject().put("manufacturer", Build.MANUFACTURER).put("model", Build.MODEL))
                    .put("source", "store_diagnostics_manual_send")
                    .put("log_text", compactLogExport(logText))
                    .toString().toByteArray(Charsets.UTF_8)
                val connection = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"; connectTimeout = 15_000; readTimeout = 30_000; doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("X-Diagnostics-App", "socialworst")
                    setFixedLengthStreamingMode(body.size)
                }
                try {
                    connection.outputStream.use { it.write(body) }
                    val status = connection.responseCode
                    val response = (if (status in 200..299) connection.inputStream else connection.errorStream)
                        ?.bufferedReader()?.use { it.readText() }.orEmpty()
                    if (status !in 200..299) error("VM HTTP $status: ${response.take(250)}")
                    JSONObject(response).optInt("accepted_events", 0)
                } finally { connection.disconnect() }
            }
            main.post { callback(result) }
        }, "store-vm-log-upload").apply { isDaemon = true; start() }
    }
}
