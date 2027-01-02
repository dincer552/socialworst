package com.dincer552.hattrickssh

import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure-Kotlin FIFO download & install queue coordinator.
 *
 * Key invariants:
 * - Download pipeline and install pipeline are tracked independently.
 * - One app failing validation, download, or install (or being cancelled by the user)
 *   NEVER deactivates the queue for other pending apps.
 * - Duplicate taps for an already queued/downloading/validating/installing app are ignored.
 * - The queue stays active while ANY work remains and only clears when truly idle.
 * - Full state serializes cleanly to JSON for Activity pause/resume, process death, and reboot.
 */
class StoreQueueCoordinator(initialSnapshot: StoreQueueSnapshot = StoreQueueSnapshot()) {

    var downloadQueue: List<String> = initialSnapshot.downloadQueue.distinct()
        private set

    var readyQueue: List<String> = initialSnapshot.readyQueue.distinct()
        private set

    var activeDownload: StoreActiveDownloadInfo? = initialSnapshot.activeDownload
        private set

    var validatingAppId: String? = initialSnapshot.validatingAppId
        private set

    var activeInstall: StoreActiveInstallInfo? = initialSnapshot.activeInstall
        private set

    var installQueueActive: Boolean = initialSnapshot.installQueueActive
        private set

    private val statusMap = initialSnapshot.perAppStatus.toMutableMap()
    private val errorMap = initialSnapshot.perAppErrors.toMutableMap()
    private val attemptMap = initialSnapshot.downloadAttempts.toMutableMap()
    private val refreshedUrls = initialSnapshot.urlRefreshedApps.toMutableSet()
    private val manualDownloadIds = initialSnapshot.knownManualDownloadIds.toMutableList()
    private val skippedReadyThisCycle = mutableSetOf<String>()

    fun snapshot(): StoreQueueSnapshot = StoreQueueSnapshot(
        downloadQueue = downloadQueue.toList(),
        readyQueue = readyQueue.toList(),
        activeDownload = activeDownload,
        validatingAppId = validatingAppId,
        activeInstall = activeInstall,
        installQueueActive = installQueueActive,
        perAppStatus = statusMap.toMap(),
        perAppErrors = errorMap.toMap(),
        downloadAttempts = attemptMap.toMap(),
        urlRefreshedApps = refreshedUrls.toSet(),
        knownManualDownloadIds = manualDownloadIds.toList()
    )

    fun statusOf(appId: String): StoreAppInstallStatus? = statusMap[appId]
    fun errorOf(appId: String): String? = errorMap[appId]
    fun attemptsOf(appId: String): Int = attemptMap[appId] ?: 0
    fun hasRefreshedUrl(appId: String): Boolean = appId in refreshedUrls
    fun isKnownManualDownload(downloadId: Long): Boolean = downloadId in manualDownloadIds

    fun recordManualDownloadId(downloadId: Long) {
        if (downloadId <= 0L) return
        manualDownloadIds.remove(downloadId)
        manualDownloadIds.add(downloadId)
        while (manualDownloadIds.size > MAX_TRACKED_MANUAL_DOWNLOAD_IDS) {
            manualDownloadIds.removeAt(0)
        }
    }

    /**
     * Enqueues an app for download. Returns false if the app is already active,
     * queued, validating, ready, or installing.
     */
    fun enqueueDownload(appId: String, hasReadyApk: Boolean = false): Boolean {
        if (appId.isBlank()) return false
        if (activeDownload?.appId == appId ||
            validatingAppId == appId ||
            activeInstall?.appId == appId ||
            downloadQueue.contains(appId)
        ) {
            return false
        }
        errorMap.remove(appId)
        skippedReadyThisCycle.remove(appId)
        installQueueActive = true

        if (hasReadyApk) {
            if (!readyQueue.contains(appId)) {
                readyQueue = readyQueue + appId
            }
            statusMap[appId] = StoreAppInstallStatus.READY_TO_INSTALL
            return true
        }

        downloadQueue = downloadQueue + appId
        statusMap[appId] = StoreAppInstallStatus.QUEUED
        return true
    }

    /** Enqueues an already validated APK into the FIFO install queue. */
    fun enqueueReadyInstall(appId: String): Boolean {
        if (appId.isBlank()) return false
        if (activeInstall?.appId == appId) return false
        errorMap.remove(appId)
        skippedReadyThisCycle.remove(appId)
        installQueueActive = true
        if (!readyQueue.contains(appId)) {
            readyQueue = readyQueue + appId
        }
        statusMap[appId] = StoreAppInstallStatus.READY_TO_INSTALL
        return true
    }

    /** Pops the next item from the FIFO download queue without losing it on enqueue failure. */
    fun peekNextDownload(): String? = if (activeDownload == null) downloadQueue.firstOrNull() else null

    /** Moves the head of [downloadQueue] into [activeDownload]. */
    fun markDownloadStarted(info: StoreActiveDownloadInfo) {
        downloadQueue = downloadQueue.filterNot { it == info.appId }
        activeDownload = info
        errorMap.remove(info.appId)
        statusMap[info.appId] = StoreAppInstallStatus.DOWNLOADING
        recordManualDownloadId(info.downloadId)
        installQueueActive = true
    }

    fun markDownloadCompletedWaitingValidation(appId: String) {
        if (activeDownload?.appId == appId) {
            activeDownload = null
        }
        validatingAppId = appId
        errorMap.remove(appId)
        statusMap[appId] = StoreAppInstallStatus.VALIDATING
        installQueueActive = true
    }

    fun markValidationSucceeded(appId: String) {
        if (validatingAppId == appId) {
            validatingAppId = null
        }
        attemptMap.remove(appId)
        refreshedUrls.remove(appId)
        errorMap.remove(appId)
        skippedReadyThisCycle.remove(appId)
        if (!readyQueue.contains(appId)) {
            readyQueue = readyQueue + appId
        }
        statusMap[appId] = StoreAppInstallStatus.READY_TO_INSTALL
        installQueueActive = true
    }

    fun markValidationFailed(appId: String, reason: String) {
        if (validatingAppId == appId) {
            validatingAppId = null
        }
        if (activeDownload?.appId == appId) {
            activeDownload = null
        }
        attemptMap.remove(appId)
        refreshedUrls.remove(appId)
        readyQueue = readyQueue.filterNot { it == appId }
        errorMap[appId] = reason
        statusMap[appId] = StoreAppInstallStatus.INSTALL_FAILED
        // CRITICAL: keep queue active if other apps are pending.
        updateQueueActiveFlag()
    }

    /**
     * Evaluates DownloadManager failure and updates queue state according to [DownloadRetryPolicy].
     * Returns the chosen [DownloadRetryDecision].
     */
    fun handleDownloadFailure(
        appId: String,
        reasonCode: Int,
        fallbackErrorMessage: String
    ): DownloadRetryDecision {
        val decision = DownloadRetryPolicy.decide(
            reasonCode = reasonCode,
            previousAttempts = attemptMap[appId] ?: 0,
            alreadyRefreshedUrl = appId in refreshedUrls
        )
        if (activeDownload?.appId == appId) {
            activeDownload = null
        }
        when (decision) {
            is DownloadRetryDecision.RefreshAssetAndRetry -> {
                refreshedUrls.add(appId)
                // Re-insert at the front so this app retries with a refreshed verified URL immediately.
                downloadQueue = (listOf(appId) + downloadQueue.filterNot { it == appId }).distinct()
                statusMap[appId] = StoreAppInstallStatus.QUEUED
                errorMap[appId] = "HTTP 404 tespit edildi; Release bağlantısı yeniden doğrulanıyor."
                installQueueActive = true
            }

            is DownloadRetryDecision.RetryAfterDelay -> {
                attemptMap[appId] = decision.attempt
                downloadQueue = (downloadQueue.filterNot { it == appId } + appId).distinct()
                statusMap[appId] = StoreAppInstallStatus.QUEUED
                errorMap[appId] = "Geçici indirme hatası ($reasonCode); yeniden deneniyor (${decision.attempt}/${DownloadRetryPolicy.MAX_TRANSIENT_RETRIES})."
                installQueueActive = true
            }

            is DownloadRetryDecision.GiveUp -> {
                attemptMap.remove(appId)
                refreshedUrls.remove(appId)
                errorMap[appId] = fallbackErrorMessage.ifBlank { decision.reason }
                statusMap[appId] = StoreAppInstallStatus.DOWNLOAD_FAILED
                // CRITICAL: never deactivate the queue for other pending apps!
                updateQueueActiveFlag()
            }
        }
        return decision
    }

    /** Selects the next ready APK that hasn't failed or been cancelled in this install cycle. */
    fun peekNextInstall(): String? {
        if (!installQueueActive || activeInstall != null) return null
        return readyQueue.firstOrNull { it !in skippedReadyThisCycle }
    }

    fun markInstallStarted(info: StoreActiveInstallInfo) {
        activeInstall = info
        errorMap.remove(info.appId)
        skippedReadyThisCycle.remove(info.appId)
        statusMap[info.appId] = if (info.awaitingUserConfirmation) {
            StoreAppInstallStatus.AWAITING_CONFIRMATION
        } else {
            StoreAppInstallStatus.INSTALLING
        }
        installQueueActive = true
    }

    fun markInstallAwaitingConfirmation(appId: String, sessionId: Int) {
        val current = activeInstall
        if (current != null && current.appId == appId && current.sessionId == sessionId) {
            activeInstall = current.copy(awaitingUserConfirmation = true)
            statusMap[appId] = StoreAppInstallStatus.AWAITING_CONFIRMATION
        }
    }

    fun markInstallCommitting(appId: String, sessionId: Int) {
        val current = activeInstall
        if (current != null && current.appId == appId && current.sessionId == sessionId) {
            activeInstall = current.copy(awaitingUserConfirmation = false)
            statusMap[appId] = StoreAppInstallStatus.INSTALLING
        }
    }

    /**
     * Completes an active install attempt with its exact [InstallSessionOutcome].
     *
     * Key guarantee: cancelling or failing ONE app marks only that app as
     * [StoreAppInstallStatus.USER_CANCELLED] or [StoreAppInstallStatus.INSTALL_FAILED]
     * and allows all remaining apps in [readyQueue] and [downloadQueue] to continue.
     */
    fun completeInstall(appId: String, outcome: InstallSessionOutcome) {
        if (activeInstall?.appId == appId) {
            activeInstall = null
        }
        when (outcome) {
            is InstallSessionOutcome.Success -> {
                readyQueue = readyQueue.filterNot { it == appId }
                skippedReadyThisCycle.remove(appId)
                errorMap.remove(appId)
                statusMap[appId] = StoreAppInstallStatus.INSTALLED
            }

            is InstallSessionOutcome.UserCancelled -> {
                // Keep APK ready in case the user manually retries later, but skip it for the
                // rest of this automatic queue cycle so subsequent apps proceed immediately.
                skippedReadyThisCycle.add(appId)
                errorMap[appId] = outcome.message
                statusMap[appId] = StoreAppInstallStatus.USER_CANCELLED
            }

            is InstallSessionOutcome.Failure -> {
                skippedReadyThisCycle.add(appId)
                errorMap[appId] = outcome.message
                statusMap[appId] = StoreAppInstallStatus.INSTALL_FAILED
            }

            is InstallSessionOutcome.PendingUserAction -> {
                statusMap[appId] = StoreAppInstallStatus.AWAITING_CONFIRMATION
            }
        }
        updateQueueActiveFlag()
    }

    /** Reconciles an app whose real PackageManager version now meets or exceeds the catalog version. */
    fun syncObservedInstalled(appId: String, isUpToDate: Boolean) {
        if (!isUpToDate) return
        if (activeInstall?.appId == appId) {
            activeInstall = null
        }
        readyQueue = readyQueue.filterNot { it == appId }
        downloadQueue = downloadQueue.filterNot { it == appId }
        skippedReadyThisCycle.remove(appId)
        errorMap.remove(appId)
        if (statusMap[appId] != StoreAppInstallStatus.INSTALLED) {
            statusMap[appId] = StoreAppInstallStatus.UP_TO_DATE
        }
        updateQueueActiveFlag()
    }

    /** Re-arms a ready APK for immediate retry after a user cancel or install error. */
    fun clearAppError(appId: String) {
        errorMap.remove(appId)
        skippedReadyThisCycle.remove(appId)
    }

    /** Removes stale ready IDs that no longer have a valid APK on disk. */
    fun pruneMissingReady(validReadyIds: Set<String>) {
        readyQueue = readyQueue.filter { it in validReadyIds }
        skippedReadyThisCycle.retainAll(validReadyIds)
        statusMap.entries.removeAll { (id, status) ->
            status == StoreAppInstallStatus.READY_TO_INSTALL && id !in validReadyIds
        }
        updateQueueActiveFlag()
    }

    /**
     * Clears an orphaned active install after reboot or vanished PackageInstaller session,
     * while preserving all remaining queued and ready items.
     */
    fun recoverOrphanedInstall(reason: String) {
        val orphan = activeInstall ?: return
        activeInstall = null
        skippedReadyThisCycle.add(orphan.appId)
        errorMap[orphan.appId] = reason
        statusMap[orphan.appId] = StoreAppInstallStatus.READY_TO_INSTALL
        updateQueueActiveFlag()
    }

    /**
     * Computes the authoritative status displayed on an app card.
     * Ensures downloading/staging an APK never masquerades as installed.
     */
    fun resolveDisplayStatus(
        appId: String,
        packageState: StorePackageState,
        hasReadyApk: Boolean
    ): StoreAppInstallStatus {
        activeInstall?.takeIf { it.appId == appId }?.let {
            return if (it.awaitingUserConfirmation) {
                StoreAppInstallStatus.AWAITING_CONFIRMATION
            } else {
                StoreAppInstallStatus.INSTALLING
            }
        }
        if (validatingAppId == appId) return StoreAppInstallStatus.VALIDATING
        if (activeDownload?.appId == appId) return StoreAppInstallStatus.DOWNLOADING
        if (downloadQueue.contains(appId)) return StoreAppInstallStatus.QUEUED

        // Real PackageManager state always wins over stale local "ready" or "error" flags.
        if (packageState == StorePackageState.UP_TO_DATE) {
            return if (statusMap[appId] == StoreAppInstallStatus.INSTALLED) {
                StoreAppInstallStatus.INSTALLED
            } else {
                StoreAppInstallStatus.UP_TO_DATE
            }
        }

        val recorded = statusMap[appId]
        if (recorded == StoreAppInstallStatus.USER_CANCELLED ||
            recorded == StoreAppInstallStatus.INSTALL_FAILED ||
            recorded == StoreAppInstallStatus.DOWNLOAD_FAILED
        ) {
            return recorded
        }

        if (hasReadyApk) return StoreAppInstallStatus.READY_TO_INSTALL

        return when (packageState) {
            StorePackageState.UP_TO_DATE -> StoreAppInstallStatus.UP_TO_DATE
            StorePackageState.UPDATE_AVAILABLE -> StoreAppInstallStatus.UPDATE_AVAILABLE
            StorePackageState.INSTALLED -> StoreAppInstallStatus.INSTALLED
            StorePackageState.NOT_INSTALLED -> StoreAppInstallStatus.NOT_INSTALLED
        }
    }

    fun isTrulyIdle(): Boolean =
        activeDownload == null &&
            validatingAppId == null &&
            activeInstall == null &&
            downloadQueue.isEmpty() &&
            readyQueue.none { it !in skippedReadyThisCycle }

    private fun updateQueueActiveFlag() {
        installQueueActive = !isTrulyIdle()
    }

    fun toJson(): String {
        val root = JSONObject()
        root.put("downloadQueue", JSONArray(downloadQueue))
        root.put("readyQueue", JSONArray(readyQueue))
        root.put("validatingAppId", validatingAppId ?: JSONObject.NULL)
        root.put("installQueueActive", installQueueActive)
        root.put("urlRefreshedApps", JSONArray(refreshedUrls.toList()))
        root.put("knownManualDownloadIds", JSONArray(manualDownloadIds))

        activeDownload?.let { d ->
            root.put(
                "activeDownload",
                JSONObject()
                    .put("appId", d.appId)
                    .put("packageName", d.packageName)
                    .put("versionCode", d.versionCode)
                    .put("downloadId", d.downloadId)
                    .put("startedAtMs", d.startedAtMs)
                    .put("resolvedUrl", d.resolvedUrl)
            )
        } ?: root.put("activeDownload", JSONObject.NULL)

        activeInstall?.let { ins ->
            root.put(
                "activeInstall",
                JSONObject()
                    .put("appId", ins.appId)
                    .put("packageName", ins.packageName)
                    .put("versionCode", ins.versionCode)
                    .put("sessionId", ins.sessionId)
                    .put("startedAtMs", ins.startedAtMs)
                    .put("awaitingUserConfirmation", ins.awaitingUserConfirmation)
            )
        } ?: root.put("activeInstall", JSONObject.NULL)

        val statuses = JSONObject()
        statusMap.forEach { (k, v) -> statuses.put(k, v.name) }
        root.put("perAppStatus", statuses)

        val errors = JSONObject()
        errorMap.forEach { (k, v) -> errors.put(k, v) }
        root.put("perAppErrors", errors)

        val attempts = JSONObject()
        attemptMap.forEach { (k, v) -> attempts.put(k, v) }
        root.put("downloadAttempts", attempts)

        return root.toString()
    }

    companion object {
        private const val MAX_TRACKED_MANUAL_DOWNLOAD_IDS = 40

        fun fromJson(raw: String?): StoreQueueCoordinator {
            if (raw.isNullOrBlank()) return StoreQueueCoordinator()
            return try {
                val root = JSONObject(raw)
                val downloadQueue = root.optJSONArray("downloadQueue").toStringList()
                val readyQueue = root.optJSONArray("readyQueue").toStringList()
                val validatingAppId = root.optString("validatingAppId").takeIf { it.isNotBlank() && it != "null" }
                val activeDownload = root.optJSONObject("activeDownload")?.let { d ->
                    StoreActiveDownloadInfo(
                        appId = d.getString("appId"),
                        packageName = d.optString("packageName"),
                        versionCode = d.optLong("versionCode"),
                        downloadId = d.getLong("downloadId"),
                        startedAtMs = d.optLong("startedAtMs"),
                        resolvedUrl = d.optString("resolvedUrl")
                    )
                }
                val activeInstall = root.optJSONObject("activeInstall")?.let { ins ->
                    StoreActiveInstallInfo(
                        appId = ins.getString("appId"),
                        packageName = ins.optString("packageName"),
                        versionCode = ins.optLong("versionCode"),
                        sessionId = ins.getInt("sessionId"),
                        startedAtMs = ins.optLong("startedAtMs"),
                        awaitingUserConfirmation = ins.optBoolean("awaitingUserConfirmation", false)
                    )
                }
                val statuses = mutableMapOf<String, StoreAppInstallStatus>()
                root.optJSONObject("perAppStatus")?.let { obj ->
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        runCatching { StoreAppInstallStatus.valueOf(obj.getString(key)) }
                            .getOrNull()?.let { statuses[key] = it }
                    }
                }
                val errors = mutableMapOf<String, String>()
                root.optJSONObject("perAppErrors")?.let { obj ->
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        errors[key] = obj.optString(key)
                    }
                }
                val attempts = mutableMapOf<String, Int>()
                root.optJSONObject("downloadAttempts")?.let { obj ->
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        attempts[key] = obj.optInt(key, 0)
                    }
                }
                val refreshed = root.optJSONArray("urlRefreshedApps").toStringList().toSet()
                val manualIds = root.optJSONArray("knownManualDownloadIds")?.let { arr ->
                    (0 until arr.length()).mapNotNull { idx -> arr.optLong(idx, -1L).takeIf { it > 0L } }
                }.orEmpty()
                StoreQueueCoordinator(
                    StoreQueueSnapshot(
                        downloadQueue = downloadQueue,
                        readyQueue = readyQueue,
                        activeDownload = activeDownload,
                        validatingAppId = validatingAppId,
                        activeInstall = activeInstall,
                        installQueueActive = root.optBoolean("installQueueActive", false),
                        perAppStatus = statuses,
                        perAppErrors = errors,
                        downloadAttempts = attempts,
                        urlRefreshedApps = refreshed,
                        knownManualDownloadIds = manualIds
                    )
                )
            } catch (_: Exception) {
                StoreQueueCoordinator()
            }
        }

        private fun JSONArray?.toStringList(): List<String> {
            if (this == null) return emptyList()
            return (0 until length()).mapNotNull { optString(it).takeIf(String::isNotBlank) }
        }
    }
}
