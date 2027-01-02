package com.dincer552.hattrickssh

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import android.app.DownloadManager
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

object StoreUpdateNotifications {
    const val PREFS = "store_background_updates"
    const val PENDING = "pending_downloads"
    const val READY = "ready_downloads"
    const val READY_ORDER = "ready_order"
    const val CHANNEL = "app_updates"

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Uygulama güncellemeleri", NotificationManager.IMPORTANCE_DEFAULT))
        }
    }

    fun installUri(context: Context, appId: String): Uri? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val ready = JSONObject(prefs.getString(READY, "{}") ?: "{}")
        val item = ready.optJSONObject(appId) ?: return null
        return Uri.parse(item.optString("uri").takeIf { it.isNotBlank() } ?: return null)
    }

    fun isReady(context: Context, appId: String): Boolean = installUri(context, appId) != null

    fun readyVersionCode(context: Context, appId: String): Long? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val ready = JSONObject(prefs.getString(READY, "{}") ?: "{}")
        val item = ready.optJSONObject(appId) ?: return null
        return if (item.has("versionCode")) item.optLong("versionCode") else null
    }

    /** True when a validated APK for this appId and exact versionCode is already staged. */
    fun hasReadyVersion(context: Context, appId: String, versionCode: Long): Boolean {
        val ready = readyVersionCode(context, appId) ?: return false
        return ready == versionCode && installUri(context, appId) != null
    }

    fun installPackageName(context: Context, appId: String): String? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val ready = JSONObject(prefs.getString(READY, "{}") ?: "{}")
        val item = ready.optJSONObject(appId) ?: return null
        return item.optString("packageName").takeIf { it.isNotBlank() }
    }

    fun saveReady(
        context: Context,
        app: StoreAppListing,
        uri: Uri
    ) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val ready = JSONObject(prefs.getString(READY, "{}") ?: "{}")
        ready.put(
            app.id,
            JSONObject()
                .put("appId", app.id)
                .put("name", app.name)
                .put("packageName", app.packageName)
                .put("versionCode", app.versionCode)
                .put("versionName", app.versionName)
                .put("sha256", app.release?.sha256 ?: "")
                .put("uri", uri.toString())
        )
        appendReadyAppId(context, app.id)
        prefs.edit().putString(READY, ready.toString()).apply()
        StoreUpdateTrace.record(context, "ready_apk", "saved", "Validated APK metadata persisted",
            extra = mapOf("appId" to app.id, "packageName" to app.packageName,
                "versionCode" to app.versionCode, "versionName" to app.versionName,
                "uriScheme" to uri.scheme, "uriAuthority" to uri.authority,
                "readyQueue" to readyAppIds(context).joinToString(",")))
    }

    fun appendReadyAppId(context: Context, appId: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val order = try {
            JSONArray(prefs.getString(READY_ORDER, "[]") ?: "[]")
        } catch (_: Exception) {
            JSONArray()
        }
        val existing = (0 until order.length()).map { order.optString(it) }
        if (appId !in existing) order.put(appId)
        prefs.edit().putString(READY_ORDER, order.toString()).apply()
    }

    fun readyAppIds(context: Context): List<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val ready = JSONObject(prefs.getString(READY, "{}") ?: "{}")
        val order = try {
            JSONArray(prefs.getString(READY_ORDER, "[]") ?: "[]")
        } catch (_: Exception) {
            JSONArray()
        }
        val result = (0 until order.length())
            .map { order.optString(it) }
            .filter { it.isNotBlank() && ready.has(it) }
            .distinct()
            .toMutableList()
        val keys = ready.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key !in result) result.add(key)
        }
        return result
    }

    fun removeReady(context: Context, appId: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val ready = JSONObject(prefs.getString(READY, "{}") ?: "{}")
        ready.remove(appId)
        val currentOrder = try {
            JSONArray(prefs.getString(READY_ORDER, "[]") ?: "[]")
        } catch (_: Exception) {
            JSONArray()
        }
        val nextOrder = JSONArray()
        for (index in 0 until currentOrder.length()) {
            val id = currentOrder.optString(index)
            if (id.isNotBlank() && id != appId) nextOrder.put(id)
        }
        prefs.edit()
            .putString(READY, ready.toString())
            .putString(READY_ORDER, nextOrder.toString())
            .apply()
        StoreUpdateTrace.record(context, "ready_apk", "removed", "Prepared APK removed from ready queue",
            extra = mapOf("appId" to appId, "remainingReadyQueue" to readyAppIds(context).joinToString(",")))
    }

    fun removePendingDownload(context: Context, downloadId: Long) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val pending = JSONObject(prefs.getString(PENDING, "{}") ?: "{}")
        val keys = pending.keys()
        var removed = false
        while (keys.hasNext()) {
            val key = keys.next()
            if (pending.optJSONObject(key)?.optLong("downloadId") == downloadId) {
                pending.remove(key)
                removed = true
                break
            }
        }
        if (removed) prefs.edit().putString(PENDING, pending.toString()).apply()
    }
}

class StoreDownloadCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
        val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
        StoreUpdateTrace.record(context, "background_receiver", "download_complete_received",
            "DownloadManager completion broadcast received", extra = mapOf(
                "downloadId" to id, "action" to intent.action))
        if (id < 0) {
            StoreUpdateTrace.record(context, "background_receiver", "invalid_download_id",
                "Broadcast did not contain a valid download id", code = id.toInt())
            return
        }

        // The receiver performs file copying, APK parsing and SHA-256 work.
        // Do not block Android's broadcast main thread while doing disk I/O.
        val pendingResult = goAsync()
        Thread({
            try {
                handleCompletedDownload(context.applicationContext, id)
            } catch (error: Exception) {
                StoreUpdateTrace.exception(context.applicationContext, "background_receiver_exception", error,
                    mapOf("downloadId" to id))
            } finally {
                pendingResult.finish()
            }
        }, "store-download-complete-$id").start()
    }

    private fun handleCompletedDownload(context: Context, id: Long) {
        val prefs = context.getSharedPreferences(StoreUpdateNotifications.PREFS, Context.MODE_PRIVATE)
        val pending = JSONObject(prefs.getString(StoreUpdateNotifications.PENDING, "{}") ?: "{}")
        val keys = pending.keys()
        var matchedKey: String? = null
        var item: JSONObject? = null
        while (keys.hasNext()) {
            val key = keys.next()
            val candidate = pending.optJSONObject(key) ?: continue
            if (candidate.optLong("downloadId") == id) {
                matchedKey = key
                item = candidate
                break
            }
        }
        val metadata = item
        if (metadata == null) {
            val manualPrefs = context.getSharedPreferences(
                StoreBootReceiver.MANUAL_QUEUE_PREFS_NAME,
                Context.MODE_PRIVATE
            )
            val coordinator = StoreQueueCoordinator.fromJson(
                manualPrefs.getString(StoreBootReceiver.MANUAL_COORDINATOR_SNAPSHOT_KEY, null)
            )
            val legacyActiveId = manualPrefs.getLong("active_download_id", -1L)
            val isManual = coordinator.isKnownManualDownload(id) ||
                coordinator.activeDownload?.downloadId == id ||
                legacyActiveId == id
            if (isManual) {
                StoreUpdateTrace.pipelineEvent(
                    context,
                    stage = "background_receiver",
                    status = "handled_by_foreground",
                    message = "Download belongs to foreground manual FIFO queue; no duplicate background action needed",
                    appId = coordinator.activeDownload?.takeIf { it.downloadId == id }?.appId,
                    downloadId = id
                )
            } else {
                StoreUpdateTrace.pipelineEvent(
                    context,
                    stage = "background_receiver",
                    status = "external_download_ignored",
                    message = "Completed download does not belong to My App Store queue",
                    downloadId = id
                )
            }
            return
        }

        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val cursor = manager.query(DownloadManager.Query().setFilterById(id))
        if (cursor == null) {
            StoreUpdateTrace.record(context, "background_receiver", "query_failed",
                "DownloadManager returned a null cursor", extra = mapOf("downloadId" to id))
            StoreUpdateNotifications.removePendingDownload(context, id)
            return
        }
        val downloadSnapshot = cursor.use {
            if (!it.moveToFirst()) null
            else {
                val status = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                val reason = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                val bytes = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                Triple(status, reason, bytes)
            }
        }
        if (downloadSnapshot == null) {
            StoreUpdateTrace.record(context, "background_receiver", "query_empty",
                "No DownloadManager row for completed download", extra = mapOf("downloadId" to id))
            StoreUpdateNotifications.removePendingDownload(context, id)
            return
        }
        StoreUpdateTrace.record(context, "background_receiver", "download_status",
            "Read background download completion status", extra = mapOf(
                "downloadId" to id, "status" to downloadSnapshot.first,
                "reason" to downloadSnapshot.second, "bytesDownloaded" to downloadSnapshot.third))
        if (downloadSnapshot.first != DownloadManager.STATUS_SUCCESSFUL) {
            StoreUpdateTrace.record(context, "background_receiver", "download_not_successful",
                "Background download did not complete successfully", code = downloadSnapshot.second,
                extra = mapOf("downloadId" to id, "status" to downloadSnapshot.first,
                    "reason" to downloadSnapshot.second))
            StoreUpdateNotifications.removePendingDownload(context, id)
            return
        }

        val expectedPackage = metadata.optString("packageName")
        val expectedVersion = metadata.optLong("versionCode")
        val appId = metadata.optString("appId")
        val downloadedFile = try {
            storeDownloadFile(context, appId, expectedVersion)
        } catch (error: Exception) {
            StoreUpdateTrace.exception(context, "background_download_file_exception", error,
                mapOf("downloadId" to id, "appId" to appId, "versionCode" to expectedVersion))
            StoreUpdateNotifications.removePendingDownload(context, id)
            return
        }
        StoreUpdateTrace.record(context, "background_receiver", if (downloadedFile.isFile && downloadedFile.length() > 0L) "file_found" else "file_missing",
            "Checked background download destination", extra = mapOf(
                "downloadId" to id, "appId" to appId, "fileName" to downloadedFile.name,
                "exists" to downloadedFile.isFile, "sizeBytes" to downloadedFile.length()))
        if (!downloadedFile.isFile || downloadedFile.length() <= 0L) {
            StoreUpdateNotifications.removePendingDownload(context, id)
            return
        }

        val stageStartedAt = System.currentTimeMillis()
        val stagedUri = try {
            createInstallableApkUri(context, downloadedFile)
        } catch (error: Exception) {
            StoreUpdateTrace.exception(context, "background_file_stage_exception", error,
                mapOf("downloadId" to id, "appId" to appId, "apkSizeBytes" to downloadedFile.length()))
            StoreUpdateNotifications.removePendingDownload(context, id)
            return
        }
        StoreUpdateTrace.record(context, "background_receiver", "file_staged",
            "Background APK staged in FileProvider cache", extra = mapOf(
                "downloadId" to id, "appId" to appId, "uriScheme" to stagedUri.scheme,
                "uriAuthority" to stagedUri.authority,
                "durationMs" to (System.currentTimeMillis() - stageStartedAt)))
        val identityError = validateApkIdentity(context, stagedUri, expectedPackage, expectedVersion)
        if (identityError != null) {
            StoreUpdateTrace.record(context, "background_receiver", "identity_validation_failed",
                identityError, extra = mapOf("downloadId" to id, "appId" to appId,
                    "expectedPackage" to expectedPackage, "expectedVersion" to expectedVersion))
            StoreUpdateNotifications.removePendingDownload(context, id)
            return
        }
        StoreUpdateTrace.record(context, "background_receiver", "identity_validation_passed",
            "APK package, version and signing identity validated",
            extra = mapOf("downloadId" to id, "appId" to appId,
                "packageName" to expectedPackage, "versionCode" to expectedVersion))

        val expectedSha = metadata.optString("sha256")
        if (expectedSha.isNotBlank()) {
            val digest = MessageDigest.getInstance("SHA-256")
            try {
                context.contentResolver.openInputStream(stagedUri)?.use { input ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                    }
                } ?: throw java.io.IOException("Staged APK FileProvider URI could not be opened")
            } catch (error: Exception) {
                StoreUpdateTrace.exception(context, "background_sha256_read_exception", error,
                    mapOf("downloadId" to id, "appId" to appId))
                StoreUpdateNotifications.removePendingDownload(context, id)
                return
            }
            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actualSha.equals(expectedSha, true)) {
                StoreUpdateTrace.record(context, "background_receiver", "sha256_failed",
                    "Background APK SHA-256 does not match catalog",
                    extra = mapOf("downloadId" to id, "appId" to appId,
                        "expectedSha256" to expectedSha, "actualSha256" to actualSha))
                StoreUpdateNotifications.removePendingDownload(context, id)
                return
            }
        }
        StoreUpdateTrace.record(context, "background_receiver", "sha256_passed",
            if (expectedSha.isBlank()) "No catalog SHA-256 supplied; identity checks passed" else "Background APK SHA-256 validated",
            extra = mapOf("downloadId" to id, "appId" to appId, "sha256Expected" to expectedSha.isNotBlank()))

        val ready = JSONObject(prefs.getString(StoreUpdateNotifications.READY, "{}") ?: "{}")
        ready.put(appId, JSONObject(metadata.toString()).put("uri", stagedUri.toString()))
        StoreUpdateNotifications.appendReadyAppId(context, appId)
        pending.remove(matchedKey)
        prefs.edit()
            .putString(StoreUpdateNotifications.PENDING, pending.toString())
            .putString(StoreUpdateNotifications.READY, ready.toString())
            .apply()
        StoreUpdateTrace.record(context, "background_receiver", "ready_saved",
            "Validated background APK saved to ready queue", extra = mapOf(
                "downloadId" to id, "appId" to appId, "readyQueue" to StoreUpdateNotifications.readyAppIds(context).joinToString(",")))

        StoreUpdateNotifications.ensureChannel(context)
        val open = Intent(context, StoreActivity::class.java).putExtra("install_app_id", appId)
        val pi = PendingIntent.getActivity(
            context, id.toInt(), open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, StoreUpdateNotifications.CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("${metadata.optString("name")} güncellemesi hazır")
            .setContentText("${metadata.optString("versionName")} sürümünü yüklemek için dokun")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(id.toInt(), notification)
            StoreUpdateTrace.record(context, "background_receiver", "notification_posted",
                "Ready-update notification posted", extra = mapOf("downloadId" to id, "appId" to appId))
        } catch (error: Exception) {
            StoreUpdateTrace.exception(context, "background_notification_exception", error,
                mapOf("downloadId" to id, "appId" to appId))
        }
    }
}
