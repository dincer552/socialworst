package com.dincer552.hattrickssh

import android.app.DownloadManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.json.JSONObject

class StoreUpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val startedAt = System.currentTimeMillis()
        StoreUpdateTrace.record(applicationContext, "background_worker", "started",
            "Background update worker started", extra = mapOf("runAttemptCount" to runAttemptCount,
                "workerId" to id.toString(), "tags" to tags.joinToString(",")))
        return try {
            val manager = applicationContext.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val prefs = applicationContext.getSharedPreferences(StoreUpdateNotifications.PREFS, Context.MODE_PRIVATE)
            val pending = JSONObject(prefs.getString(StoreUpdateNotifications.PENDING, "{}") ?: "{}")
            val apps = StoreCatalogManager.loadCatalog(applicationContext)
            StoreUpdateTrace.record(applicationContext, "background_worker", "catalog_loaded",
                "Background catalog loaded", extra = mapOf("appCount" to apps.size,
                    "httpCode" to StoreCatalogManager.lastHttpCode,
                    "usedCache" to StoreCatalogManager.usedCache))
            
            var hasWork = false
            apps.forEach { app ->
                val release = app.release
                if (release == null) {
                    StoreUpdateTrace.record(applicationContext, "background_worker", "skip_no_release",
                        "App has no release entry", extra = mapOf("appId" to app.id))
                    return@forEach
                }
                val installed = installedVersion(app.packageName)
                if (installed == null) {
                    StoreUpdateTrace.record(applicationContext, "background_worker", "skip_not_installed",
                        "App is not currently installed; background checker skips it",
                        extra = mapOf("appId" to app.id, "packageName" to app.packageName))
                    return@forEach
                }
                if (installed >= release.versionCode.toLong()) {
                    StoreUpdateTrace.record(applicationContext, "background_worker", "skip_up_to_date",
                        "Installed version is already current", extra = mapOf(
                            "appId" to app.id, "installedVersionCode" to installed,
                            "releaseVersionCode" to release.versionCode))
                    return@forEach
                }
                val key = "${app.id}:${release.versionCode}"
                if (pending.has(key)) {
                    StoreUpdateTrace.record(applicationContext, "background_worker", "skip_pending",
                        "Background download already pending", extra = mapOf("appId" to app.id, "key" to key))
                    return@forEach
                }
                if (StoreUpdateNotifications.isReady(applicationContext, app.id)) {
                    StoreUpdateTrace.record(applicationContext, "background_worker", "skip_ready",
                        "A prepared APK already exists", extra = mapOf("appId" to app.id))
                    return@forEach
                }
                
                val request = DownloadManager.Request(Uri.parse(release.downloadUrl))
                    .setTitle("${app.name} güncellemesi")
                    .setDescription("${release.versionName} arka planda indiriliyor")
                    .setMimeType("application/vnd.android.package-archive")
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                    .setAllowedOverMetered(true)
                    .setAllowedOverRoaming(false)
                    .setDestinationInExternalFilesDir(applicationContext, Environment.DIRECTORY_DOWNLOADS, "${app.id}-${release.versionCode}.apk")
                    .setRequiresCharging(false)
                    .setAllowedNetworkTypes(DownloadManager.Request.NETWORK_WIFI or DownloadManager.Request.NETWORK_MOBILE)
                
                val id = manager.enqueue(request)
                StoreUpdateTrace.record(applicationContext, "background_worker", "download_enqueued",
                    "Background DownloadManager request created", extra = mapOf(
                        "downloadId" to id, "appId" to app.id, "packageName" to app.packageName,
                        "versionCode" to release.versionCode, "destinationName" to "${app.id}-${release.versionCode}.apk"))
                pending.put(key, JSONObject()
                    .put("downloadId", id)
                    .put("appId", app.id)
                    .put("name", app.name)
                    .put("packageName", app.packageName)
                    .put("versionCode", release.versionCode)
                    .put("versionName", release.versionName)
                    .put("sha256", release.sha256 ?: "")
                )
                hasWork = true
            }
            
            prefs.edit().putString(StoreUpdateNotifications.PENDING, pending.toString()).apply()
            cleanupOldPending(prefs, pending)
            StoreUpdateTrace.record(applicationContext, "background_worker", "completed",
                "Background update check completed", extra = mapOf(
                    "hasWork" to hasWork, "pendingCount" to pending.length(),
                    "durationMs" to (System.currentTimeMillis() - startedAt)))
            Result.success()
        } catch (e: Exception) {
            StoreUpdateTrace.exception(applicationContext, "background_worker_exception", e,
                mapOf("durationMs" to (System.currentTimeMillis() - startedAt),
                    "runAttemptCount" to runAttemptCount))
            Result.retry()
        }
    }

    @Suppress("DEPRECATION")
    private fun installedVersion(packageName: String): Long? {
        return try {
            val info = if (Build.VERSION.SDK_INT >= 33) {
                applicationContext.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else applicationContext.packageManager.getPackageInfo(packageName, 0)
            if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        } catch (_: PackageManager.NameNotFoundException) { null }
    }

    private fun cleanupOldPending(prefs: android.content.SharedPreferences, pending: JSONObject) {
        if (pending.length() > 20) {
            val keys = pending.keys()
            val keysList = mutableListOf<String>()
            while (keys.hasNext()) {
                keysList.add(keys.next().toString())
            }
            if (keysList.size > 20) {
                keysList.take(keysList.size - 20).forEach { pending.remove(it) }
                prefs.edit().putString(StoreUpdateNotifications.PENDING, pending.toString()).apply()
            }
        }
    }

    companion object {
        const val WORK_NAME = "store_update_check"
        const val WORKER_TAG = "store_updates"

        fun enqueuePeriodicCheck(context: Context) {
            val workManager = WorkManager.getInstance(context)
            workManager.cancelAllWorkByTag(WORKER_TAG)
            val request = PeriodicWorkRequest.Builder(StoreUpdateWorker::class.java, 6, java.util.concurrent.TimeUnit.HOURS)
                .addTag(WORKER_TAG)
                .setConstraints(androidx.work.Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .setRequiresBatteryNotLow(true)
                    .build())
                .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 30, java.util.concurrent.TimeUnit.MINUTES)
                .build()
            workManager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        fun enqueueImmediateCheck(context: Context) {
            val workManager = WorkManager.getInstance(context)
            val request = androidx.work.OneTimeWorkRequest.Builder(StoreUpdateWorker::class.java)
                .addTag(WORKER_TAG)
                .setConstraints(androidx.work.Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build())
                .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 10, java.util.concurrent.TimeUnit.MINUTES)
                .build()
            workManager.enqueue(request)
        }

        fun cancelAll(context: Context) {
            WorkManager.getInstance(context).cancelAllWorkByTag(WORKER_TAG)
        }
    }
}
