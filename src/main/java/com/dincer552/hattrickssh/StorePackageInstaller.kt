package com.dincer552.hattrickssh

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.json.JSONObject
import java.io.IOException

/** Process-wide bus delivering real PackageInstaller.Session outcomes to the Store UI. */
object StoreInstallEvents {
    private val _events = MutableSharedFlow<StoreInstallEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<StoreInstallEvent> = _events.asSharedFlow()

    @Volatile private var lastPendingConfirmIntent: Pair<Int, Intent>? = null

    fun emit(event: StoreInstallEvent) {
        _events.tryEmit(event)
    }

    fun savePendingConfirmationIntent(sessionId: Int, intent: Intent) {
        lastPendingConfirmIntent = sessionId to intent
    }

    fun consumePendingConfirmationIntent(sessionId: Int): Intent? {
        val current = lastPendingConfirmIntent
        if (current != null && current.first == sessionId) {
            lastPendingConfirmIntent = null
            return current.second
        }
        return null
    }

    fun clearPendingConfirmationIntent(sessionId: Int) {
        if (lastPendingConfirmIntent?.first == sessionId) {
            lastPendingConfirmIntent = null
        }
    }
}

/** Persists active PackageInstaller session metadata so callbacks survive process recreation. */
object StoreInstallSessionStore {
    private const val PREFS = "store_installer_sessions"
    private const val KEY_SESSIONS = "sessions_json"

    fun save(context: Context, record: StoreSessionRecord) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val obj = loadObject(prefs.getString(KEY_SESSIONS, "{}"))
        obj.put(
            record.sessionId.toString(),
            JSONObject()
                .put("sessionId", record.sessionId)
                .put("appId", record.appId)
                .put("packageName", record.packageName)
                .put("versionCode", record.versionCode)
                .put("versionName", record.versionName)
                .put("startedAtMs", record.startedAtMs)
                .put("traceSessionId", record.traceSessionId ?: JSONObject.NULL)
        )
        prefs.edit().putString(KEY_SESSIONS, obj.toString()).apply()
    }

    fun get(context: Context, sessionId: Int): StoreSessionRecord? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val obj = loadObject(prefs.getString(KEY_SESSIONS, "{}"))
        val item = obj.optJSONObject(sessionId.toString()) ?: return null
        return StoreSessionRecord(
            sessionId = item.optInt("sessionId", sessionId),
            appId = item.optString("appId"),
            packageName = item.optString("packageName"),
            versionCode = item.optLong("versionCode"),
            versionName = item.optString("versionName"),
            startedAtMs = item.optLong("startedAtMs"),
            traceSessionId = item.optString("traceSessionId").takeIf { it.isNotBlank() && it != "null" }
        )
    }

    fun remove(context: Context, sessionId: Int) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val obj = loadObject(prefs.getString(KEY_SESSIONS, "{}"))
        obj.remove(sessionId.toString())
        prefs.edit().putString(KEY_SESSIONS, obj.toString()).apply()
    }

    fun clearAll(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_SESSIONS, "{}").apply()
    }

    private fun loadObject(raw: String?): JSONObject =
        try { JSONObject(raw ?: "{}") } catch (_: Exception) { JSONObject() }
}

/**
 * Android 14+ compatible package version query with explicit visibility diagnostics.
 */
@Suppress("DEPRECATION")
internal fun readInstalledVersionCode(context: Context, packageName: String): Long? = try {
    val info = if (Build.VERSION.SDK_INT >= 33) {
        context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
    } else {
        context.packageManager.getPackageInfo(packageName, 0)
    }
    if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
} catch (_: PackageManager.NameNotFoundException) {
    null
} catch (error: SecurityException) {
    StoreUpdateTrace.record(
        context, "package_query", "security_exception",
        "Package visibility blocked for $packageName",
        extra = mapOf("packageName" to packageName, "errorDetail" to error.message)
    )
    null
}

internal fun verifyInstalledVersionMatches(expected: Long?, actual: Long?): Boolean =
    expected != null && actual != null && expected == actual

/** Checks whether the requested package is still visible/present via PackageInstaller or PackageManager. */
internal fun isPackageInstallerSessionActive(context: Context, sessionId: Int): Boolean {
    if (sessionId <= 0) return false
    return try {
        context.packageManager.packageInstaller.getSessionInfo(sessionId) != null
    } catch (_: Exception) {
        false
    }
}

sealed class SessionLaunchResult {
    data class Started(val sessionId: Int) : SessionLaunchResult()
    data class Failed(val errorMessage: String) : SessionLaunchResult()
}

/**
 * Installs or updates a validated APK via Android's [PackageInstaller.Session] API
 * with an explicit [IntentSender] callback to [StorePackageInstallReceiver].
 *
 * Always requires user confirmation on Android 12+ (USER_ACTION_REQUIRED).
 */
fun startPackageInstallerSession(
    context: Context,
    appId: String,
    apkUri: Uri,
    packageName: String,
    expectedVersionCode: Long,
    versionName: String = "",
    traceSessionId: String? = null
): SessionLaunchResult {
    val startedAt = System.currentTimeMillis()
    val installer = context.packageManager.packageInstaller
    var sessionId = -1
    var session: PackageInstaller.Session? = null

    return try {
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(packageName)
            setInstallLocation(android.content.pm.PackageInfo.INSTALL_LOCATION_AUTO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                setRequestUpdateOwnership(false)
            }
        }

        sessionId = installer.createSession(params)
        StoreInstallSessionStore.save(
            context,
            StoreSessionRecord(
                sessionId = sessionId,
                appId = appId,
                packageName = packageName,
                versionCode = expectedVersionCode,
                versionName = versionName,
                startedAtMs = startedAt,
                traceSessionId = traceSessionId
            )
        )

        StoreUpdateTrace.pipelineEvent(
            context,
            stage = "install",
            status = "session_created",
            message = "PackageInstaller session created; streaming validated APK",
            appId = appId,
            packageName = packageName,
            versionCode = expectedVersionCode,
            installerSessionId = sessionId,
            startedAtMs = startedAt,
            explicitSessionId = traceSessionId
        )

        session = installer.openSession(sessionId)
        val inputStream = context.contentResolver.openInputStream(apkUri)
            ?: throw IOException("Doğrulanmış APK okunamadı (URI açılamadı).")
        var bytesWritten = 0L
        inputStream.use { input ->
            session!!.openWrite("base.apk", 0, -1).use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    out.write(buffer, 0, count)
                    bytesWritten += count
                }
                session!!.fsync(out)
            }
        }

        if (bytesWritten <= 0L) {
            throw IOException("PackageInstaller oturumuna yazılan APK boş (0 bayt).")
        }

        // Android 12-16: FLAG_MUTABLE requires an EXPLICIT intent targeting our non-exported receiver.
        val callbackIntent = Intent(context, StorePackageInstallReceiver::class.java).apply {
            action = StorePackageInstallReceiver.ACTION_INSTALL_RESULT
            putExtra(StorePackageInstallReceiver.EXTRA_APP_ID, appId)
            putExtra(StorePackageInstallReceiver.EXTRA_PACKAGE_NAME, packageName)
            putExtra(StorePackageInstallReceiver.EXTRA_VERSION_CODE, expectedVersionCode)
            putExtra(StorePackageInstallReceiver.EXTRA_SESSION_ID, sessionId)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pendingIntent = PendingIntent.getBroadcast(context, sessionId, callbackIntent, flags)

        session.commit(pendingIntent.intentSender)
        session.close()
        session = null

        StoreUpdateTrace.pipelineEvent(
            context,
            stage = "install",
            status = "session_committed",
            message = "PackageInstaller session committed; awaiting Android callback",
            appId = appId,
            packageName = packageName,
            versionCode = expectedVersionCode,
            installerSessionId = sessionId,
            startedAtMs = startedAt,
            extra = mapOf("bytesWritten" to bytesWritten),
            explicitSessionId = traceSessionId
        )

        SessionLaunchResult.Started(sessionId)
    } catch (error: Exception) {
        try {
            session?.abandon()
        } catch (_: Exception) {
        }
        try {
            session?.close()
        } catch (_: Exception) {
        }
        if (sessionId > 0) {
            try {
                installer.abandonSession(sessionId)
            } catch (_: Exception) {
            }
            StoreInstallSessionStore.remove(context, sessionId)
        }
        val message = "Kurulum oturumu başlatılamadı (${error.javaClass.simpleName}): ${error.message ?: "bilinmeyen hata"}"
        StoreUpdateTrace.exception(
            context,
            stage = "install_session_error",
            error = error,
            extra = mapOf(
                "appId" to appId,
                "packageName" to packageName,
                "versionCode" to expectedVersionCode,
                "installerSessionId" to sessionId
            ),
            explicitSessionId = traceSessionId
        )
        SessionLaunchResult.Failed(message)
    }
}

/**
 * Legacy compatibility helper kept as fallback when PackageInstaller session creation
 * is rejected by a device OEM restriction.
 */
fun launchStoreInstallOrUpdate(
    context: Context,
    apkUri: Uri,
    packageName: String,
    expectedVersionCode: Long? = null
): String? {
    StoreUpdateTrace.pipelineEvent(
        context,
        stage = "install",
        status = "launching_system_ui_fallback",
        message = "Opening Android installer fallback; waiting for user confirmation",
        packageName = packageName,
        versionCode = expectedVersionCode
    )
    return launchApkInstaller(context, apkUri)
}

/**
 * Receives real PackageInstaller.Session status callbacks via IntentSender.
 * Distinguishes pending confirmation, success, user cancellation, and specific failure codes.
 */
class StorePackageInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_INSTALL_RESULT) return
        val sessionId = intent.getIntExtra(
            PackageInstaller.EXTRA_SESSION_ID,
            intent.getIntExtra(EXTRA_SESSION_ID, -1)
        )
        val record = if (sessionId > 0) StoreInstallSessionStore.get(context, sessionId) else null
        val appId = intent.getStringExtra(EXTRA_APP_ID) ?: record?.appId.orEmpty()
        val packageName = intent.getStringExtra(EXTRA_PACKAGE_NAME)
            ?: intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME)
            ?: record?.packageName.orEmpty()
        val versionCode = intent.getLongExtra(EXTRA_VERSION_CODE, record?.versionCode ?: -1L)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val legacyStatus = if (intent.hasExtra("android.content.pm.extra.LEGACY_STATUS")) {
            intent.getIntExtra("android.content.pm.extra.LEGACY_STATUS", 0)
        } else {
            null
        }
        val statusMessage = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        val now = System.currentTimeMillis()
        val outcome = StoreInstallStatusClassifier.classify(status, statusMessage, legacyStatus)

        when (outcome) {
            is InstallSessionOutcome.PendingUserAction -> {
                @Suppress("DEPRECATION")
                val confirmIntent = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                StoreUpdateTrace.pipelineEvent(
                    context,
                    stage = "install",
                    status = "pending_user_action",
                    message = outcome.message,
                    appId = appId,
                    packageName = packageName,
                    versionCode = versionCode.takeIf { it > 0L },
                    installerSessionId = sessionId,
                    startedAtMs = record?.startedAtMs,
                    installStatusCode = status,
                    explicitSessionId = record?.traceSessionId
                )
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        context.startActivity(confirmIntent)
                    } catch (error: Exception) {
                        // Store for immediate launch when StoreActivity returns to foreground.
                        StoreInstallEvents.savePendingConfirmationIntent(sessionId, confirmIntent)
                        StoreUpdateTrace.exception(
                            context,
                            stage = "install_confirm_launch_deferred",
                            error = error,
                            extra = mapOf(
                                "appId" to appId,
                                "packageName" to packageName,
                                "installerSessionId" to sessionId
                            ),
                            explicitSessionId = record?.traceSessionId
                        )
                    }
                }
                StoreInstallEvents.emit(
                    StoreInstallEvent(
                        appId = appId,
                        packageName = packageName,
                        versionCode = versionCode,
                        sessionId = sessionId,
                        outcome = outcome,
                        timestampMs = now
                    )
                )
            }

            is InstallSessionOutcome.Success -> {
                StoreInstallEvents.clearPendingConfirmationIntent(sessionId)
                StoreInstallSessionStore.remove(context, sessionId)
                val observedVersion = if (packageName.isNotBlank()) readInstalledVersionCode(context, packageName) else null
                StoreUpdateTrace.pipelineEvent(
                    context,
                    stage = "install",
                    status = "session_success",
                    message = outcome.message,
                    appId = appId,
                    packageName = packageName,
                    versionCode = versionCode.takeIf { it > 0L },
                    installerSessionId = sessionId,
                    startedAtMs = record?.startedAtMs,
                    endedAtMs = now,
                    installStatusCode = status,
                    extra = mapOf("installedVersionCode" to observedVersion),
                    explicitSessionId = record?.traceSessionId
                )
                StoreInstallEvents.emit(
                    StoreInstallEvent(
                        appId = appId,
                        packageName = packageName,
                        versionCode = versionCode,
                        sessionId = sessionId,
                        outcome = outcome,
                        timestampMs = now
                    )
                )
            }

            is InstallSessionOutcome.UserCancelled -> {
                StoreInstallEvents.clearPendingConfirmationIntent(sessionId)
                StoreInstallSessionStore.remove(context, sessionId)
                StoreUpdateTrace.pipelineEvent(
                    context,
                    stage = "install",
                    status = "user_cancelled",
                    message = outcome.message,
                    appId = appId,
                    packageName = packageName,
                    versionCode = versionCode.takeIf { it > 0L },
                    installerSessionId = sessionId,
                    startedAtMs = record?.startedAtMs,
                    endedAtMs = now,
                    installStatusCode = status,
                    errorDetail = outcome.message,
                    extra = mapOf("legacyStatus" to legacyStatus),
                    explicitSessionId = record?.traceSessionId
                )
                StoreInstallEvents.emit(
                    StoreInstallEvent(
                        appId = appId,
                        packageName = packageName,
                        versionCode = versionCode,
                        sessionId = sessionId,
                        outcome = outcome,
                        timestampMs = now
                    )
                )
            }

            is InstallSessionOutcome.Failure -> {
                StoreInstallEvents.clearPendingConfirmationIntent(sessionId)
                StoreInstallSessionStore.remove(context, sessionId)
                StoreUpdateTrace.pipelineEvent(
                    context,
                    stage = "install",
                    status = "session_failed",
                    message = outcome.message,
                    appId = appId,
                    packageName = packageName,
                    versionCode = versionCode.takeIf { it > 0L },
                    installerSessionId = sessionId,
                    startedAtMs = record?.startedAtMs,
                    endedAtMs = now,
                    installStatusCode = status,
                    errorDetail = outcome.message,
                    extra = mapOf(
                        "legacyStatus" to legacyStatus,
                        "rawStatusMessage" to statusMessage
                    ),
                    explicitSessionId = record?.traceSessionId
                )
                StoreInstallEvents.emit(
                    StoreInstallEvent(
                        appId = appId,
                        packageName = packageName,
                        versionCode = versionCode,
                        sessionId = sessionId,
                        outcome = outcome,
                        timestampMs = now
                    )
                )
            }
        }
    }

    companion object {
        const val ACTION_INSTALL_RESULT = "com.dincer552.hattrickssh.ACTION_PACKAGE_INSTALL_RESULT"
        const val EXTRA_APP_ID = "extra_app_id"
        const val EXTRA_PACKAGE_NAME = "extra_package_name"
        const val EXTRA_VERSION_CODE = "extra_version_code"
        const val EXTRA_SESSION_ID = "extra_session_id"
    }
}
