package com.dincer552.hattrickssh

import android.app.DownloadManager
import android.graphics.Bitmap
import android.graphics.Canvas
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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import androidx.work.WorkManager

private val StoreBackground = Color(0xFF080D12)
private val StorePanel = Color(0xFF121B24)
private val StoreGreen = Color(0xFF38D98A)
private val StoreMuted = Color(0xFF91A1B2)

@Composable
private fun StoreRealAppIcon(
    packageName: String,
    fallbackEmoji: String,
    size: androidx.compose.ui.unit.Dp,
    fontSize: androidx.compose.ui.unit.TextUnit
) {
    val context = LocalContext.current
    val iconBitmap = remember(packageName) {
        try {
            val drawable = context.packageManager.getApplicationIcon(packageName)
            val width = drawable.intrinsicWidth.takeIf { it > 0 }?.coerceAtMost(192) ?: 96
            val height = drawable.intrinsicHeight.takeIf { it > 0 }?.coerceAtMost(192) ?: 96
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            drawable.setBounds(0, 0, width, height)
            drawable.draw(canvas)
            bitmap.asImageBitmap()
        } catch (_: Exception) {
            null
        }
    }
    if (iconBitmap != null) {
        Image(
            bitmap = iconBitmap,
            contentDescription = "$packageName uygulama simgesi",
            modifier = Modifier.size(size)
        )
    } else if (fallbackEmoji == "zeroclaw-mark") {
        Image(
            painter = androidx.compose.ui.res.painterResource(R.drawable.ic_zeroclaw_mark),
            contentDescription = "$packageName uygulama simgesi",
            modifier = Modifier.size(size)
        )
    } else if (fallbackEmoji == "teamtophone-mark") {
        Image(
            painter = androidx.compose.ui.res.painterResource(R.drawable.ic_teamtophone_mark),
            contentDescription = "$packageName uygulama simgesi",
            modifier = Modifier.size(size)
        )
    } else {
        Text(fallbackEmoji, fontSize = fontSize)
    }
}

private const val MANUAL_QUEUE_PREFS = "store_manual_update_queue"
private const val MANUAL_QUEUE_IDS = "queue_ids"
private const val MANUAL_ACTIVE_DOWNLOAD_ID = "active_download_id"
private const val MANUAL_ACTIVE_APP_ID = "active_app_id"
private const val MANUAL_INSTALLING_APP_ID = "installing_app_id"
private const val MANUAL_INSTALL_STARTED_AT = "install_started_at"
private const val MANUAL_INSTALL_QUEUE_ACTIVE = "install_queue_active"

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
        window.statusBarColor = android.graphics.Color.rgb(8, 13, 18)
        window.navigationBarColor = android.graphics.Color.BLACK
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
            MaterialTheme(colorScheme = darkColorScheme(
                primary = StoreGreen,
                background = StoreBackground,
                surface = StorePanel,
                onSurface = Color.White
            )) {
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
                    installError = "Güncelleme indirilemedi. İnternet bağlantısını kontrol edin."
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

    Surface(Modifier.fillMaxSize(), color = StoreBackground) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val refreshTransition = rememberInfiniteTransition(label = "catalog-refresh")
            val refreshRotation by refreshTransition.animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(animation = tween(850, easing = LinearEasing)),
                label = "refresh-rotation"
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("MY APP STORE", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                OutlinedButton(
                    onClick = {
                        StoreUpdateTrace.record(context, "diagnostics", "log_button_tapped", "User opened system diagnostics")
                        showTraceLog = true
                    },
                    modifier = Modifier.size(46.dp, 48.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                    shape = RoundedCornerShape(24.dp)
                ) { Text("LOG", fontSize = 10.sp, fontWeight = FontWeight.Bold) }
                OutlinedButton(
                    onClick = {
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
                    modifier = Modifier.size(46.dp, 48.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                    shape = RoundedCornerShape(24.dp)
                ) { Text("VM", fontSize = 10.sp, fontWeight = FontWeight.Bold) }
                OutlinedButton(
                    onClick = { showSettingsMenu = true },
                    modifier = Modifier.size(52.dp, 48.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                    shape = RoundedCornerShape(24.dp)
                ) {
                    Text("⚙", fontSize = 23.sp)
                }
                OutlinedButton(
                    onClick = {
                        StoreUpdateTrace.record(context, "catalog", "manual_refresh_tapped", "User tapped refresh button")
                        refreshCatalog()
                    },
                    enabled = !loading,
                    modifier = Modifier.size(52.dp, 48.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                    shape = RoundedCornerShape(24.dp)
                ) {
                    Text(
                        "↻",
                        fontSize = 30.sp,
                        modifier = Modifier.graphicsLayer { rotationZ = if (loading) refreshRotation else 0f }
                    )
                }
            }
            if (loading && apps.isEmpty()) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("Uygulamalar kontrol ediliyor…", color = StoreMuted, fontSize = 12.sp)
            }
            loadError?.let { Text(it, color = Color(0xFFFF8A80), fontSize = 12.sp) }
            installError?.let { Text(it, color = Color(0xFFFF8A80), fontSize = 12.sp) }
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(apps, key = { it.id }) { app ->
                    StoreAppCard(
                        app = app,
                        context = context,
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
                        refreshKey = "$catalogRevision:$statusRefreshKey",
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
        AlertDialog(
            onDismissRequest = { showSettingsMenu = false },
            title = { Text("Ayarlar", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { showSettingsMenu = false; showSignerSettings = true },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("İMZALAMA") }
                    OutlinedButton(
                        onClick = {
                            showSettingsMenu = false
                            StoreUpdateTrace.record(context, "diagnostics", "log_opened_from_settings", "System diagnostics opened from settings")
                            showTraceLog = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("SİSTEM LOGLARI") }
                }
            },
            confirmButton = { TextButton(onClick = { showSettingsMenu = false }) { Text("KAPAT") } },
            containerColor = StorePanel,
            titleContentColor = Color.White,
            textContentColor = Color.White
        )
    }
    if (selectedApp != null) StoreAppDetailsDialog(app = selectedApp!!, onDismiss = { selectedApp = null })
    if (showSignerSettings) SignerSetupDialog(onDismiss = { showSignerSettings = false })
    if (showTraceLog) {
        UpdateTraceDialog(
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

@Composable
private fun StoreAppCard(
    app: StoreAppListing,
    context: Context,
    busy: Boolean,
    isUpdating: Boolean = false,
    isValidating: Boolean = false,
    isQueued: Boolean = false,
    queuePosition: Int = 0,
    isReady: Boolean = false,
    isInstalling: Boolean = false,
    isFirstReady: Boolean = true,
    downloadPercent: Int = 0,
    refreshKey: String,
    onOpenDetails: () -> Unit,
    onInstall: () -> Unit
) {
    val installedCode = remember(app.packageName, refreshKey) { getInstalledVersionCode(context, app.packageName) }
    val release = app.release
    val packageState = resolveStorePackageState(installedCode, release?.versionCode?.toLong())
    val status = when {
        isInstalling -> "Kurulum onayı bekleniyor"
        isValidating -> "Paket kontrol ediliyor…"
        isUpdating -> "İndiriliyor • $downloadPercent%"
        isQueued -> "Sırada • $queuePosition"
        isReady -> "Kurulmaya hazır"
        else -> when (packageState) {
            StorePackageState.NOT_INSTALLED -> if (release == null) "Kurulu değil • Release bekleniyor" else "Yüklenmedi"
            StorePackageState.INSTALLED -> "Kurulu • Sürüm bilgisi yok"
            StorePackageState.UPDATE_AVAILABLE -> "Güncelleme mevcut"
            StorePackageState.UP_TO_DATE -> "Yüklü • Güncel"
        }
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = StorePanel),
        shape = RoundedCornerShape(13.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenDetails)) {
                StoreRealAppIcon(
                    packageName = app.packageName,
                    fallbackEmoji = app.icon,
                    size = 34.dp,
                    fontSize = 25.sp
                )
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(app.name, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text(app.description, color = StoreMuted, fontSize = 11.sp)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(release?.versionName ?: "Sürüm bekleniyor", color = StoreMuted, fontSize = 10.sp)
                Text(
                    status,
                    color = if (isUpdating || isValidating || isReady || isInstalling || isQueued ||
                        packageState == StorePackageState.UPDATE_AVAILABLE || packageState == StorePackageState.UP_TO_DATE
                    ) StoreGreen else StoreMuted,
                    fontSize = 10.sp
                )
            }
            if (release != null) {
                val canStartUpdate = packageState == StorePackageState.NOT_INSTALLED ||
                    packageState == StorePackageState.UPDATE_AVAILABLE
                // The install FIFO must not block downloading another app.
                // Only a prepared APK waits for its turn to open Android's installer.
                val buttonEnabled = !busy && !isUpdating && !isValidating && !isQueued && !isInstalling &&
                    if (isReady) isFirstReady else canStartUpdate
                val buttonShouldBeGreen = isReady && isFirstReady || !isReady && canStartUpdate
                val buttonLabel = when {
                    isInstalling -> "KURULUM BEKLENİYOR…"
                    isValidating -> "PAKET KONTROL EDİLİYOR…"
                    isUpdating -> "İNDİRİLİYOR • $downloadPercent%"
                    isQueued -> "SIRADA • $queuePosition"
                    isReady -> "KUR • ${release.versionName}"
                    packageState == StorePackageState.NOT_INSTALLED -> "YÜKLE"
                    packageState == StorePackageState.INSTALLED -> "KURULU"
                    packageState == StorePackageState.UPDATE_AVAILABLE -> "GÜNCELLE • ${release.versionName}"
                    else -> "ZATEN GÜNCEL"
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (buttonShouldBeGreen && buttonEnabled) StoreGreen else Color(0xFF2E3943))
                        .clickable(enabled = buttonEnabled, onClick = onInstall),
                    contentAlignment = Alignment.Center
                ) {
                    if (isUpdating) {
                        Box(
                            Modifier
                                .align(Alignment.CenterStart)
                                .fillMaxHeight()
                                .fillMaxWidth((downloadPercent.coerceIn(0, 100) / 100f))
                                .background(StoreGreen)
                        )
                    }
                    Text(
                        buttonLabel,
                        color = if (isUpdating || buttonShouldBeGreen && buttonEnabled) Color(0xFF07130D) else Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Text("Paket: ${app.packageName}", color = Color(0xFF718293), fontSize = 9.sp)
        }
    }
}

@Composable
private fun StoreAppDetailsDialog(app: StoreAppListing, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var buildStatus by remember(app.repository) { mutableStateOf<GithubBuildStatus?>(null) }
    var buildLoading by remember(app.repository) { mutableStateOf(true) }
    var buildError by remember(app.repository) { mutableStateOf<String?>(null) }
    var releaseHistory by remember(app.repository) { mutableStateOf<List<StoreReleaseHistory>>(emptyList()) }
    var releaseHistoryLoading by remember(app.repository) { mutableStateOf(true) }
    var refreshStatus by remember(app.repository) { mutableIntStateOf(0) }

    LaunchedEffect(app.repository, refreshStatus) {
        buildLoading = true
        buildError = null
        try {
            do {
                buildStatus = GithubBuildStatusClient.fetchLatest(app.repository)
                if (buildStatus?.isActive == true) delay(12_000)
            } while (buildStatus?.isActive == true)
        } catch (error: Exception) {
            buildError = error.message ?: "GitHub Actions build bilgisi alınamadı."
        } finally {
            buildLoading = false
        }
    }

    LaunchedEffect(app.repository, refreshStatus) {
        releaseHistoryLoading = true
        try {
            releaseHistory = StoreCatalogManager.loadReleaseHistory(app.repository)
        } catch (_: Exception) {
            releaseHistory = emptyList()
        } finally {
            releaseHistoryLoading = false
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StoreRealAppIcon(
                    packageName = app.packageName,
                    fallbackEmoji = app.icon,
                    size = 40.dp,
                    fontSize = 27.sp
                )
                Text(app.name, modifier = Modifier.padding(start = 10.dp), fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                Text(app.description, color = StoreMuted, fontSize = 12.sp)

                Text("UYGULAMA BİLGİLERİ", color = StoreGreen, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                Text("Paket adı: ${app.packageName}", fontSize = 10.sp)
                Text("GitHub deposu: ${app.repository}", fontSize = 10.sp)
                Text("Katalog sürümü: ${app.release?.versionName?.let { "v$it" } ?: "Bilinmiyor"}", fontSize = 10.sp)

                Spacer(Modifier.height(3.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("GITHUB ACTIONS • MAIN", color = StoreGreen, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    TextButton(onClick = { refreshStatus++ }, enabled = !buildLoading && !releaseHistoryLoading) {
                        Text("YENİLE", fontSize = 10.sp)
                    }
                }

                if (buildLoading && buildStatus == null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("Aktif build durumu kontrol ediliyor…", color = StoreMuted, fontSize = 10.sp)
                }
                buildError?.let { Text(it, color = Color(0xFFFF8A80), fontSize = 10.sp) }
                buildStatus?.let { build ->
                    val statusColor = when {
                        build.isActive -> Color(0xFFFFC857)
                        build.conclusion == "success" -> StoreGreen
                        build.conclusion == "failure" || build.conclusion == "cancelled" -> Color(0xFFFF8A80)
                        else -> StoreMuted
                    }
                    Text(build.statusLabel, color = statusColor, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Text(build.workflowName, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                    Text("Build #${build.id} • ${build.branch} • ${build.event}", color = StoreMuted, fontSize = 9.sp)
                    if (build.displayTitle.isNotBlank()) {
                        Text(build.displayTitle, color = StoreMuted, fontSize = 10.sp)
                    }
                    Text("Başlangıç: ${build.createdAt.replace("T", " ").removeSuffix("Z")} UTC", color = StoreMuted, fontSize = 9.sp)
                    if (build.updatedAt != build.createdAt) {
                        Text("Son güncelleme: ${build.updatedAt.replace("T", " ").removeSuffix("Z")} UTC", color = StoreMuted, fontSize = 9.sp)
                    }
                    build.jobs.filter { it.failedSteps.isNotEmpty() }.forEach { job ->
                        Text("Hatalı görev: ${job.name}", color = Color(0xFFFF8A80), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                        job.failedSteps.forEach { step ->
                            Text("• $step", color = Color(0xFFFF8A80), fontSize = 9.sp)
                        }
                    }
                    if (build.htmlUrl.startsWith("https://github.com/")) {
                        TextButton(onClick = {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(build.htmlUrl)))
                        }) {
                            Text("BUILD AYRINTILARINI GITHUB'DA AÇ", fontSize = 9.sp)
                        }
                    }
                    if (build.isActive) {
                        Text("Build devam ederken durum otomatik yenilenir.", color = StoreMuted, fontSize = 9.sp)
                    }
                }
                if (!buildLoading && buildStatus == null && buildError == null) {
                    Text("main dalında henüz GitHub Actions build kaydı yok.", color = StoreMuted, fontSize = 10.sp)
                }

                Spacer(Modifier.height(3.dp))
                Text("GITHUB RELEASE", color = StoreGreen, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                if (app.release != null) {
                    val releaseVersion = app.release.versionName.let { if (it.startsWith("v")) it else "v$it" }
                    Text("Yayınlanan sürüm: $releaseVersion", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Text("Sürüm kodu: ${app.release.versionCode}", color = StoreMuted, fontSize = 9.sp)
                    TextButton(onClick = {
                        context.startActivity(
                            Intent(
                                Intent.ACTION_VIEW,
                                Uri.parse("https://github.com/${app.repository}/releases/tag/$releaseVersion")
                            )
                        )
                    }) {
                        Text("SON RELEASE'İ GITHUB'DA AÇ", fontSize = 9.sp)
                    }
                } else {
                    Text("Katalogda yayınlanmış APK release bilgisi bulunamadı.", color = StoreMuted, fontSize = 10.sp)
                }

                Text("Son sürümler", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 10.sp)
                if (releaseHistoryLoading) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else if (releaseHistory.isEmpty()) {
                    Text("Release geçmişi alınamadı veya bu depoda yayın bulunmuyor.", color = StoreMuted, fontSize = 9.sp)
                } else {
                    releaseHistory.take(5).forEach { release ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "v${release.versionName} • ${release.publishedAt.ifBlank { "Tarih yok" }}",
                                color = Color.White,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (release.notes.isNotBlank()) {
                                Text(release.notes.take(220), color = StoreMuted, fontSize = 9.sp)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("KAPAT") } },
        containerColor = StorePanel,
        titleContentColor = Color.White,
        textContentColor = Color.White
    )
}

@Composable
private fun UpdateTraceDialog(
    json: String,
    onDismiss: () -> Unit,
    onShare: () -> Unit,
    onCopy: () -> Unit,
    onClear: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sistem logları • ${StoreUpdateTrace.timelineCount(LocalContext.current)} olay", fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(
                    "PAYLAŞ, tüm JSON tanılama dosyasını ek olarak gönderir. Zaman çizelgesi; kuyruk, indirme, doğrulama, izin, FileProvider, Android kurulum ekranı, bekleme süreleri, Activity yaşam döngüsü ve hataları içerir.",
                    color = StoreMuted,
                    fontSize = 11.sp
                )
                Spacer(Modifier.height(8.dp))
                Text(json.takeLast(16000), color = Color.White, fontSize = 9.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = onCopy) { Text("KOPYALA") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onShare) { Text("PAYLAŞ") }
                TextButton(onClick = onClear) { Text("TEMİZLE") }
                TextButton(onClick = onDismiss) { Text("KAPAT") }
            }
        },
        containerColor = StorePanel,
        titleContentColor = Color.White,
        textContentColor = Color.White
    )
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
