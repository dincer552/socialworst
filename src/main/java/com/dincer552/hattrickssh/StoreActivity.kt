package com.dincer552.hattrickssh

import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import org.json.JSONArray

private const val MANUAL_QUEUE_PREFS = "store_manual_update_queue"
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
        reason == DownloadManager.ERROR_BLOCKED -> "Android indirmeyi engelledi. Ağ veya sistem indirme ayarlarını kontrol edin."
        reason == DownloadManager.ERROR_UNHANDLED_HTTP_CODE -> "Sunucu indirme için desteklenmeyen bir HTTP yanıtı verdi."
        else -> "Android DownloadManager hata kodu: $reason."
    }
    return "$appName indirilemedi: $detail"
}

private fun readManualQueueIds(context: Context): List<String> {
    val prefs = context.getSharedPreferences(MANUAL_QUEUE_PREFS, Context.MODE_PRIVATE)
    return try {
        val array = JSONArray(prefs.getString(MANUAL_QUEUE_IDS, "[]") ?: "[]")
        (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
    } catch (_: Exception) {
        emptyList()
    }
}

private fun writeManualQueueIds(context: Context, ids: List<String>) {
    val array = JSONArray()
    ids.distinct().forEach(array::put)
    context.getSharedPreferences(MANUAL_QUEUE_PREFS, Context.MODE_PRIVATE)
        .edit().putString(MANUAL_QUEUE_IDS, array.toString()).apply()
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
        StoreUpdateTrace.record(this, "activity", "on_create", "StoreActivity created", extra = mapOf(
            "intentAction" to intent?.action,
            "installAppId" to intent?.getStringExtra("install_app_id"),
            "savedInstanceState" to (savedInstanceState != null)
        ))
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        // Manual update downloads are now queued by the store UI. Stop the legacy
        // parallel prefetch worker so it cannot bypass the per-app FIFO queue.
        try {
            StoreUpdateWorker.cancelAll(this)
            StoreUpdateTrace.record(this, "worker", "legacy_worker_cancelled", "Legacy parallel updater cancelled to preserve FIFO queue")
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
        StoreUpdateTrace.record(this, "activity", "on_new_intent", "StoreActivity received new intent", extra = mapOf(
            "action" to intent.action,
            "installAppId" to intent.getStringExtra("install_app_id")
        ))
        captureInstallRequest(intent)
    }

    override fun onResume() {
        super.onResume()
        activityResumedState.value = true
        resumeRevision.intValue += 1
        StoreUpdateTrace.record(this, "activity", "on_resume", "StoreActivity resumed", extra = mapOf(
            "resumeRevision" to resumeRevision.intValue,
            "canRequestPackageInstalls" to (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls())
        ))
    }

    override fun onPause() {
        StoreUpdateTrace.record(this, "activity", "on_pause", "StoreActivity paused", extra = mapOf(
            "resumeRevision" to resumeRevision.intValue
        ))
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
    var apps by remember { mutableStateOf<List<StoreAppListing>>(emptyList()) }
    var catalogRevision by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }
    val manualQueuePrefs = remember {
        context.getSharedPreferences(MANUAL_QUEUE_PREFS, Context.MODE_PRIVATE)
    }
    var updateQueueIds by remember { mutableStateOf(readManualQueueIds(context)) }
    var installQueueActive by remember {
        mutableStateOf(manualQueuePrefs.getBoolean(MANUAL_INSTALL_QUEUE_ACTIVE, false))
    }
    var downloadId by remember {
        mutableStateOf(manualQueuePrefs.getLong(MANUAL_ACTIVE_DOWNLOAD_ID, -1L).takeIf { it > 0L })
    }
    var activeDownloadAppId by remember {
        mutableStateOf(manualQueuePrefs.getString(MANUAL_ACTIVE_APP_ID, null))
    }
    var downloadingApp by remember { mutableStateOf<StoreAppListing?>(null) }
    var downloadPercent by remember { mutableIntStateOf(0) }
    var updatePhase by remember { mutableStateOf<String?>(null) }
    var activeUpdateAppId by remember { mutableStateOf<String?>(null) }
    var validatingAppId by remember { mutableStateOf<String?>(null) }
    var readyOrder by remember { mutableStateOf(StoreUpdateNotifications.readyAppIds(context)) }
    var installingAppId by remember {
        mutableStateOf(manualQueuePrefs.getString(MANUAL_INSTALLING_APP_ID, null))
    }
    var installUri by remember { mutableStateOf<Uri?>(null) }
    var installPackageName by remember { mutableStateOf<String?>(null) }
    var readyInstallAppId by remember { mutableStateOf<String?>(null) }
    var installError by remember { mutableStateOf<String?>(null) }
    var showSignerSettings by remember { mutableStateOf(false) }
    var showTraceLog by remember { mutableStateOf(false) }
    var showSettingsMenu by remember { mutableStateOf(false) }
    var selectedApp by remember { mutableStateOf<StoreAppListing?>(null) }

    LaunchedEffect(Unit) {
        StoreUpdateTrace.record(context, "store_state", "restored", "Restored queue state after screen creation",
            extra = mapOf("queuedAppIds" to updateQueueIds.joinToString(","),
                "activeDownloadId" to downloadId, "activeDownloadAppId" to activeDownloadAppId,
                "installingAppId" to installingAppId, "installQueueActive" to installQueueActive,
                "readyAppIds" to readyOrder.joinToString(",")))
    }

    fun refreshCatalog() {
        if (loading) {
            StoreUpdateTrace.record(context, "catalog", "refresh_ignored", "Catalog refresh already running")
            return
        }
        loading = true
        loadError = null
        val refreshStartedAt = System.currentTimeMillis()
        StoreUpdateTrace.record(context, "catalog", "refresh_start", "Catalog refresh started")
        scope.launch {
            try {
                apps = StoreCatalogManager.loadCatalog(context)
                catalogRevision++
                StoreUpdateTrace.record(context, "catalog", "refresh_success", "Catalog loaded", extra = mapOf(
                    "appCount" to apps.size,
                    "durationMs" to (System.currentTimeMillis() - refreshStartedAt),
                    "usedCache" to StoreCatalogManager.usedCache,
                    "httpCode" to StoreCatalogManager.lastHttpCode,
                    "errorHint" to StoreCatalogManager.lastErrorHint
                ))
                if (apps.isEmpty()) {
                    loadError = "Katalog boş. app-catalog.json dosyasını kontrol edin."
                } else if (StoreCatalogManager.lastErrorHint != null) {
                    loadError = StoreCatalogManager.lastErrorHint
                } else {
                    loadError = null
                }
            } catch (error: Exception) {
                loadError = error.message ?: "Uygulama kataloğu alınamadı."
                StoreUpdateTrace.exception(context, "catalog_refresh_exception", error, mapOf(
                    "durationMs" to (System.currentTimeMillis() - refreshStartedAt)
                ))
            } finally {
                loading = false
            }
        }
    }

    fun setInstallQueueActive(active: Boolean) {
        val previous = installQueueActive
        installQueueActive = active
        manualQueuePrefs.edit().putBoolean(MANUAL_INSTALL_QUEUE_ACTIVE, active).apply()
        if (previous != active) StoreUpdateTrace.record(context, "install_queue",
            if (active) "activated" else "deactivated", "Install queue active state changed",
            extra = mapOf("previous" to previous, "active" to active,
                "queuedAppIds" to updateQueueIds.joinToString(","),
                "readyAppIds" to readyOrder.joinToString(","),
                "installingAppId" to installingAppId))
    }

    val installPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = installUri
        val canInstall = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()
        StoreUpdateTrace.record(context, "permission", if (canInstall) "granted" else "denied",
            "Returned from unknown-app install permission settings", extra = mapOf(
                "resultCode" to result.resultCode, "canRequestPackageInstalls" to canInstall,
                "installingAppId" to installingAppId, "uriScheme" to uri?.scheme))
        if (uri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            context.packageManager.canRequestPackageInstalls()
        ) {
            val packageName = installPackageName
            updatePhase = "kuruluyor"
            val error = if (packageName != null) {
                launchStoreInstallOrUpdate(context, uri, packageName)
            } else {
                launchApkInstaller(context, uri)
            }
            if (error != null) {
                installError = error
                installingAppId = null
                manualQueuePrefs.edit().remove(MANUAL_INSTALLING_APP_ID).remove(MANUAL_INSTALL_STARTED_AT).apply()
                updatePhase = null
                activeUpdateAppId = null
                readyInstallAppId = null
                setInstallQueueActive(false)
            } else {
                // Keep the validated APK until Android reports that installation succeeded.
            }
        } else if (uri != null) {
            installError = "Kurulum izni verilmedi. Ayarlar → bilinen kaynaklar: My App Store açın."
            installingAppId = null
            manualQueuePrefs.edit().remove(MANUAL_INSTALLING_APP_ID).remove(MANUAL_INSTALL_STARTED_AT).apply()
            readyInstallAppId = null
            updatePhase = null
            activeUpdateAppId = null
            setInstallQueueActive(false)
        }
    }

    fun launchReadyInstall(app: StoreAppListing, uri: Uri) {
        if (installingAppId != null) {
            StoreUpdateTrace.record(context, "install", "launch_blocked", "Another install is active",
                extra = mapOf("requestedAppId" to app.id, "installingAppId" to installingAppId))
            return
        }
        StoreUpdateTrace.record(context, "install", "prepare_start", "Preparing ready APK",
            extra = mapOf("appId" to app.id, "packageName" to app.packageName,
                "versionCode" to app.versionCode, "sourceUriScheme" to uri.scheme,
                "sourceUriAuthority" to uri.authority))
        installError = null
        installUri = null
        installPackageName = app.packageName
        readyInstallAppId = app.id
        installingAppId = app.id
        manualQueuePrefs.edit()
            .putString(MANUAL_INSTALLING_APP_ID, app.id)
            .putLong(MANUAL_INSTALL_STARTED_AT, System.currentTimeMillis())
            .apply()
        updatePhase = "hazirlaniyor"
        // Older ready-queue entries may still contain DownloadManager's
        // content://downloads URI. Copy every queued APK into our FileProvider
        // before handing it to Android's package installer.
        scope.launch {
            try {
                val stageStarted = System.currentTimeMillis()
                val stagedUri = withContext(Dispatchers.IO) {
                    try {
                        createInstallableApkUri(context, uri)
                    } catch (staleDownloadUri: Exception) {
                        StoreUpdateTrace.record(context, "file_stage", "source_uri_unreadable",
                            staleDownloadUri.message ?: staleDownloadUri.javaClass.simpleName,
                            extra = mapOf("appId" to app.id, "uriScheme" to uri.scheme,
                                "uriAuthority" to uri.authority))
                        val downloadedFile = storeDownloadFile(context, app.id, app.versionCode.toLong())
                        if (!downloadedFile.isFile || downloadedFile.length() <= 0L) throw staleDownloadUri
                        createInstallableApkUri(context, downloadedFile)
                    }
                }
                StoreUpdateTrace.record(context, "file_stage", "success", "Ready APK staged in FileProvider cache",
                    extra = mapOf("appId" to app.id, "stagedUriScheme" to stagedUri.scheme,
                        "stagedUriAuthority" to stagedUri.authority,
                        "durationMs" to (System.currentTimeMillis() - stageStarted)))
                installUri = stagedUri
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    !context.packageManager.canRequestPackageInstalls()
                ) {
                    updatePhase = "izin"
                    StoreUpdateTrace.record(context, "permission", "request_started",
                        "Opening Android unknown-app install permission settings",
                        extra = mapOf("packageName" to context.packageName, "appId" to app.id))
                    installPermissionLauncher.launch(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    )
                } else {
                    StoreUpdateTrace.record(context, "permission", "already_granted",
                        "Unknown-app installation permission already granted", extra = mapOf("appId" to app.id))
                    updatePhase = "kuruluyor"
                    val error = launchStoreInstallOrUpdate(
                        context, stagedUri, app.packageName, app.versionCode.toLong()
                    )
                    if (error != null) {
                        installError = error
                        installingAppId = null
                        manualQueuePrefs.edit().remove(MANUAL_INSTALLING_APP_ID).remove(MANUAL_INSTALL_STARTED_AT).apply()
                        updatePhase = null
                        readyInstallAppId = null
                        setInstallQueueActive(false)
                    }
                }
            } catch (error: Exception) {
                StoreUpdateTrace.exception(context, "install_prepare_exception", error,
                    mapOf("appId" to app.id, "packageName" to app.packageName, "sourceUriScheme" to uri.scheme))
                installError = "APK kurulum için hazırlanamadı: ${error.message ?: error.javaClass.simpleName}"
                installingAppId = null
                manualQueuePrefs.edit().remove(MANUAL_INSTALLING_APP_ID).remove(MANUAL_INSTALL_STARTED_AT).apply()
                updatePhase = null
                readyInstallAppId = null
                setInstallQueueActive(false)
            }
        }
    }

    fun launchNextQueuedInstallIfForeground() {
        if (!activityResumed || !installQueueActive || installingAppId != null || apps.isEmpty()) return
        val nextReadyId = readyOrder.firstOrNull() ?: return
        val nextApp = apps.firstOrNull { it.id == nextReadyId } ?: return
        val nextUri = StoreUpdateNotifications.installUri(context, nextReadyId) ?: return
        launchReadyInstall(nextApp, nextUri)
    }

    fun finishInstallQueueIfIdle() {
        val idle = readyOrder.isEmpty() && updateQueueIds.isEmpty() &&
            downloadId == null && downloadingApp == null && validatingAppId == null && installingAppId == null
        StoreUpdateTrace.record(context, "install_queue", if (idle) "idle" else "not_idle",
            "Install queue idle check", extra = mapOf("readyCount" to readyOrder.size,
                "queuedCount" to updateQueueIds.size, "downloadId" to downloadId,
                "validatingAppId" to validatingAppId, "installingAppId" to installingAppId))
        if (installQueueActive && idle) setInstallQueueActive(false)
    }

    fun startNextQueuedDownload() {
        if (downloadId != null || downloadingApp != null || apps.isEmpty()) {
            if (updateQueueIds.isNotEmpty()) StoreUpdateTrace.record(context, "download_queue", "start_blocked",
                "A download is already active or catalog is not ready", extra = mapOf(
                    "activeDownloadId" to downloadId, "activeDownloadAppId" to activeDownloadAppId,
                    "downloadingAppId" to downloadingApp?.id, "catalogCount" to apps.size,
                    "queuedAppIds" to updateQueueIds.joinToString(",")
                ))
            return
        }
        val nextId = updateQueueIds.firstOrNull() ?: return
        val app = apps.firstOrNull { it.id == nextId }
        StoreUpdateTrace.record(context, "download_queue", "next_item_selected", "Selected next FIFO download item",
            extra = mapOf("appId" to nextId, "queueCount" to updateQueueIds.size,
                "catalogEntryFound" to (app != null), "releaseAvailable" to (app?.release != null)))
        if (app == null || app.release == null) {
            StoreUpdateTrace.record(context, "download_queue", "item_skipped", "Catalog entry or release is missing",
                extra = mapOf("appId" to nextId))
            updateQueueIds = updateQueueIds.drop(1)
            writeManualQueueIds(context, updateQueueIds)
            startNextQueuedDownload()
            finishInstallQueueIfIdle()
            return
        }
        if (StoreUpdateNotifications.hasReadyVersion(context, app.id, app.versionCode.toLong())) {
            StoreUpdateTrace.record(context, "download_queue", "already_ready", "A validated APK is already ready; no second download queued",
                extra = mapOf("appId" to app.id, "versionCode" to app.versionCode))
            readyOrder = (readyOrder + app.id).distinct()
            updateQueueIds = updateQueueIds.drop(1)
            writeManualQueueIds(context, updateQueueIds)
            startNextQueuedDownload()
            launchNextQueuedInstallIfForeground()
            return
        }
        updateQueueIds = updateQueueIds.drop(1)
        writeManualQueueIds(context, updateQueueIds)
        downloadingApp = app
        activeDownloadAppId = app.id
        downloadPercent = 0
        StoreUpdateTrace.startSession(
            context,
            appId = app.id,
            packageName = app.packageName,
            versionName = app.versionName,
            versionCode = app.versionCode.toLong(),
            reason = "user_queue"
        )
        val destinationFile = try {
            storeDownloadFile(context, app.id, app.versionCode.toLong())
        } catch (error: Exception) {
            StoreUpdateTrace.exception(context, "download_destination_error", error,
                mapOf("appId" to app.id, "versionCode" to app.versionCode))
            installError = error.message ?: "İndirme hedef klasörü hazırlanamadı."
            downloadingApp = null
            activeDownloadAppId = null
            StoreUpdateTrace.endSession(context, "error", "download destination unavailable")
            startNextQueuedDownload()
            return
        }
        StoreUpdateTrace.record(context, "download", "start", "DownloadManager request is being created",
            extra = mapOf("appId" to app.id, "packageName" to app.packageName,
                "versionName" to app.versionName, "versionCode" to app.versionCode,
                "urlHost" to Uri.parse(app.downloadUrl).host,
                "destinationName" to destinationFile.name,
                "destinationParentAvailable" to (destinationFile.parentFile?.exists() == true),
                "queueRemaining" to updateQueueIds.size))
        try {
            val request = DownloadManager.Request(Uri.parse(app.downloadUrl))
                .setTitle("${app.name} güncelleniyor")
                .setDescription("${app.versionName} • Sıradaki uygulama")
                .setMimeType("application/vnd.android.package-archive")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setAllowedOverMetered(true)
                .setAllowedOverRoaming(false)
                .setDestinationInExternalFilesDir(
                    context,
                    android.os.Environment.DIRECTORY_DOWNLOADS,
                    "${app.id}-${app.versionCode}.apk"
                )
            val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val enqueued = manager.enqueue(request)
            downloadId = enqueued
            manualQueuePrefs.edit()
                .putLong(MANUAL_ACTIVE_DOWNLOAD_ID, enqueued)
                .putString(MANUAL_ACTIVE_APP_ID, app.id)
                .apply()
            StoreUpdateTrace.event(
                context, "download", "enqueued", "DownloadManager accepted request",
                code = enqueued.toInt(),
                extra = mapOf("downloadId" to enqueued, "appId" to app.id,
                    "destinationName" to destinationFile.name)
            )
        } catch (error: Exception) {
            StoreUpdateTrace.exception(context, "download_enqueue_exception", error,
                mapOf("appId" to app.id, "packageName" to app.packageName,
                    "destinationName" to destinationFile.name))
            installError = error.message ?: "İndirme başlatılamadı."
            downloadingApp = null
            activeDownloadAppId = null
            StoreUpdateTrace.endSession(context, "error", "DownloadManager enqueue failed")
            startNextQueuedDownload()
            finishInstallQueueIfIdle()
        }
    }

    LaunchedEffect(apps) {
        if (apps.isNotEmpty()) {
            readyOrder = StoreUpdateNotifications.readyAppIds(context)
                .filter { id -> apps.any { it.id == id } }
            if (downloadId != null && activeDownloadAppId != null) {
                downloadingApp = apps.firstOrNull { it.id == activeDownloadAppId }
                // The DownloadManager request is already running; the progress effect resumes below.
            } else {
                startNextQueuedDownload()
            }
        }
    }

    LaunchedEffect(activityResumed, readyOrder, installQueueActive, installingAppId, apps) {
        if (activityResumed) launchNextQueuedInstallIfForeground()
    }

    LaunchedEffect(installingAppId) {
        val waitingAppId = installingAppId ?: return@LaunchedEffect
        val startedAt = manualQueuePrefs.getLong(MANUAL_INSTALL_STARTED_AT, System.currentTimeMillis())
        StoreUpdateTrace.record(context, "installer_wait", "tracking_started",
            "Started monitoring time spent waiting for Android installer",
            extra = mapOf("appId" to waitingAppId, "startedAtMs" to startedAt, "phase" to updatePhase))
        while (installingAppId == waitingAppId) {
            delay(15_000)
            if (installingAppId != waitingAppId) break
            val app = apps.firstOrNull { it.id == waitingAppId }
            val installedVersion = app?.let { withContext(Dispatchers.IO) {
                getInstalledVersionCode(context, it.packageName)
            } }
            val elapsedMs = System.currentTimeMillis() - startedAt
            StoreUpdateTrace.record(context, "installer_wait", "still_waiting",
                "Android installer has not returned control to My App Store",
                extra = mapOf("appId" to waitingAppId, "packageName" to app?.packageName,
                    "elapsedMs" to elapsedMs, "phase" to updatePhase,
                    "expectedVersionCode" to app?.versionCode,
                    "installedVersionCode" to installedVersion,
                    "activityResumed" to activityResumed))
        }
        StoreUpdateTrace.record(context, "installer_wait", "tracking_stopped",
            "Installer wait monitor stopped", extra = mapOf("appId" to waitingAppId))
    }

    LaunchedEffect(statusRefreshKey) {
        if (statusRefreshKey > 0 && apps.isNotEmpty() && updatePhase != "izin") {
            val completedId = installingAppId
            if (completedId != null) {
                val installedApp = apps.firstOrNull { it.id == completedId }
                val installedVersion = installedApp?.let { getInstalledVersionCode(context, it.packageName) }
                StoreUpdateTrace.record(context, "installer_return", "package_state_checked",
                    "Returned to store; checking if Android installation completed", extra = mapOf(
                        "appId" to completedId, "packageName" to installedApp?.packageName,
                        "expectedVersionCode" to installedApp?.versionCode,
                        "installedVersionCode" to installedVersion,
                        "readyQueue" to readyOrder.joinToString(","),
                        "downloadQueue" to updateQueueIds.joinToString(",")
                    ))
                if (installedApp != null && installedVersion != null &&
                    installedVersion >= installedApp.versionCode.toLong()
                ) {
                    StoreUpdateTrace.record(context, "installer_return", "success",
                        "Installed package version matches catalog", extra = mapOf(
                            "appId" to completedId, "packageName" to installedApp.packageName,
                            "installedVersionCode" to installedVersion))
                    StoreUpdateNotifications.removeReady(context, completedId)
                    readyOrder = readyOrder.filterNot { it == completedId }
                    Toast.makeText(context, "${installedApp.name} güncellendi", Toast.LENGTH_SHORT).show()
                    installingAppId = null
                    manualQueuePrefs.edit().remove(MANUAL_INSTALLING_APP_ID).remove(MANUAL_INSTALL_STARTED_AT).apply()
                    readyInstallAppId = null
                    updatePhase = null
                    activeUpdateAppId = null
                    if (readyOrder.isEmpty() && updateQueueIds.isEmpty() &&
                        downloadId == null && downloadingApp == null && validatingAppId == null
                    ) {
                        setInstallQueueActive(false)
                    }
                } else {
                    StoreUpdateTrace.record(context, "installer_return", "not_installed",
                        "Returned from installer but expected package version is not installed; possible cancel or pending installer failure",
                        extra = mapOf("appId" to completedId,
                            "packageName" to installedApp?.packageName,
                            "expectedVersionCode" to installedApp?.versionCode,
                            "installedVersionCode" to installedVersion,
                            "interpretation" to "Cannot distinguish user cancel from installer failure with ACTION_INSTALL_PACKAGE alone"))
                    // Cancellation pauses the install chain; the validated APK stays ready for retry.
                    installingAppId = null
                    manualQueuePrefs.edit().remove(MANUAL_INSTALLING_APP_ID).remove(MANUAL_INSTALL_STARTED_AT).apply()
                    readyInstallAppId = null
                    updatePhase = null
                    activeUpdateAppId = null
                    setInstallQueueActive(false)
                }
            } else if (updatePhase == "kuruluyor") {
                StoreUpdateTrace.record(context, "installer_return", "no_active_package",
                    "Activity resumed without a persisted installing package id",
                    extra = mapOf("activeUpdateAppId" to activeUpdateAppId))
                updatePhase = null
                activeUpdateAppId = null
            }
            startNextQueuedDownload()
        }
    }

    LaunchedEffect(installRequest) {
        refreshCatalog()
        val installAppIdFromIntent = installRequest?.first
        if (installAppIdFromIntent != null) {
            StoreUpdateTrace.record(context, "notification", "install_intent_received",
                "User opened ready-update notification", extra = mapOf("appId" to installAppIdFromIntent))
            setInstallQueueActive(true)
            val uri = StoreUpdateNotifications.installUri(context, installAppIdFromIntent)
            StoreUpdateTrace.record(context, "notification", if (uri != null) "ready_apk_found" else "ready_apk_missing",
                "Lookup prepared APK for notification install action", extra = mapOf(
                    "appId" to installAppIdFromIntent, "uriScheme" to uri?.scheme,
                    "uriAuthority" to uri?.authority))
            if (uri != null) {
                installUri = null
                installPackageName = null
                readyInstallAppId = null
                updatePhase = "kuruluyor"
                activeUpdateAppId = installAppIdFromIntent
                installingAppId = installAppIdFromIntent
                manualQueuePrefs.edit()
                    .putString(MANUAL_INSTALLING_APP_ID, installAppIdFromIntent)
                    .putLong(MANUAL_INSTALL_STARTED_AT, System.currentTimeMillis())
                    .apply()
                try {
                    val stagedUri = withContext(Dispatchers.IO) {
                        try {
                            createInstallableApkUri(context, uri)
                        } catch (staleDownloadUri: Exception) {
                            val versionCode = StoreUpdateNotifications.readyVersionCode(context, installAppIdFromIntent)
                                ?: apps.firstOrNull { it.id == installAppIdFromIntent }?.versionCode?.toLong()
                                ?: throw staleDownloadUri
                            val downloadedFile = storeDownloadFile(context, installAppIdFromIntent, versionCode)
                            if (!downloadedFile.isFile || downloadedFile.length() <= 0L) throw staleDownloadUri
                            createInstallableApkUri(context, downloadedFile)
                        }
                    }
                    installUri = stagedUri
                    installPackageName = StoreUpdateNotifications.installPackageName(context, installAppIdFromIntent)
                    readyInstallAppId = installAppIdFromIntent
                } catch (error: Exception) {
                    StoreUpdateTrace.exception(context, "notification_install_prepare_exception", error,
                        mapOf("appId" to installAppIdFromIntent, "sourceUriScheme" to uri.scheme,
                            "sourceUriAuthority" to uri.authority))
                    installError = error.message ?: "APK kurulum için hazırlanamadı."
                    installingAppId = null
                    manualQueuePrefs.edit().remove(MANUAL_INSTALLING_APP_ID).remove(MANUAL_INSTALL_STARTED_AT).apply()
                    updatePhase = null
                    activeUpdateAppId = null
                    setInstallQueueActive(false)
                    finishInstallQueueIfIdle()
                }
                StoreUpdateTrace.record(context, "file_stage", if (installUri != null) "notification_stage_ready" else "notification_stage_missing",
                    "Notification APK preparation completed", extra = mapOf(
                        "appId" to installAppIdFromIntent, "packageName" to installPackageName,
                        "uriScheme" to installUri?.scheme, "uriAuthority" to installUri?.authority))
                if (installUri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    !context.packageManager.canRequestPackageInstalls()
                ) {
                    updatePhase = "izin"
                    installPermissionLauncher.launch(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    )
                } else {
                    installUri?.let { stagedUri ->
                        val packageName = installPackageName
                        val error = if (packageName != null) {
                            launchStoreInstallOrUpdate(context, stagedUri, packageName)
                        } else {
                            launchApkInstaller(context, stagedUri)
                        }
                        if (error != null) {
                            installError = error
                            installingAppId = null
                            manualQueuePrefs.edit().remove(MANUAL_INSTALLING_APP_ID).remove(MANUAL_INSTALL_STARTED_AT).apply()
                            updatePhase = null
                            activeUpdateAppId = null
                            setInstallQueueActive(false)
                        } else {
                            // Keep the validated APK until successful installation is confirmed.
                            readyInstallAppId = installAppIdFromIntent
                        }
                    }
                }
            }
        }
    }

    LaunchedEffect(downloadId, downloadingApp?.id) {
        val id = downloadId ?: return@LaunchedEffect
        val activeApp = downloadingApp ?: return@LaunchedEffect
        var lastLoggedMilestone = -1
        var lastDownloadStatus: Int? = null
        var lastDownloadReason: Int? = null
        StoreUpdateTrace.record(context, "download_monitor", "started", "Download progress monitor attached",
            extra = mapOf("downloadId" to id, "appId" to activeApp.id))
        while (true) {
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
                        Triple(status, if (total > 0) (current * 100 / total).toInt().coerceIn(0, 100) else 0, reason)
                    }
                }
            } catch (error: Exception) {
                StoreUpdateTrace.exception(context, "download_query_exception", error,
                    mapOf("downloadId" to id, "appId" to activeApp.id))
                null
            }
            if (snapshot == null) {
                StoreUpdateTrace.record(context, "download_monitor", "query_empty",
                    "DownloadManager returned no row for active download",
                    extra = mapOf("downloadId" to id, "appId" to activeApp.id))
                installError = "İndirme durumu okunamadı."
                downloadId = null
                downloadingApp = null
                activeDownloadAppId = null
                manualQueuePrefs.edit()
                    .remove(MANUAL_ACTIVE_DOWNLOAD_ID)
                    .remove(MANUAL_ACTIVE_APP_ID)
                    .apply()
                validatingAppId = null
                activeUpdateAppId = null
                startNextQueuedDownload()
                finishInstallQueueIfIdle()
                break
            }
            downloadPercent = snapshot.second
            if (lastDownloadStatus != snapshot.first || lastDownloadReason != snapshot.third) {
                StoreUpdateTrace.record(context, "download_status", "changed",
                    "DownloadManager status or reason changed", code = snapshot.third,
                    extra = mapOf("downloadId" to id, "appId" to activeApp.id,
                        "previousStatus" to lastDownloadStatus, "status" to snapshot.first,
                        "previousReason" to lastDownloadReason, "reason" to snapshot.third,
                        "percent" to snapshot.second))
                lastDownloadStatus = snapshot.first
                lastDownloadReason = snapshot.third
            }
            val milestone = (snapshot.second / 10) * 10
            if (milestone >= 0 && milestone > lastLoggedMilestone) {
                lastLoggedMilestone = milestone
                StoreUpdateTrace.record(context, "download_progress", "progress",
                    "Download reached $milestone percent", extra = mapOf(
                        "downloadId" to id, "appId" to activeApp.id,
                        "percent" to snapshot.second, "status" to snapshot.first
                    ))
            }
            when (snapshot.first) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    val app = activeApp
                    val finishedId = id
                    downloadId = null
                    downloadingApp = null
                    manualQueuePrefs.edit()
                        .remove(MANUAL_ACTIVE_DOWNLOAD_ID)
                        .remove(MANUAL_ACTIVE_APP_ID)
                        .apply()
                    activeDownloadAppId = null
                    StoreUpdateTrace.record(context, "download", "completed",
                        "DownloadManager reported STATUS_SUCCESSFUL", extra = mapOf(
                            "downloadId" to finishedId, "appId" to app.id,
                            "percent" to snapshot.second, "reason" to snapshot.third
                        ))
                    scope.launch {
                        val sourceFile = storeDownloadFile(context, app.id, app.versionCode.toLong())
                        StoreUpdateTrace.record(context, "download_file", if (sourceFile.isFile && sourceFile.length() > 0L) "found" else "missing",
                            "Checking app-specific download destination", extra = mapOf(
                                "appId" to app.id, "fileName" to sourceFile.name,
                                "exists" to sourceFile.isFile, "sizeBytes" to sourceFile.length()
                            ))
                        if (!sourceFile.isFile || sourceFile.length() <= 0L) {
                            installError = "İndirilen APK dosyası bulunamadı: ${sourceFile.name}"
                            StoreUpdateTrace.event(context, "download", "error", "Downloaded file URI missing")
                            StoreUpdateTrace.endSession(context, "error", "missing uri")
                            validatingAppId = null
                            activeUpdateAppId = null
                            startNextQueuedDownload()
                            finishInstallQueueIfIdle()
                            return@launch
                        }
                        StoreUpdateTrace.event(
                            context, "download", "ok", "Download finished",
                            extra = mapOf("downloadId" to finishedId)
                        )
                        validatingAppId = app.id
                        activeUpdateAppId = app.id
                        installPackageName = app.packageName
                        val stageStarted = System.currentTimeMillis()
                        StoreUpdateTrace.event(context, "validate", "start", "Stage + identity + sha256",
                            extra = mapOf("appId" to app.id, "packageName" to app.packageName,
                                "versionCode" to app.versionCode, "apkSizeBytes" to sourceFile.length(),
                                "sha256Expected" to !app.release?.sha256.isNullOrBlank()))
                        val staged = try {
                            withContext(Dispatchers.IO) {
                                val stagedUri = createInstallableApkUri(context, sourceFile)
                                val validation = validateDownloadedApk(context, stagedUri, app)
                                if (validation != null) null to validation else stagedUri to null
                            }
                        } catch (error: Exception) {
                            null to (error.message ?: "Paket hazırlanamadı.")
                        }
                        val validateMs = System.currentTimeMillis() - stageStarted
                        val stagedUri = staged.first
                        val validationError = staged.second
                        if (validationError != null || stagedUri == null) {
                            installError = validationError ?: "Paket doğrulanamadı."
                            StoreUpdateTrace.event(
                                context, "validate", "error", validationError ?: "unknown",
                                extra = mapOf("durationMs" to validateMs, "appId" to app.id,
                                    "packageName" to app.packageName, "versionCode" to app.versionCode,
                                    "apkSizeBytes" to sourceFile.length())
                            )
                            validatingAppId = null
                            activeUpdateAppId = null
                            StoreUpdateTrace.endSession(context, "error", validationError ?: "validate failed")
                            startNextQueuedDownload()
                            finishInstallQueueIfIdle()
                        } else {
                            StoreUpdateTrace.event(
                                context, "validate", "ok", "Package identity, version and checksum checks passed",
                                extra = mapOf("durationMs" to validateMs, "appId" to app.id,
                                    "packageName" to app.packageName, "versionCode" to app.versionCode,
                                    "apkSizeBytes" to sourceFile.length(), "stagedUriScheme" to stagedUri?.scheme,
                                    "stagedUriAuthority" to stagedUri?.authority)
                            )
                            StoreUpdateNotifications.saveReady(context, app, stagedUri)
                            readyOrder = (readyOrder + app.id).distinct()
                            StoreUpdateTrace.event(context, "ready_apk", "ok", "Validated APK is ready for user-approved installation")
                            StoreUpdateTrace.endSession(context, "ready", "APK prepared; next queued download will start")
                            validatingAppId = null
                            activeUpdateAppId = null
                            startNextQueuedDownload()
                            launchNextQueuedInstallIfForeground()
                        }
                    }
                    break
                }
                DownloadManager.STATUS_FAILED -> {
                    installError = describeStoreDownloadFailure(activeApp.name, snapshot.third)
                    StoreUpdateTrace.event(context, "download", "error", "DownloadManager STATUS_FAILED",
                        code = snapshot.third, extra = mapOf("downloadId" to id,
                            "appId" to activeApp.id, "status" to snapshot.first,
                            "reasonCode" to snapshot.third, "percent" to snapshot.second))
                    StoreUpdateTrace.endSession(context, "error", "download failed")
                    downloadId = null
                    downloadingApp = null
                    activeDownloadAppId = null
                    manualQueuePrefs.edit()
                        .remove(MANUAL_ACTIVE_DOWNLOAD_ID)
                        .remove(MANUAL_ACTIVE_APP_ID)
                        .apply()
                    validatingAppId = null
                    activeUpdateAppId = null
                    startNextQueuedDownload()
                    finishInstallQueueIfIdle()
                    break
                }
                else -> delay(450)
            }
        }
    }

    var selectedFilter by remember { mutableStateOf(StoreFilter.ALL) }
    val appStates = remember(apps, catalogRevision, statusRefreshKey) {
        apps.associate { app ->
            val installedCode = getInstalledVersionCode(context, app.packageName)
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
    val activeDownloadAppName = remember(activeDownloadAppId, downloadId, apps) {
        if (downloadId != null && activeDownloadAppId != null) {
            apps.firstOrNull { it.id == activeDownloadAppId }?.name
        } else null
    }
    val readyCount = remember(apps, readyOrder, catalogRevision) {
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
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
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
            installError?.let { StoreNoticeBanner(message = it, isError = true, onDismiss = { installError = null }) }

            if (apps.isNotEmpty()) {
                StoreStatusHeroCard(
                    activeAppName = activeDownloadAppName,
                    downloadPercent = downloadPercent,
                    queuedCount = updateQueueIds.size,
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
                    StorePolishedAppCard(
                        app = app,
                        context = context,
                        packageState = pkgState,
                        busy = false,
                        isUpdating = activeDownloadAppId == app.id && downloadId != null,
                        isValidating = validatingAppId == app.id,
                        isQueued = updateQueueIds.contains(app.id),
                        queuePosition = updateQueueIds.indexOf(app.id) + 1,
                        isReady = app.release?.let {
                            StoreUpdateNotifications.hasReadyVersion(context, app.id, it.versionCode.toLong())
                        } ?: false,
                        isInstalling = installingAppId == app.id,
                        isFirstReady = readyOrder.firstOrNull() == app.id || readyOrder.isEmpty(),
                        downloadPercent = if (activeDownloadAppId == app.id) downloadPercent else 0,
                        onOpenDetails = {
                            StoreUpdateTrace.record(context, "app_card", "details_opened", "User opened app details",
                                extra = mapOf("appId" to app.id, "packageName" to app.packageName))
                            selectedApp = app
                        },
                        onInstall = {
                            installError = null
                            val releaseCode = app.release?.versionCode?.toLong()
                            val readyUri = if (releaseCode != null &&
                                StoreUpdateNotifications.hasReadyVersion(context, app.id, releaseCode)
                            ) StoreUpdateNotifications.installUri(context, app.id) else null
                            StoreUpdateTrace.record(context, "update_button", "tapped", "User tapped install/update button",
                                extra = mapOf("appId" to app.id, "appName" to app.name,
                                    "packageName" to app.packageName, "versionName" to app.versionName,
                                    "versionCode" to app.versionCode, "alreadyReady" to (readyUri != null),
                                    "activeDownloadAppId" to activeDownloadAppId,
                                    "downloadQueue" to updateQueueIds.joinToString(","),
                                    "readyQueue" to readyOrder.joinToString(","),
                                    "installingAppId" to installingAppId))
                            when {
                                readyUri != null -> {
                                    StoreUpdateTrace.record(context, "install_queue", "ready_item_requested",
                                        "User requested install of an already prepared APK",
                                        extra = mapOf("appId" to app.id, "uriScheme" to readyUri.scheme,
                                            "uriAuthority" to readyUri.authority, "alreadyInstalling" to installingAppId))
                                    setInstallQueueActive(true)
                                    readyOrder = (readyOrder + app.id).distinct()
                                    StoreUpdateTrace.record(context, "install_queue", "ready_item_enqueued",
                                        "Prepared APK inserted into FIFO install queue",
                                        extra = mapOf("appId" to app.id, "readyOrder" to readyOrder.joinToString(",")))
                                    if (installingAppId != null || readyOrder.firstOrNull() != app.id) {
                                        Toast.makeText(context, "Güncellemeler sırayla kurulacak.", Toast.LENGTH_SHORT).show()
                                    } else {
                                        launchNextQueuedInstallIfForeground()
                                    }
                                }
                                activeDownloadAppId == app.id || updateQueueIds.contains(app.id) -> {
                                    StoreUpdateTrace.record(context, "download_queue", "duplicate_tap_ignored",
                                        "App is already downloading or waiting in queue",
                                        extra = mapOf("appId" to app.id, "activeDownloadAppId" to activeDownloadAppId,
                                            "queuePosition" to updateQueueIds.indexOf(app.id) + 1))
                                }
                                else -> {
                                    setInstallQueueActive(true)
                                    updateQueueIds = updateQueueIds + app.id
                                    writeManualQueueIds(context, updateQueueIds)
                                    StoreUpdateTrace.record(context, "download_queue", "item_enqueued",
                                        "App added to FIFO download queue",
                                        extra = mapOf("appId" to app.id, "queuePosition" to updateQueueIds.indexOf(app.id) + 1,
                                            "queuedAppIds" to updateQueueIds.joinToString(","), "queueCount" to updateQueueIds.size))
                                    launchNextQueuedInstallIfForeground()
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
                    StoreUpdateTrace.record(context, "diagnostics", "share_started", "System diagnostic JSON share sheet opened",
                        extra = mapOf("timelineCount" to StoreUpdateTrace.timelineCount(context)))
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
                    StoreUpdateTrace.record(context, "diagnostics", "copied", "System diagnostics JSON copied to clipboard",
                        extra = mapOf("characters" to json.length, "timelineCount" to StoreUpdateTrace.timelineCount(context)))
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

@Suppress("DEPRECATION")
private fun getInstalledVersionCode(context: Context, packageName: String): Long? = try {
    val info = if (Build.VERSION.SDK_INT >= 33) {
        context.packageManager.getPackageInfo(packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0))
    } else {
        context.packageManager.getPackageInfo(packageName, 0)
    }
    if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
} catch (_: android.content.pm.PackageManager.NameNotFoundException) {
    null
}

private fun validateDownloadedApk(context: Context, uri: Uri, app: StoreAppListing): String? {
    val startedAt = System.currentTimeMillis()
    val expectedVersion = app.release?.versionCode?.toLong()
    if (expectedVersion == null) {
        StoreUpdateTrace.record(context, "apk_validation", "missing_expected_version",
            "Catalog does not contain an expected APK version", extra = mapOf("appId" to app.id))
        return "Katalogda beklenen APK sürümü bulunamadı."
    }
    StoreUpdateTrace.record(context, "apk_validation", "identity_started",
        "Validating APK package, version and signing certificate", extra = mapOf(
            "appId" to app.id, "packageName" to app.packageName, "expectedVersionCode" to expectedVersion,
            "uriScheme" to uri.scheme, "uriAuthority" to uri.authority))
    val identityError = validateApkIdentity(context, uri, app.packageName, expectedVersion)
    if (identityError != null) {
        StoreUpdateTrace.record(context, "apk_validation", "identity_failed", identityError,
            extra = mapOf("appId" to app.id, "packageName" to app.packageName,
                "expectedVersionCode" to expectedVersion,
                "durationMs" to (System.currentTimeMillis() - startedAt)))
        return identityError
    }
    StoreUpdateTrace.record(context, "apk_validation", "identity_passed",
        "Package name, exact version and signing certificate checks passed",
        extra = mapOf("appId" to app.id, "packageName" to app.packageName,
            "expectedVersionCode" to expectedVersion,
            "durationMs" to (System.currentTimeMillis() - startedAt)))
    val expected = app.release?.sha256
    if (expected.isNullOrBlank()) {
        StoreUpdateTrace.record(context, "apk_validation", "sha256_skipped",
            "Catalog does not provide SHA-256; package identity checks passed",
            extra = mapOf("appId" to app.id,
                "durationMs" to (System.currentTimeMillis() - startedAt)))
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
            StoreUpdateTrace.record(context, "apk_validation", "sha256_passed",
                "APK SHA-256 matches catalog", extra = mapOf("appId" to app.id,
                    "expectedSha256" to expected, "actualSha256" to actual,
                    "durationMs" to (System.currentTimeMillis() - startedAt)))
            null
        } else {
            StoreUpdateTrace.record(context, "apk_validation", "sha256_failed",
                "APK SHA-256 does not match catalog", extra = mapOf("appId" to app.id,
                    "expectedSha256" to expected, "actualSha256" to actual,
                    "durationMs" to (System.currentTimeMillis() - startedAt)))
            "APK SHA-256 doğrulaması başarısız. Kurulum iptal edildi."
        }
    } catch (error: Exception) {
        StoreUpdateTrace.exception(context, "apk_sha256_exception", error,
            mapOf("appId" to app.id, "durationMs" to (System.currentTimeMillis() - startedAt)))
        "APK doğrulanamadı: ${error.message ?: "bilinmeyen hata"}"
    }
}

internal fun launchApkInstaller(context: Context, uri: Uri): String? {
    val installIntent = createApkInstallIntent(uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val canRequestInstalls = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
        context.packageManager.canRequestPackageInstalls()
    val resolvedActivities = try {
        context.packageManager.queryIntentActivities(installIntent, 0).map {
            it.activityInfo?.packageName.orEmpty() + "/" + it.activityInfo?.name.orEmpty()
        }
    } catch (error: Exception) {
        StoreUpdateTrace.exception(context, "installer_resolve_exception", error,
            mapOf("uriScheme" to uri.scheme, "uriAuthority" to uri.authority))
        emptyList()
    }
    StoreUpdateTrace.record(context, "installer_intent", "prepared", "Prepared Android package install intent",
        extra = mapOf("action" to installIntent.action, "mimeType" to "application/vnd.android.package-archive",
            "uriScheme" to uri.scheme, "uriAuthority" to uri.authority,
            "grantReadPermission" to true, "canRequestPackageInstalls" to canRequestInstalls,
            "resolvedActivityCount" to resolvedActivities.size,
            "resolvedActivities" to resolvedActivities.joinToString(",").take(1200),
            "intentFlags" to installIntent.flags))
    return try {
        try {
            StoreUpdateTrace.record(context, "installer_ui", "start_activity_called",
                "Starting ACTION_INSTALL_PACKAGE", extra = mapOf(
                    "uriScheme" to uri.scheme, "uriAuthority" to uri.authority,
                    "resolvedActivityCount" to resolvedActivities.size))
            context.startActivity(installIntent)
            StoreUpdateTrace.record(context, "installer_ui", "activity_started",
                "Android accepted ACTION_INSTALL_PACKAGE startActivity request",
                extra = mapOf("uriAuthority" to uri.authority))
        } catch (notFound: android.content.ActivityNotFoundException) {
            StoreUpdateTrace.exception(context, "installer_action_not_found", notFound,
                mapOf("uriScheme" to uri.scheme, "uriAuthority" to uri.authority))
            val fallback = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                clipData = android.content.ClipData.newUri(context.contentResolver, "APK", uri)
            }
            StoreUpdateTrace.record(context, "installer_ui", "fallback_start",
                "Trying ACTION_VIEW package installer fallback",
                extra = mapOf("action" to fallback.action, "flags" to fallback.flags))
            context.startActivity(fallback)
            StoreUpdateTrace.record(context, "installer_ui", "fallback_started",
                "Android accepted ACTION_VIEW installer fallback")
        }
        null
    } catch (error: Exception) {
        StoreUpdateTrace.exception(context, "installer_start_exception", error,
            mapOf("uriScheme" to uri.scheme, "uriAuthority" to uri.authority,
                "canRequestPackageInstalls" to canRequestInstalls,
                "resolvedActivityCount" to resolvedActivities.size))
        StoreUpdateTrace.record(context, "installer_ui", "start_failed",
            error.message ?: error.javaClass.simpleName)
        "Kurulum ekranı açılamadı (${error.javaClass.simpleName}): ${error.message ?: "neden belirtilmedi"}. My App Store için 'Bilinmeyen uygulamaları yükle' iznini kontrol et."
    }
}
