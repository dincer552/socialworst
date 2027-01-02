package com.dincer552.hattrickssh

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.security.MessageDigest

private const val MANUAL_QUEUE_PREFS = StoreBootReceiver.MANUAL_QUEUE_PREFS_NAME
private const val MANUAL_COORDINATOR_SNAPSHOT = StoreBootReceiver.MANUAL_COORDINATOR_SNAPSHOT_KEY
private const val MANUAL_QUEUE_IDS = "queue_ids"
private const val MANUAL_ACTIVE_DOWNLOAD_ID = "active_download_id"
private const val MANUAL_ACTIVE_APP_ID = "active_app_id"
private const val MANUAL_INSTALLING_APP_ID = "installing_app_id"
private const val MANUAL_INSTALL_STARTED_AT = "install_started_at"
private const val MANUAL_INSTALL_QUEUE_ACTIVE = "install_queue_active"

/** Convert DownloadManager failure reasons into an actionable, app-specific message. */
internal fun describeStoreDownloadFailure(appName: String, reason: Int): String {
    val detail = when {
        reason == 403 -> "Sunucu erişimi reddetti (HTTP 403). Release dosyasının herkese açık olduğunu kontrol edin."
        reason == 404 -> "Release APK dosyası bulunamadı (HTTP 404). GitHub Release içindeki APK adı katalogla eşleşmiyor olabilir."
        reason in 400..499 -> "Sunucu HTTP $reason yanıtı verdi. Release bağlantısını ve dosya erişimini kontrol edin."
        reason in 500..599 -> "GitHub indirme sunucusu HTTP $reason hatası verdi. Bir süre sonra yeniden deneyin."
        reason == DownloadManager.ERROR_INSUFFICIENT_SPACE -> "Cihazda indirme için yeterli boş alan yok."
        reason == DownloadManager.ERROR_TOO_MANY_REDIRECTS -> "İndirme bağlantısı çok fazla yönlendirme yaptı."
        reason == DownloadManager.ERROR_HTTP_DATA_ERROR -> "İndirme sırasında ağ/veri aktarımı kesildi."
        reason == DownloadManager.ERROR_CANNOT_RESUME -> "Yarım kalan indirme sürdürülemedi; yeniden deneyin."
        reason == DownloadManager.ERROR_DEVICE_NOT_FOUND -> "İndirme hedef depolama alanı bulunamadı."
        reason == DownloadManager.ERROR_FILE_ALREADY_EXISTS -> "Hedef APK dosyası zaten mevcut; eski indirme kaydını temizleyip yeniden deneyin."
        reason == DownloadManager.ERROR_FILE_ERROR -> "APK dosyası cihaza yazılamadı."
        reason == 1010 -> "Android indirmeyi engelledi. Ağ veya sistem indirme ayarlarını kontrol edin."
        reason == DownloadManager.ERROR_UNHANDLED_HTTP_CODE -> "Sunucu indirme için desteklenmeyen bir HTTP yanıtı verdi."
        else -> "Android DownloadManager hata kodu: $reason."
    }
    return "$appName indirilemedi: $detail"
}

private fun loadPersistedCoordinator(context: Context): StoreQueueCoordinator {
    val prefs = context.getSharedPreferences(MANUAL_QUEUE_PREFS, Context.MODE_PRIVATE)
    val snapshotRaw = prefs.getString(MANUAL_COORDINATOR_SNAPSHOT, null)
    if (!snapshotRaw.isNullOrBlank()) {
        return StoreQueueCoordinator.fromJson(snapshotRaw)
    }
    // One-time migration from legacy scattered SharedPreferences keys.
    val legacyQueue = try {
        val array = JSONArray(prefs.getString(MANUAL_QUEUE_IDS, "[]") ?: "[]")
        (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
    } catch (_: Exception) {
        emptyList()
    }
    val legacyReady = StoreUpdateNotifications.readyAppIds(context)
    return StoreQueueCoordinator(
        StoreQueueSnapshot(
            downloadQueue = legacyQueue,
            readyQueue = legacyReady,
            installQueueActive = prefs.getBoolean(MANUAL_INSTALL_QUEUE_ACTIVE, false) ||
                legacyQueue.isNotEmpty() || legacyReady.isNotEmpty()
        )
    )
}

private fun saveCoordinator(context: Context, coordinator: StoreQueueCoordinator) {
    val snap = coordinator.snapshot()
    val queueArray = JSONArray(snap.downloadQueue)
    val editor = context.getSharedPreferences(MANUAL_QUEUE_PREFS, Context.MODE_PRIVATE).edit()
        .putString(MANUAL_COORDINATOR_SNAPSHOT, coordinator.toJson())
        .putString(MANUAL_QUEUE_IDS, queueArray.toString())
        .putBoolean(MANUAL_INSTALL_QUEUE_ACTIVE, snap.installQueueActive)
    val activeDownload = snap.activeDownload
    if (activeDownload != null) {
        editor.putLong(MANUAL_ACTIVE_DOWNLOAD_ID, activeDownload.downloadId)
            .putString(MANUAL_ACTIVE_APP_ID, activeDownload.appId)
    } else {
        editor.remove(MANUAL_ACTIVE_DOWNLOAD_ID).remove(MANUAL_ACTIVE_APP_ID)
    }
    val activeInstall = snap.activeInstall
    if (activeInstall != null) {
        editor.putString(MANUAL_INSTALLING_APP_ID, activeInstall.appId)
            .putLong(MANUAL_INSTALL_STARTED_AT, activeInstall.startedAtMs)
    } else {
        editor.remove(MANUAL_INSTALLING_APP_ID).remove(MANUAL_INSTALL_STARTED_AT)
    }
    editor.apply()
}

class StoreActivity : ComponentActivity() {
    private val installRequestState = mutableStateOf<Pair<String, Int>?>(null)
    private val resumeRevision = mutableIntStateOf(0)
    private val activityResumedState = mutableStateOf(false)
    private var installRequestSequence = 0

    private fun captureInstallRequest(source: Intent?) {
        val appId = source?.getStringExtra("install_app_id")
        if (!appId.isNullOrBlank()) {
            installRequestSequence += 1
            installRequestState.value = appId to installRequestSequence
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        StoreUpdateTrace.record(
            this, "activity", "on_create", "StoreActivity created",
            extra = mapOf(
                "intentAction" to intent?.action,
                "installAppId" to intent?.getStringExtra("install_app_id"),
                "savedInstanceState" to (savedInstanceState != null)
            )
        )
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        try {
            StoreUpdateWorker.cancelAll(this)
            StoreUpdateTrace.record(
                this, "worker", "legacy_worker_cancelled",
                "Legacy parallel updater cancelled to preserve FIFO queue"
            )
        } catch (error: Exception) {
            StoreUpdateTrace.exception(this, "worker_cancel_error", error)
        }
        captureInstallRequest(intent)

        setContent {
            MyAppStoreTheme {
                StoreScreen(
                    installRequest = installRequestState.value,
                    statusRefreshKey = resumeRevision.intValue,
                    activityResumed = activityResumedState.value
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        StoreUpdateTrace.record(
            this, "activity", "on_new_intent", "StoreActivity received new intent",
            extra = mapOf(
                "action" to intent.action,
                "installAppId" to intent.getStringExtra("install_app_id")
            )
        )
        captureInstallRequest(intent)
    }

    override fun onResume() {
        super.onResume()
        activityResumedState.value = true
        resumeRevision.intValue += 1
        StoreUpdateTrace.record(
            this, "activity", "on_resume", "StoreActivity resumed",
            extra = mapOf(
                "resumeRevision" to resumeRevision.intValue,
                "canRequestPackageInstalls" to (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls())
            )
        )
    }

    override fun onPause() {
        StoreUpdateTrace.record(
            this, "activity", "on_pause", "StoreActivity paused",
            extra = mapOf("resumeRevision" to resumeRevision.intValue)
        )
        activityResumedState.value = false
        super.onPause()
    }
}

@Composable
private fun StoreScreen(
    installRequest: Pair<String, Int>? = null,
    statusRefreshKey: Int = 0,
    activityResumed: Boolean = false
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val coordinator = remember { loadPersistedCoordinator(context) }

    var queueSnap by remember { mutableStateOf(coordinator.snapshot()) }
    var apps by remember { mutableStateOf<List<StoreAppListing>>(emptyList()) }
    var installedVersions by remember { mutableStateOf<Map<String, Long?>>(emptyMap()) }
    var catalogRevision by remember { mutableIntStateOf(0) }
    var packageChangeRevision by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var bannerNotice by remember { mutableStateOf<String?>(null) }
    var downloadPercent by remember { mutableIntStateOf(0) }
    var pendingPermissionApp by remember { mutableStateOf<Pair<StoreAppListing, Uri>?>(null) }
    var showSignerSettings by remember { mutableStateOf(false) }
    var showTraceLog by remember { mutableStateOf(false) }
    var showSettingsMenu by remember { mutableStateOf(false) }
    var selectedApp by remember { mutableStateOf<StoreAppListing?>(null) }
    var preflightBusy by remember { mutableStateOf(false) }
    var awaitingPermission by remember { mutableStateOf(false) }

    val traceSessionByApp = remember { mutableMapOf<String, String>() }

    fun syncState() {
        saveCoordinator(context, coordinator)
        queueSnap = coordinator.snapshot()
    }

    suspend fun refreshInstalledVersions(currentApps: List<StoreAppListing>) {
        if (currentApps.isEmpty()) return
        val map = withContext(Dispatchers.IO) {
            currentApps.associate { app ->
                app.id to readInstalledVersionCode(context, app.packageName)
            }
        }
        installedVersions = map
        var changed = false
        currentApps.forEach { app ->
            val expected = app.release?.versionCode?.toLong() ?: return@forEach
            val installed = map[app.id]
            if (installed != null && installed >= expected) {
                if (StoreUpdateNotifications.isReady(context, app.id)) {
                    StoreUpdateNotifications.removeReady(context, app.id)
                }
                coordinator.syncObservedInstalled(app.id, isUpToDate = true)
                changed = true
            }
        }
        if (changed) syncState()
    }

    // Listen for real Android package installation/replacement events immediately.
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                val pkg = intent.data?.schemeSpecificPart ?: return
                StoreUpdateTrace.record(
                    ctx, "package_broadcast", intent.action ?: "changed",
                    "Android package state changed for $pkg",
                    extra = mapOf("packageName" to pkg)
                )
                packageChangeRevision++
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        onDispose {
            try {
                context.unregisterReceiver(receiver)
            } catch (_: Exception) {
            }
        }
    }

    fun launchNextQueuedInstallIfForeground() {
        if (!activityResumed || apps.isEmpty() || awaitingPermission) return
        val nextAppId = coordinator.peekNextInstall() ?: return
        val app = apps.firstOrNull { it.id == nextAppId } ?: run {
            coordinator.pruneMissingReady(apps.map { it.id }.toSet())
            syncState()
            return
        }
        val releaseCode = app.release?.versionCode?.toLong() ?: return
        val installedCode = installedVersions[app.id]
        if (installedCode != null && installedCode >= releaseCode) {
            StoreUpdateNotifications.removeReady(context, app.id)
            coordinator.syncObservedInstalled(app.id, isUpToDate = true)
            syncState()
            launchNextQueuedInstallIfForeground()
            return
        }
        val uri = StoreUpdateNotifications.installUri(context, app.id) ?: run {
            val file = try {
                storeDownloadFile(context, app.id, releaseCode)
            } catch (_: Exception) {
                null
            }
            if (file != null && file.isFile && file.length() > 0L) {
                null // handled below via staging
            } else {
                StoreUpdateNotifications.removeReady(context, app.id)
                coordinator.pruneMissingReady(StoreUpdateNotifications.readyAppIds(context).toSet())
                syncState()
                launchNextQueuedInstallIfForeground()
                return
            }
        }

        val traceSid = traceSessionByApp[app.id] ?: StoreUpdateTrace.startSession(
            context, app.id, app.packageName, app.versionName, releaseCode, reason = "install_queue"
        ).also { traceSessionByApp[app.id] = it }

        val startedAt = System.currentTimeMillis()
        coordinator.markInstallStarted(
            StoreActiveInstallInfo(
                appId = app.id,
                packageName = app.packageName,
                versionCode = releaseCode,
                sessionId = -1,
                startedAtMs = startedAt,
                awaitingUserConfirmation = false
            )
        )
        syncState()

        scope.launch {
            try {
                val stagedUri = withContext(Dispatchers.IO) {
                    if (uri != null) {
                        try {
                            createInstallableApkUri(context, uri)
                        } catch (_: Exception) {
                            val fallbackFile = storeDownloadFile(context, app.id, releaseCode)
                            createInstallableApkUri(context, fallbackFile)
                        }
                    } else {
                        val fallbackFile = storeDownloadFile(context, app.id, releaseCode)
                        createInstallableApkUri(context, fallbackFile)
                    }
                }

                // Re-verify APK identity & signature right before invoking Android installer.
                val verifyError = withContext(Dispatchers.IO) {
                    validateDownloadedApk(context, stagedUri, app, traceSid)
                }
                if (verifyError != null) {
                    StoreUpdateNotifications.removeReady(context, app.id)
                    coordinator.completeInstall(
                        app.id,
                        InstallSessionOutcome.Failure(-10, null, verifyError)
                    )
                    syncState()
                    bannerNotice = "${app.name}: $verifyError"
                    StoreUpdateTrace.endSession(context, "error", verifyError, explicitSessionId = traceSid)
                    launchNextQueuedInstallIfForeground()
                    return@launch
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    !context.packageManager.canRequestPackageInstalls()
                ) {
                    awaitingPermission = true
                    pendingPermissionApp = app to stagedUri
                    coordinator.markInstallAwaitingConfirmation(app.id, -1)
                    syncState()
                    StoreUpdateTrace.pipelineEvent(
                        context, "permission", "request_started",
                        "Requesting unknown-app installation permission",
                        appId = app.id, packageName = app.packageName, versionCode = releaseCode,
                        explicitSessionId = traceSid
                    )
                    // Actual launcher invocation handled by LaunchedEffect(pendingPermissionApp) below.
                    return@launch
                }

                val sessionResult = withContext(Dispatchers.IO) {
                    startPackageInstallerSession(
                        context = context,
                        appId = app.id,
                        apkUri = stagedUri,
                        packageName = app.packageName,
                        expectedVersionCode = releaseCode,
                        versionName = app.versionName,
                        traceSessionId = traceSid
                    )
                }

                when (sessionResult) {
                    is SessionLaunchResult.Started -> {
                        coordinator.markInstallStarted(
                            StoreActiveInstallInfo(
                                appId = app.id,
                                packageName = app.packageName,
                                versionCode = releaseCode,
                                sessionId = sessionResult.sessionId,
                                startedAtMs = startedAt,
                                awaitingUserConfirmation = true
                            )
                        )
                        syncState()
                    }

                    is SessionLaunchResult.Failed -> {
                        // Try legacy ACTION_INSTALL_PACKAGE fallback only if PackageInstaller session could not start.
                        val fallbackErr = launchStoreInstallOrUpdate(
                            context, stagedUri, app.packageName, releaseCode
                        )
                        if (fallbackErr != null) {
                            coordinator.completeInstall(
                                app.id,
                                InstallSessionOutcome.Failure(-11, null, "${sessionResult.errorMessage} / $fallbackErr")
                            )
                            syncState()
                            bannerNotice = "${app.name}: $fallbackErr"
                            StoreUpdateTrace.endSession(context, "error", fallbackErr, explicitSessionId = traceSid)
                            launchNextQueuedInstallIfForeground()
                        } else {
                            coordinator.markInstallAwaitingConfirmation(app.id, -1)
                            syncState()
                        }
                    }
                }
            } catch (error: Exception) {
                val msg = "APK kurulum için hazırlanamadı: ${error.message ?: error.javaClass.simpleName}"
                StoreUpdateTrace.exception(
                    context, "install_prepare_exception", error,
                    extra = mapOf("appId" to app.id, "packageName" to app.packageName),
                    explicitSessionId = traceSid
                )
                coordinator.completeInstall(app.id, InstallSessionOutcome.Failure(-12, null, msg))
                syncState()
                bannerNotice = "${app.name}: $msg"
                StoreUpdateTrace.endSession(context, "error", msg, explicitSessionId = traceSid)
                launchNextQueuedInstallIfForeground()
            }
        }
    }

    val installPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        awaitingPermission = false
        val pair = pendingPermissionApp
        pendingPermissionApp = null
        val canInstall = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()
        StoreUpdateTrace.record(
            context, "permission", if (canInstall) "granted" else "denied",
            "Returned from unknown-app install permission settings",
            extra = mapOf("resultCode" to result.resultCode, "canRequestPackageInstalls" to canInstall)
        )
        if (pair != null && canInstall) {
            val (app, uri) = pair
            val traceSid = traceSessionByApp[app.id]
            val releaseCode = app.release?.versionCode?.toLong() ?: 0L
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    startPackageInstallerSession(
                        context, app.id, uri, app.packageName, releaseCode, app.versionName, traceSid
                    )
                }
                when (res) {
                    is SessionLaunchResult.Started -> {
                        coordinator.markInstallStarted(
                            StoreActiveInstallInfo(
                                appId = app.id,
                                packageName = app.packageName,
                                versionCode = releaseCode,
                                sessionId = res.sessionId,
                                startedAtMs = System.currentTimeMillis(),
                                awaitingUserConfirmation = true
                            )
                        )
                        syncState()
                    }

                    is SessionLaunchResult.Failed -> {
                        coordinator.completeInstall(
                            app.id, InstallSessionOutcome.Failure(-11, null, res.errorMessage)
                        )
                        syncState()
                        bannerNotice = "${app.name}: ${res.errorMessage}"
                        launchNextQueuedInstallIfForeground()
                    }
                }
            }
        } else if (pair != null) {
            val msg = "Bilinmeyen kaynaklardan kurulum izni verilmedi."
            coordinator.completeInstall(
                pair.first.id,
                InstallSessionOutcome.UserCancelled(-13, null, msg)
            )
            syncState()
            bannerNotice = "${pair.first.name}: $msg"
            // Do NOT kill the entire queue permanently; let user know clearly.
        }
    }

    LaunchedEffect(pendingPermissionApp) {
        if (pendingPermissionApp != null && awaitingPermission) {
            installPermissionLauncher.launch(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            )
        }
    }

    fun startNextQueuedDownload() {
        if (preflightBusy || coordinator.activeDownload != null || apps.isEmpty()) return
        val nextId = coordinator.peekNextDownload() ?: return
        val app = apps.firstOrNull { it.id == nextId } ?: run {
            coordinator.handleDownloadFailure(nextId, 404, "Uygulama katalogda bulunamadı.")
            syncState()
            startNextQueuedDownload()
            return
        }
        val release = app.release ?: run {
            coordinator.handleDownloadFailure(app.id, 404, "${app.name} için yayınlanmış release bulunamadı.")
            syncState()
            startNextQueuedDownload()
            return
        }
        val releaseCode = release.versionCode.toLong()
        if (StoreUpdateNotifications.hasReadyVersion(context, app.id, releaseCode)) {
            coordinator.markValidationSucceeded(app.id)
            syncState()
            startNextQueuedDownload()
            launchNextQueuedInstallIfForeground()
            return
        }

        preflightBusy = true
        val traceSid = StoreUpdateTrace.startSession(
            context, app.id, app.packageName, release.versionName, releaseCode, reason = "user_queue"
        )
        traceSessionByApp[app.id] = traceSid
        val downloadStartMs = System.currentTimeMillis()

        scope.launch {
            try {
                // Step 1: Preflight HTTPS URL & follow redirects manually before calling DownloadManager.
                var effectiveRelease = release
                var preflight = StoreCatalogManager.preflightDownloadUrl(effectiveRelease.downloadUrl)
                StoreUpdateTrace.pipelineEvent(
                    context,
                    stage = "download_preflight",
                    status = if (preflight.ok) "ok" else "failed",
                    message = preflight.errorMessage ?: "Download URL verified (${preflight.redirectCount} redirects)",
                    appId = app.id,
                    packageName = app.packageName,
                    versionCode = releaseCode,
                    httpCode = preflight.httpCode,
                    extra = mapOf(
                        "redirectCount" to preflight.redirectCount,
                        "redirectChain" to preflight.redirectChain.joinToString(" | "),
                        "contentLength" to preflight.contentLength,
                        "resolvedFromApi" to effectiveRelease.resolvedFromApi
                    ),
                    explicitSessionId = traceSid
                )

                // Step 2: If HTTP 404, refresh GitHub Release API once instead of blindly retrying a dead URL.
                if (!preflight.ok && preflight.httpCode == 404 && !coordinator.hasRefreshedUrl(app.id)) {
                    StoreUpdateTrace.pipelineEvent(
                        context, "download_preflight", "refreshing_release_on_404",
                        "HTTP 404 encountered; re-querying GitHub Releases API",
                        appId = app.id, packageName = app.packageName, versionCode = releaseCode,
                        httpCode = 404, explicitSessionId = traceSid
                    )
                    val refreshed = StoreCatalogManager.refreshReleaseForApp(context, app)
                    if (refreshed != null) {
                        effectiveRelease = refreshed
                        apps = apps.map { if (it.id == app.id) it.copy(release = refreshed) else it }
                        preflight = StoreCatalogManager.preflightDownloadUrl(refreshed.downloadUrl)
                        StoreUpdateTrace.pipelineEvent(
                            context, "download_preflight",
                            if (preflight.ok) "refreshed_url_ok" else "refreshed_url_failed",
                            preflight.errorMessage ?: "Refreshed GitHub Release asset verified",
                            appId = app.id, packageName = app.packageName,
                            versionCode = refreshed.versionCode.toLong(),
                            httpCode = preflight.httpCode,
                            extra = mapOf("assetName" to refreshed.assetName),
                            explicitSessionId = traceSid
                        )
                    }
                }

                if (!preflight.ok) {
                    val failureMsg = if (preflight.httpCode > 0) {
                        describeStoreDownloadFailure(app.name, preflight.httpCode)
                    } else {
                        "${app.name} indirilemedi: ${preflight.errorMessage ?: "URL doğrulanamadı."}"
                    }
                    val decision = coordinator.handleDownloadFailure(
                        app.id,
                        reasonCode = if (preflight.httpCode > 0) preflight.httpCode else DownloadManager.ERROR_HTTP_DATA_ERROR,
                        fallbackErrorMessage = failureMsg
                    )
                    syncState()
                    if (decision is DownloadRetryDecision.RetryAfterDelay) {
                        bannerNotice = "${app.name}: geçici ağ hatası, ${decision.delayMs / 1000} sn sonra yeniden denenecek."
                        preflightBusy = false
                        delay(decision.delayMs)
                        startNextQueuedDownload()
                    } else if (decision is DownloadRetryDecision.RefreshAssetAndRetry) {
                        preflightBusy = false
                        startNextQueuedDownload()
                    } else {
                        bannerNotice = failureMsg
                        StoreUpdateTrace.endSession(context, "error", failureMsg, explicitSessionId = traceSid)
                        preflightBusy = false
                        startNextQueuedDownload()
                        launchNextQueuedInstallIfForeground()
                    }
                    return@launch
                }

                // Step 3: Remove any stale partial APK with same target name before enqueuing.
                val finalCode = effectiveRelease.versionCode.toLong()
                val destinationFile = withContext(Dispatchers.IO) {
                    val file = storeDownloadFile(context, app.id, finalCode)
                    if (file.exists() && !StoreUpdateNotifications.hasReadyVersion(context, app.id, finalCode)) {
                        file.delete()
                    }
                    file
                }
                val requestUrl = effectiveRelease.downloadUrl
                val request = DownloadManager.Request(Uri.parse(requestUrl))
                    .setTitle("${app.name} güncelleniyor")
                    .setDescription("${effectiveRelease.versionName} • Sıradaki uygulama")
                    .setMimeType("application/vnd.android.package-archive")
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setAllowedOverMetered(true)
                    .setAllowedOverRoaming(false)
                    .setDestinationInExternalFilesDir(
                        context,
                        Environment.DIRECTORY_DOWNLOADS,
                        "${destinationFile.name}"
                    )
                val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                val enqueuedId = manager.enqueue(request)
                downloadPercent = 0
                coordinator.markDownloadStarted(
                    StoreActiveDownloadInfo(
                        appId = app.id,
                        packageName = app.packageName,
                        versionCode = finalCode,
                        downloadId = enqueuedId,
                        startedAtMs = downloadStartMs,
                        resolvedUrl = requestUrl
                    )
                )
                syncState()
                StoreUpdateTrace.pipelineEvent(
                    context, "download", "enqueued", "DownloadManager accepted verified request",
                    appId = app.id, packageName = app.packageName, versionCode = finalCode,
                    downloadId = enqueuedId, startedAtMs = downloadStartMs,
                    httpCode = preflight.httpCode,
                    explicitSessionId = traceSid
                )
            } catch (error: Exception) {
                val msg = error.message ?: "İndirme başlatılamadı."
                StoreUpdateTrace.exception(
                    context, "download_enqueue_exception", error,
                    extra = mapOf("appId" to app.id, "packageName" to app.packageName),
                    explicitSessionId = traceSid
                )
                coordinator.handleDownloadFailure(app.id, DownloadManager.ERROR_UNKNOWN, msg)
                syncState()
                bannerNotice = "${app.name}: $msg"
                StoreUpdateTrace.endSession(context, "error", msg, explicitSessionId = traceSid)
                preflightBusy = false
                startNextQueuedDownload()
                return@launch
            } finally {
                preflightBusy = false
            }
        }
    }

    fun refreshCatalog() {
        if (loading) return
        loading = true
        loadError = null
        val refreshStartedAt = System.currentTimeMillis()
        StoreUpdateTrace.record(context, "catalog", "refresh_start", "Catalog refresh started")
        scope.launch {
            try {
                val loaded = StoreCatalogManager.loadCatalog(context)
                apps = loaded
                catalogRevision++
                refreshInstalledVersions(loaded)
                StoreUpdateTrace.record(
                    context, "catalog", "refresh_success", "Catalog loaded",
                    extra = mapOf(
                        "appCount" to loaded.size,
                        "durationMs" to (System.currentTimeMillis() - refreshStartedAt),
                        "usedCache" to StoreCatalogManager.usedCache,
                        "httpCode" to StoreCatalogManager.lastHttpCode,
                        "errorHint" to StoreCatalogManager.lastErrorHint
                    )
                )
                loadError = when {
                    loaded.isEmpty() -> "Katalog boş. app-catalog.json dosyasını kontrol edin."
                    StoreCatalogManager.lastErrorHint != null -> StoreCatalogManager.lastErrorHint
                    else -> null
                }
            } catch (error: Exception) {
                loadError = error.message ?: "Uygulama kataloğu alınamadı."
                StoreUpdateTrace.exception(
                    context, "catalog_refresh_exception", error,
                    extra = mapOf("durationMs" to (System.currentTimeMillis() - refreshStartedAt))
                )
            } finally {
                loading = false
            }
        }
    }

    // Collect real-time PackageInstaller.Session callbacks!
    LaunchedEffect(Unit) {
        StoreInstallEvents.events.collect { event ->
            val app = apps.firstOrNull { it.id == event.appId }
            val traceSid = traceSessionByApp[event.appId]
            when (val outcome = event.outcome) {
                is InstallSessionOutcome.PendingUserAction -> {
                    coordinator.markInstallAwaitingConfirmation(event.appId, event.sessionId)
                    syncState()
                }

                is InstallSessionOutcome.Success -> {
                    StoreUpdateNotifications.removeReady(context, event.appId)
                    coordinator.completeInstall(event.appId, outcome)
                    syncState()
                    refreshInstalledVersions(apps)
                    Toast.makeText(
                        context,
                        "${app?.name ?: event.packageName} kuruldu",
                        Toast.LENGTH_SHORT
                    ).show()
                    StoreUpdateTrace.endSession(
                        context, "success", outcome.message, explicitSessionId = traceSid
                    )
                    launchNextQueuedInstallIfForeground()
                    startNextQueuedDownload()
                }

                is InstallSessionOutcome.UserCancelled -> {
                    coordinator.completeInstall(event.appId, outcome)
                    syncState()
                    bannerNotice = "${app?.name ?: event.appId}: ${outcome.message}"
                    StoreUpdateTrace.endSession(
                        context, "cancelled", outcome.message, explicitSessionId = traceSid
                    )
                    // CRITICAL: continue installing all other queued apps!
                    launchNextQueuedInstallIfForeground()
                    startNextQueuedDownload()
                }

                is InstallSessionOutcome.Failure -> {
                    coordinator.completeInstall(event.appId, outcome)
                    syncState()
                    bannerNotice = "${app?.name ?: event.appId}: ${outcome.message}"
                    StoreUpdateTrace.endSession(
                        context, "error", outcome.message, explicitSessionId = traceSid
                    )
                    // CRITICAL: continue installing all other queued apps!
                    launchNextQueuedInstallIfForeground()
                    startNextQueuedDownload()
                }
            }
        }
    }

    // Re-sync installed versions whenever Android broadcasts a package change.
    LaunchedEffect(packageChangeRevision) {
        if (packageChangeRevision > 0 && apps.isNotEmpty()) {
            refreshInstalledVersions(apps)
            launchNextQueuedInstallIfForeground()
        }
    }

    // Reconcile state cleanly on Activity resume (never deactivate queue!).
    LaunchedEffect(statusRefreshKey) {
        if (statusRefreshKey > 0 && apps.isNotEmpty()) {
            refreshInstalledVersions(apps)
            val activeInstall = coordinator.activeInstall
            if (activeInstall != null) {
                // If user backgrounded before confirmation dialog launched, launch deferred intent now.
                val deferredConfirm = StoreInstallEvents.consumePendingConfirmationIntent(activeInstall.sessionId)
                if (deferredConfirm != null) {
                    try {
                        context.startActivity(deferredConfirm)
                    } catch (error: Exception) {
                        StoreUpdateTrace.exception(context, "deferred_confirm_failed", error)
                    }
                } else if (!awaitingPermission && !isPackageInstallerSessionActive(context, activeInstall.sessionId)) {
                    // Wait briefly so late BroadcastReceiver callbacks finish delivering.
                    delay(600)
                    val stillActive = coordinator.activeInstall
                    if (stillActive != null && stillActive.appId == activeInstall.appId) {
                        val observed = withContext(Dispatchers.IO) {
                            readInstalledVersionCode(context, stillActive.packageName)
                        }
                        if (observed != null && observed >= stillActive.versionCode) {
                            StoreUpdateNotifications.removeReady(context, stillActive.appId)
                            coordinator.completeInstall(
                                stillActive.appId,
                                InstallSessionOutcome.Success(0, "Kurulum tamamlandı (v$observed).")
                            )
                        } else {
                            // Session disappeared without a callback — mark ready & move queue forward cleanly.
                            coordinator.recoverOrphanedInstall(
                                "Kurulum ekranından dönüldü; sonuç alınamadı (kurulu sürüm: ${observed ?: "yok"})."
                            )
                        }
                        syncState()
                    }
                }
            }
            launchNextQueuedInstallIfForeground()
            startNextQueuedDownload()
        }
    }

    LaunchedEffect(apps) {
        if (apps.isNotEmpty()) {
            val validReady = StoreUpdateNotifications.readyAppIds(context)
                .filter { id ->
                    val app = apps.firstOrNull { it.id == id } ?: return@filter false
                    val code = app.release?.versionCode?.toLong() ?: return@filter false
                    StoreUpdateNotifications.hasReadyVersion(context, id, code)
                }.toSet()
            coordinator.pruneMissingReady(validReady)
            syncState()
            startNextQueuedDownload()
            if (activityResumed) launchNextQueuedInstallIfForeground()
        }
    }

    LaunchedEffect(activityResumed, queueSnap.readyQueue, queueSnap.installQueueActive, queueSnap.activeInstall, apps) {
        if (activityResumed) launchNextQueuedInstallIfForeground()
    }

    // Handle notification tap or initial launch.
    LaunchedEffect(installRequest) {
        refreshCatalog()
        val targetAppId = installRequest?.first ?: return@LaunchedEffect
        StoreUpdateTrace.record(
            context, "notification", "install_intent_received",
            "User opened ready-update notification",
            extra = mapOf("appId" to targetAppId)
        )
        coordinator.enqueueReadyInstall(targetAppId)
        syncState()
        launchNextQueuedInstallIfForeground()
    }

    // Monitor active DownloadManager request.
    LaunchedEffect(queueSnap.activeDownload?.downloadId) {
        val active = queueSnap.activeDownload ?: return@LaunchedEffect
        val id = active.downloadId
        val traceSid = traceSessionByApp[active.appId]
        var lastLoggedMilestone = -1
        var lastStatus: Int? = null
        var lastReason: Int? = null

        StoreUpdateTrace.pipelineEvent(
            context, "download_monitor", "started", "Download progress monitor attached",
            appId = active.appId, packageName = active.packageName, versionCode = active.versionCode,
            downloadId = id, startedAtMs = active.startedAtMs, explicitSessionId = traceSid
        )

        while (coordinator.activeDownload?.downloadId == id) {
            val snapshot = try {
                withContext(Dispatchers.IO) {
                    val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                    val cursor = manager.query(DownloadManager.Query().setFilterById(id)) ?: return@withContext null
                    cursor.use {
                        if (!it.moveToFirst()) return@use null
                        val status = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                        val current = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                        val total = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                        val reason = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                        Triple(
                            status,
                            if (total > 0) (current * 100 / total).toInt().coerceIn(0, 100) else 0,
                            reason
                        )
                    }
                }
            } catch (error: Exception) {
                StoreUpdateTrace.exception(
                    context, "download_query_exception", error,
                    extra = mapOf("downloadId" to id, "appId" to active.appId),
                    explicitSessionId = traceSid
                )
                null
            }

            if (snapshot == null) {
                val msg = "İndirme durumu okunamadı (DownloadManager kaydı kayıp)."
                coordinator.handleDownloadFailure(active.appId, DownloadManager.ERROR_HTTP_DATA_ERROR, msg)
                syncState()
                bannerNotice = "${active.appId}: $msg"
                startNextQueuedDownload()
                break
            }

            downloadPercent = snapshot.second
            if (lastStatus != snapshot.first || lastReason != snapshot.third) {
                StoreUpdateTrace.pipelineEvent(
                    context, "download_status", "changed", "DownloadManager status changed",
                    appId = active.appId, packageName = active.packageName, versionCode = active.versionCode,
                    downloadId = id, httpCode = snapshot.third.takeIf { it in 100..599 },
                    extra = mapOf("status" to snapshot.first, "reason" to snapshot.third, "percent" to snapshot.second),
                    explicitSessionId = traceSid
                )
                lastStatus = snapshot.first
                lastReason = snapshot.third
            }

            val milestone = (snapshot.second / 20) * 20
            if (milestone >= 0 && milestone > lastLoggedMilestone) {
                lastLoggedMilestone = milestone
                StoreUpdateTrace.pipelineEvent(
                    context, "download_progress", "progress", "Download reached %$milestone",
                    appId = active.appId, downloadId = id,
                    extra = mapOf("percent" to snapshot.second), explicitSessionId = traceSid
                )
            }

            when (snapshot.first) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    val app = apps.firstOrNull { it.id == active.appId }
                    coordinator.markDownloadCompletedWaitingValidation(active.appId)
                    syncState()
                    val now = System.currentTimeMillis()
                    StoreUpdateTrace.pipelineEvent(
                        context, "download", "completed", "DownloadManager reported STATUS_SUCCESSFUL",
                        appId = active.appId, packageName = active.packageName, versionCode = active.versionCode,
                        downloadId = id, startedAtMs = active.startedAtMs, endedAtMs = now,
                        explicitSessionId = traceSid
                    )
                    scope.launch {
                        val sourceFile = try {
                            storeDownloadFile(context, active.appId, active.versionCode)
                        } catch (error: Exception) {
                            coordinator.markValidationFailed(active.appId, error.message ?: "İndirme dosyası açılamadı.")
                            syncState()
                            startNextQueuedDownload()
                            return@launch
                        }
                        if (!sourceFile.isFile || sourceFile.length() <= 0L || app == null) {
                            val err = "İndirilen APK dosyası bulunamadı veya boş: ${sourceFile.name}"
                            coordinator.markValidationFailed(active.appId, err)
                            syncState()
                            bannerNotice = err
                            StoreUpdateTrace.endSession(context, "error", err, explicitSessionId = traceSid)
                            startNextQueuedDownload()
                            return@launch
                        }

                        val validationResult = withContext(Dispatchers.IO) {
                            val identityError = validateApkIdentityFromFile(
                                context, sourceFile, app.packageName, active.versionCode
                            )
                            if (identityError != null) {
                                return@withContext null to identityError
                            }
                            val stagedUri = createInstallableApkUri(context, sourceFile)
                            val shaError = verifyApkSha256(context, stagedUri, app, traceSid)
                            if (shaError != null) null to shaError else stagedUri to null
                        }

                        val stagedUri = validationResult.first
                        val validationError = validationResult.second
                        if (validationError != null || stagedUri == null) {
                            val err = validationError ?: "Paket doğrulanamadı."
                            coordinator.markValidationFailed(active.appId, err)
                            syncState()
                            bannerNotice = "${app.name}: $err"
                            StoreUpdateTrace.pipelineEvent(
                                context, "validate", "error", err,
                                appId = app.id, packageName = app.packageName,
                                versionCode = active.versionCode, downloadId = id,
                                errorDetail = err, explicitSessionId = traceSid
                            )
                            StoreUpdateTrace.endSession(context, "error", err, explicitSessionId = traceSid)
                        } else {
                            StoreUpdateNotifications.saveReady(context, app, stagedUri)
                            coordinator.markValidationSucceeded(app.id)
                            syncState()
                            StoreUpdateTrace.pipelineEvent(
                                context, "validate", "ok", "APK identity, signature and SHA-256 checks passed",
                                appId = app.id, packageName = app.packageName,
                                versionCode = active.versionCode, downloadId = id,
                                explicitSessionId = traceSid
                            )
                        }
                        // Independent pipelines: immediately start next download AND next install!
                        startNextQueuedDownload()
                        launchNextQueuedInstallIfForeground()
                    }
                    break
                }

                DownloadManager.STATUS_FAILED -> {
                    val appName = apps.firstOrNull { it.id == active.appId }?.name ?: active.appId
                    val failureMsg = describeStoreDownloadFailure(appName, snapshot.third)
                    StoreUpdateTrace.pipelineEvent(
                        context, "download", "error", "DownloadManager STATUS_FAILED",
                        appId = active.appId, packageName = active.packageName,
                        versionCode = active.versionCode, downloadId = id,
                        startedAtMs = active.startedAtMs, endedAtMs = System.currentTimeMillis(),
                        httpCode = snapshot.third.takeIf { it in 100..599 },
                        errorDetail = failureMsg,
                        extra = mapOf("reasonCode" to snapshot.third),
                        explicitSessionId = traceSid
                    )
                    val decision = coordinator.handleDownloadFailure(active.appId, snapshot.third, failureMsg)
                    syncState()
                    when (decision) {
                        is DownloadRetryDecision.RefreshAssetAndRetry -> {
                            bannerNotice = "$appName: HTTP 404 alındı, GitHub Release bağlantısı yenileniyor…"
                            startNextQueuedDownload()
                        }

                        is DownloadRetryDecision.RetryAfterDelay -> {
                            bannerNotice = "$appName: geçici ağ hatası, yeniden denenecek (${decision.attempt}/${DownloadRetryPolicy.MAX_TRANSIENT_RETRIES})."
                            scope.launch {
                                delay(decision.delayMs)
                                startNextQueuedDownload()
                            }
                        }

                        is DownloadRetryDecision.GiveUp -> {
                            bannerNotice = failureMsg
                            StoreUpdateTrace.endSession(context, "error", failureMsg, explicitSessionId = traceSid)
                            startNextQueuedDownload()
                            launchNextQueuedInstallIfForeground()
                        }
                    }
                    break
                }

                else -> delay(450)
            }
        }
    }

    var selectedFilter by remember { mutableStateOf(StoreFilter.ALL) }
    val appStates = remember(apps, installedVersions, catalogRevision) {
        apps.associate { app ->
            val installedCode = installedVersions[app.id]
            app.id to resolveStorePackageState(installedCode, app.release?.versionCode?.toLong())
        }
    }
    val filterCounts = remember(apps, appStates) {
        mapOf(
            StoreFilter.ALL to apps.size,
            StoreFilter.UPDATES to apps.count { appStates[it.id] == StorePackageState.UPDATE_AVAILABLE },
            StoreFilter.UP_TO_DATE to apps.count { appStates[it.id] == StorePackageState.UP_TO_DATE },
            StoreFilter.NOT_INSTALLED to apps.count { appStates[it.id] == StorePackageState.NOT_INSTALLED }
        )
    }
    val filteredApps = remember(apps, appStates, selectedFilter) {
        when (selectedFilter) {
            StoreFilter.ALL -> apps
            StoreFilter.UPDATES -> apps.filter { appStates[it.id] == StorePackageState.UPDATE_AVAILABLE }
            StoreFilter.UP_TO_DATE -> apps.filter { appStates[it.id] == StorePackageState.UP_TO_DATE }
            StoreFilter.NOT_INSTALLED -> apps.filter { appStates[it.id] == StorePackageState.NOT_INSTALLED }
        }
    }
    val activeDownloadAppName = remember(queueSnap.activeDownload, apps) {
        queueSnap.activeDownload?.let { active ->
            apps.firstOrNull { it.id == active.appId }?.name
        }
    }
    val readyCount = remember(apps, queueSnap.readyQueue, catalogRevision) {
        apps.count { app ->
            app.release?.let {
                StoreUpdateNotifications.hasReadyVersion(context, app.id, it.versionCode.toLong())
            } ?: false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                drawRect(color = StoreColors.Background)
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            StoreColors.Emerald.copy(alpha = 0.11f),
                            StoreColors.BackgroundGlow.copy(alpha = 0.45f),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.88f, size.height * 0.04f),
                        radius = size.maxDimension * 0.58f
                    )
                )
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .widthIn(max = 720.dp)
                .align(Alignment.TopCenter)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val refreshTransition = rememberInfiniteTransition(label = "catalog-refresh")
            val refreshRotation by refreshTransition.animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(animation = tween(850, easing = LinearEasing)),
                label = "refresh-rotation"
            )
            Spacer(Modifier.height(4.dp))
            StoreHeaderBar(
                appCount = apps.size,
                updateCount = filterCounts[StoreFilter.UPDATES] ?: 0,
                loading = loading,
                refreshRotation = refreshRotation,
                onOpenLogs = {
                    StoreUpdateTrace.record(context, "diagnostics", "log_button_tapped", "User opened system diagnostics")
                    showTraceLog = true
                },
                onSendVmLogs = {
                    StoreUpdateTrace.record(context, "diagnostics", "vm_upload_started", "User sent My App Store diagnostics to central VM")
                    Toast.makeText(context, "Loglar VM'ye gönderiliyor…", Toast.LENGTH_SHORT).show()
                    VmLogSender.send(context, StoreUpdateTrace.exportJson(context)) { result ->
                        result.onSuccess { count ->
                            StoreUpdateTrace.record(context, "diagnostics", "vm_upload_success", "Central VM accepted $count events")
                            Toast.makeText(context, "Loglar VM'ye gönderildi ($count olay).", Toast.LENGTH_LONG).show()
                        }.onFailure { error ->
                            StoreUpdateTrace.exception(context, "vm_upload_failed", error)
                            Toast.makeText(context, "Log gönderilemedi: ${error.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                },
                onOpenSettings = { showSettingsMenu = true },
                onRefresh = {
                    StoreUpdateTrace.record(context, "catalog", "manual_refresh_tapped", "User tapped refresh button")
                    refreshCatalog()
                }
            )

            AnimatedVisibility(
                visible = loading && apps.isEmpty(),
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = StoreColors.Surface
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(CircleShape),
                            color = StoreColors.Emerald,
                            trackColor = StoreColors.SurfaceMuted
                        )
                        Text(
                            "Uygulama kataloğu kontrol ediliyor…",
                            style = MaterialTheme.typography.bodySmall,
                            color = StoreColors.TextSecondary
                        )
                    }
                }
            }

            loadError?.let { StoreNoticeBanner(message = it, isError = true) }
            bannerNotice?.let { StoreNoticeBanner(message = it, isError = true, onDismiss = { bannerNotice = null }) }

            if (apps.isNotEmpty()) {
                StoreStatusHeroCard(
                    activeAppName = activeDownloadAppName,
                    downloadPercent = downloadPercent,
                    queuedCount = queueSnap.downloadQueue.size,
                    readyCount = readyCount,
                    updateCount = filterCounts[StoreFilter.UPDATES] ?: 0
                )
                StoreFilterStrip(
                    selected = selectedFilter,
                    counts = filterCounts,
                    onSelect = { selectedFilter = it }
                )
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (filteredApps.isEmpty() && !loading) {
                    item {
                        StoreEmptyStateCard(
                            title = if (apps.isEmpty()) "Katalog henüz boş" else "Bu filtrede uygulama yok",
                            description = if (apps.isEmpty()) {
                                "Yenile düğmesine dokunarak app-catalog.json dosyasını tekrar yükleyebilirsin."
                            } else {
                                "Seçili durumda listelenecek uygulama bulunamadı."
                            },
                            onResetFilter = if (apps.isNotEmpty() && selectedFilter != StoreFilter.ALL) {
                                { selectedFilter = StoreFilter.ALL }
                            } else null
                        )
                    }
                }
                items(filteredApps, key = { it.id }) { app ->
                    val pkgState = appStates[app.id] ?: StorePackageState.NOT_INSTALLED
                    val releaseCode = app.release?.versionCode?.toLong()
                    val isReady = releaseCode != null &&
                        StoreUpdateNotifications.hasReadyVersion(context, app.id, releaseCode)
                    val displayStatus = coordinator.resolveDisplayStatus(app.id, pkgState, isReady)
                    val isUpdating = queueSnap.activeDownload?.appId == app.id
                    val isValidating = queueSnap.validatingAppId == app.id
                    val isQueued = queueSnap.downloadQueue.contains(app.id)
                    val isInstalling = queueSnap.activeInstall?.appId == app.id
                    val nextReady = coordinator.peekNextInstall()
                    val isFirstReady = nextReady == null || nextReady == app.id || queueSnap.readyQueue.firstOrNull() == app.id

                    StorePolishedAppCard(
                        app = app,
                        context = context,
                        packageState = pkgState,
                        busy = false,
                        isUpdating = isUpdating,
                        isValidating = isValidating,
                        isQueued = isQueued,
                        queuePosition = queueSnap.downloadQueue.indexOf(app.id) + 1,
                        isReady = isReady,
                        isInstalling = isInstalling,
                        isFirstReady = isFirstReady,
                        downloadPercent = if (isUpdating) downloadPercent else 0,
                        installStatus = displayStatus,
                        errorMessage = queueSnap.perAppErrors[app.id],
                        onOpenDetails = {
                            StoreUpdateTrace.record(
                                context, "app_card", "details_opened", "User opened app details",
                                extra = mapOf("appId" to app.id, "packageName" to app.packageName)
                            )
                            selectedApp = app
                        },
                        onInstall = {
                            bannerNotice = null
                            coordinator.clearAppError(app.id)
                            val readyUri = if (releaseCode != null &&
                                StoreUpdateNotifications.hasReadyVersion(context, app.id, releaseCode)
                            ) StoreUpdateNotifications.installUri(context, app.id) else null

                            StoreUpdateTrace.pipelineEvent(
                                context, "update_button", "tapped", "User tapped install/update button",
                                appId = app.id, packageName = app.packageName, versionCode = releaseCode,
                                extra = mapOf("alreadyReady" to (readyUri != null))
                            )

                            val added = if (readyUri != null) {
                                coordinator.enqueueReadyInstall(app.id)
                            } else {
                                coordinator.enqueueDownload(app.id, hasReadyApk = false)
                            }
                            syncState()
                            if (!added) {
                                StoreUpdateTrace.pipelineEvent(
                                    context, "download_queue", "duplicate_tap_ignored",
                                    "App is already active or queued",
                                    appId = app.id, packageName = app.packageName, versionCode = releaseCode
                                )
                            } else {
                                if (readyUri != null) {
                                    launchNextQueuedInstallIfForeground()
                                } else {
                                    startNextQueuedDownload()
                                }
                            }
                        }
                    )
                }
            }
        }
    }

    if (showSettingsMenu) {
        StoreSettingsDialog(
            onOpenSigning = { showSettingsMenu = false; showSignerSettings = true },
            onOpenLogs = {
                showSettingsMenu = false
                StoreUpdateTrace.record(context, "diagnostics", "log_opened_from_settings", "System diagnostics opened from settings")
                showTraceLog = true
            },
            onDismiss = { showSettingsMenu = false }
        )
    }
    if (selectedApp != null) StoreAppDetailsDialogPolished(app = selectedApp!!, onDismiss = { selectedApp = null })
    if (showSignerSettings) SignerSetupDialog(onDismiss = { showSignerSettings = false })
    if (showTraceLog) {
        UpdateTraceDialogPolished(
            json = StoreUpdateTrace.exportJson(context),
            onDismiss = { showTraceLog = false },
            onShare = {
                try {
                    val shareIntent = StoreUpdateTrace.shareIntent(context)
                    StoreUpdateTrace.record(
                        context, "diagnostics", "share_started", "System diagnostic JSON share sheet opened",
                        extra = mapOf("timelineCount" to StoreUpdateTrace.timelineCount(context))
                    )
                    context.startActivity(Intent.createChooser(shareIntent, "My App Store sistem loglarını paylaş"))
                } catch (error: Exception) {
                    StoreUpdateTrace.exception(context, "diagnostics_share_exception", error)
                    Toast.makeText(context, "Log dosyası paylaşılamadı: ${error.message}", Toast.LENGTH_LONG).show()
                }
            },
            onCopy = {
                try {
                    val json = StoreUpdateTrace.exportJson(context)
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("my-app-store-diagnostics", json))
                    StoreUpdateTrace.record(
                        context, "diagnostics", "copied", "System diagnostics JSON copied to clipboard",
                        extra = mapOf("characters" to json.length, "timelineCount" to StoreUpdateTrace.timelineCount(context))
                    )
                    Toast.makeText(context, "Sistem logları panoya kopyalandı", Toast.LENGTH_SHORT).show()
                } catch (error: Exception) {
                    StoreUpdateTrace.exception(context, "diagnostics_copy_exception", error)
                    Toast.makeText(context, "Log kopyalanamadı: ${error.message}", Toast.LENGTH_LONG).show()
                }
            },
            onClear = {
                StoreUpdateTrace.clear(context)
                Toast.makeText(context, "Sistem logları temizlendi", Toast.LENGTH_SHORT).show()
            }
        )
    }
}

private fun validateDownloadedApk(
    context: Context,
    uri: Uri,
    app: StoreAppListing,
    traceSessionId: String? = null
): String? {
    val expectedVersion = app.release?.versionCode?.toLong()
        ?: return "Katalogda beklenen APK sürümü bulunamadı."
    val identityError = validateApkIdentity(context, uri, app.packageName, expectedVersion)
    if (identityError != null) {
        StoreUpdateTrace.pipelineEvent(
            context, "apk_validation", "identity_failed", identityError,
            appId = app.id, packageName = app.packageName, versionCode = expectedVersion,
            errorDetail = identityError, explicitSessionId = traceSessionId
        )
        return identityError
    }
    return verifyApkSha256(context, uri, app, traceSessionId)
}

private fun verifyApkSha256(
    context: Context,
    uri: Uri,
    app: StoreAppListing,
    traceSessionId: String? = null
): String? {
    val startedAt = System.currentTimeMillis()
    val expected = app.release?.sha256
    if (expected.isNullOrBlank()) {
        StoreUpdateTrace.pipelineEvent(
            context, "apk_validation", "sha256_skipped",
            "Catalog does not provide SHA-256; identity and signature checks passed",
            appId = app.id, packageName = app.packageName, versionCode = app.release?.versionCode?.toLong(),
            explicitSessionId = traceSessionId
        )
        return null
    }
    return try {
        val digest = MessageDigest.getInstance("SHA-256")
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        } ?: throw java.io.IOException("Staged APK FileProvider URI could not be opened")
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (actual.equals(expected, ignoreCase = true)) {
            StoreUpdateTrace.pipelineEvent(
                context, "apk_validation", "sha256_passed", "APK SHA-256 matches catalog",
                appId = app.id, packageName = app.packageName, versionCode = app.release?.versionCode?.toLong(),
                startedAtMs = startedAt, endedAtMs = System.currentTimeMillis(),
                extra = mapOf("expectedSha256" to expected, "actualSha256" to actual),
                explicitSessionId = traceSessionId
            )
            null
        } else {
            val err = "APK SHA-256 doğrulaması başarısız. Kurulum iptal edildi."
            StoreUpdateTrace.pipelineEvent(
                context, "apk_validation", "sha256_failed", err,
                appId = app.id, packageName = app.packageName, versionCode = app.release?.versionCode?.toLong(),
                startedAtMs = startedAt, endedAtMs = System.currentTimeMillis(),
                errorDetail = err,
                extra = mapOf("expectedSha256" to expected, "actualSha256" to actual),
                explicitSessionId = traceSessionId
            )
            err
        }
    } catch (error: Exception) {
        StoreUpdateTrace.exception(
            context, "apk_sha256_exception", error,
            extra = mapOf("appId" to app.id), explicitSessionId = traceSessionId
        )
        "APK doğrulanamadı: ${error.message ?: "bilinmeyen hata"}"
    }
}

internal fun launchApkInstaller(context: Context, uri: Uri): String? {
    val installIntent = createApkInstallIntent(uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val canRequestInstalls = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
        context.packageManager.canRequestPackageInstalls()
    return try {
        try {
            context.startActivity(installIntent)
        } catch (_: android.content.ActivityNotFoundException) {
            val fallback = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                clipData = ClipData.newUri(context.contentResolver, "APK", uri)
            }
            context.startActivity(fallback)
        }
        null
    } catch (error: Exception) {
        StoreUpdateTrace.exception(
            context, "installer_start_exception", error,
            extra = mapOf("canRequestPackageInstalls" to canRequestInstalls)
        )
        "Kurulum ekranı açılamadı (${error.javaClass.simpleName}): ${error.message ?: "neden belirtilmedi"}. My App Store için 'Bilinmeyen uygulamaları yükle' iznini kontrol et."
    }
}
