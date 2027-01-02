package com.dincer552.hattrickssh

import android.app.DownloadManager
import android.content.pm.PackageInstaller

/**
 * Per-app lifecycle state for My App Store.
 *
 * Downloading or staging an APK never marks an app as [INSTALLED]; only real
 * PackageManager verification or PackageInstaller.STATUS_SUCCESS does.
 */
enum class StoreAppInstallStatus(val label: String) {
    UP_TO_DATE("Güncel"),
    QUEUED("İndirme bekliyor"),
    DOWNLOADING("İndiriliyor"),
    VALIDATING("Doğrulanıyor"),
    READY_TO_INSTALL("Kuruluma hazır"),
    AWAITING_CONFIRMATION("Kurulum onayı bekleniyor"),
    INSTALLING("Kuruluyor"),
    INSTALLED("Kuruldu"),
    USER_CANCELLED("Kullanıcı iptal etti"),
    DOWNLOAD_FAILED("İndirme başarısız"),
    INSTALL_FAILED("Kurulum başarısız"),
    NOT_INSTALLED("Kurulu değil"),
    UPDATE_AVAILABLE("Güncelleme var")
}

sealed class InstallSessionOutcome {
    abstract val statusCode: Int
    abstract val message: String

    data class PendingUserAction(
        override val statusCode: Int,
        override val message: String
    ) : InstallSessionOutcome()

    data class Success(
        override val statusCode: Int,
        override val message: String
    ) : InstallSessionOutcome()

    data class UserCancelled(
        override val statusCode: Int,
        val legacyStatusCode: Int?,
        override val message: String
    ) : InstallSessionOutcome()

    data class Failure(
        override val statusCode: Int,
        val legacyStatusCode: Int?,
        override val message: String
    ) : InstallSessionOutcome()
}

/**
 * Pure-Kotlin classifier for Android PackageInstaller callback status codes.
 * Clearly separates user cancellation from actual installation failures.
 */
object StoreInstallStatusClassifier {
    fun classify(
        status: Int,
        rawMessage: String?,
        legacyStatus: Int? = null
    ): InstallSessionOutcome {
        val cleaned = rawMessage?.trim().orEmpty()
        return when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                InstallSessionOutcome.PendingUserAction(
                    statusCode = status,
                    message = "Kullanıcı kurulum onayı bekleniyor."
                )

            PackageInstaller.STATUS_SUCCESS ->
                InstallSessionOutcome.Success(
                    statusCode = status,
                    message = "Uygulama başarıyla kuruldu."
                )

            PackageInstaller.STATUS_FAILURE_ABORTED ->
                InstallSessionOutcome.UserCancelled(
                    statusCode = status,
                    legacyStatusCode = legacyStatus,
                    message = if (cleaned.isNotBlank()) {
                        "Kullanıcı kurulumu iptal etti ($cleaned)."
                    } else {
                        "Kullanıcı kurulumu iptal etti."
                    }
                )

            PackageInstaller.STATUS_FAILURE_BLOCKED ->
                InstallSessionOutcome.Failure(
                    statusCode = status,
                    legacyStatusCode = legacyStatus,
                    message = "Kurulum sistem veya güvenlik politikası tarafından engellendi" +
                        detailSuffix(cleaned, legacyStatus)
                )

            PackageInstaller.STATUS_FAILURE_CONFLICT ->
                InstallSessionOutcome.Failure(
                    statusCode = status,
                    legacyStatusCode = legacyStatus,
                    message = "İmza veya paket çakışması nedeniyle kurulamadı. Eski sürüm farklı bir anahtarla imzalanmış olabilir" +
                        detailSuffix(cleaned, legacyStatus)
                )

            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                InstallSessionOutcome.Failure(
                    statusCode = status,
                    legacyStatusCode = legacyStatus,
                    message = "APK bu cihazla veya Android sürümüyle uyumlu değil" +
                        detailSuffix(cleaned, legacyStatus)
                )

            PackageInstaller.STATUS_FAILURE_INVALID ->
                InstallSessionOutcome.Failure(
                    statusCode = status,
                    legacyStatusCode = legacyStatus,
                    message = "APK dosyası geçersiz veya bozuk" +
                        detailSuffix(cleaned, legacyStatus)
                )

            PackageInstaller.STATUS_FAILURE_STORAGE ->
                InstallSessionOutcome.Failure(
                    statusCode = status,
                    legacyStatusCode = legacyStatus,
                    message = "Cihazda kurulum için yeterli depolama alanı yok" +
                        detailSuffix(cleaned, legacyStatus)
                )

            PackageInstaller.STATUS_FAILURE_TIMEOUT ->
                InstallSessionOutcome.Failure(
                    statusCode = status,
                    legacyStatusCode = legacyStatus,
                    message = "Kurulum zaman aşımına uğradı" +
                        detailSuffix(cleaned, legacyStatus)
                )

            else ->
                InstallSessionOutcome.Failure(
                    statusCode = status,
                    legacyStatusCode = legacyStatus,
                    message = "Android kurulum hatası (kod=$status" +
                        (if (legacyStatus != null) ", legacy=$legacyStatus" else "") +
                        ")" + (if (cleaned.isNotBlank()) ": $cleaned" else ".")
                )
        }
    }

    private fun detailSuffix(cleaned: String, legacyStatus: Int?): String {
        val parts = mutableListOf<String>()
        if (cleaned.isNotBlank()) parts.add(cleaned)
        if (legacyStatus != null) parts.add("legacy=$legacyStatus")
        return if (parts.isEmpty()) "." else " (${parts.joinToString(", ")})."
    }
}

sealed class DownloadRetryDecision {
    /** HTTP 404 detected: re-query GitHub Releases API and validate before retrying. */
    data object RefreshAssetAndRetry : DownloadRetryDecision()

    /** Transient network/server issue: bounded retry after backoff. */
    data class RetryAfterDelay(val delayMs: Long, val attempt: Int) : DownloadRetryDecision()

    /** Non-retryable error or retries exhausted. */
    data class GiveUp(val reason: String) : DownloadRetryDecision()
}

object DownloadRetryPolicy {
    const val MAX_TRANSIENT_RETRIES = 2

    fun decide(
        reasonCode: Int,
        previousAttempts: Int,
        alreadyRefreshedUrl: Boolean
    ): DownloadRetryDecision {
        return when {
            reasonCode == 404 -> {
                if (!alreadyRefreshedUrl) {
                    DownloadRetryDecision.RefreshAssetAndRetry
                } else {
                    DownloadRetryDecision.GiveUp(
                        "Release APK adresi doğrulandıktan sonra da HTTP 404 döndü."
                    )
                }
            }

            reasonCode == 403 || reasonCode == 401 ->
                DownloadRetryDecision.GiveUp(
                    "Sunucu erişimi reddetti (HTTP $reasonCode). Körlemesine tekrar denenmedi."
                )

            reasonCode == DownloadManager.ERROR_INSUFFICIENT_SPACE ||
                reasonCode == DownloadManager.ERROR_DEVICE_NOT_FOUND ||
                reasonCode == DownloadManager.ERROR_FILE_ERROR ->
                DownloadRetryDecision.GiveUp(
                    "Depolama veya dosya hatası (kod=$reasonCode)."
                )

            reasonCode == 408 ||
                reasonCode == 429 ||
                reasonCode in 500..599 ||
                reasonCode == DownloadManager.ERROR_HTTP_DATA_ERROR ||
                reasonCode == DownloadManager.ERROR_CANNOT_RESUME -> {
                if (previousAttempts < MAX_TRANSIENT_RETRIES) {
                    val nextAttempt = previousAttempts + 1
                    val delayMs = 2_000L * nextAttempt
                    DownloadRetryDecision.RetryAfterDelay(delayMs, nextAttempt)
                } else {
                    DownloadRetryDecision.GiveUp(
                        "Geçici ağ hatası $previousAttempts deneme sonrası devam etti (kod=$reasonCode)."
                    )
                }
            }

            else -> DownloadRetryDecision.GiveUp(
                "Tekrar denenebilir olmayan indirme hatası (kod=$reasonCode)."
            )
        }
    }
}

data class StoreUrlPreflightResult(
    val ok: Boolean,
    val finalUrl: String?,
    val httpCode: Int,
    val redirectCount: Int,
    val redirectChain: List<String> = emptyList(),
    val contentLength: Long = -1L,
    val errorMessage: String? = null
)

data class StoreActiveDownloadInfo(
    val appId: String,
    val packageName: String,
    val versionCode: Long,
    val downloadId: Long,
    val startedAtMs: Long,
    val resolvedUrl: String
)

data class StoreActiveInstallInfo(
    val appId: String,
    val packageName: String,
    val versionCode: Long,
    val sessionId: Int,
    val startedAtMs: Long,
    val awaitingUserConfirmation: Boolean
)

data class StoreQueueSnapshot(
    val downloadQueue: List<String> = emptyList(),
    val readyQueue: List<String> = emptyList(),
    val activeDownload: StoreActiveDownloadInfo? = null,
    val validatingAppId: String? = null,
    val activeInstall: StoreActiveInstallInfo? = null,
    val installQueueActive: Boolean = false,
    val perAppStatus: Map<String, StoreAppInstallStatus> = emptyMap(),
    val perAppErrors: Map<String, String> = emptyMap(),
    val downloadAttempts: Map<String, Int> = emptyMap(),
    val urlRefreshedApps: Set<String> = emptySet(),
    val knownManualDownloadIds: List<Long> = emptyList()
)

data class StoreInstallEvent(
    val appId: String,
    val packageName: String,
    val versionCode: Long,
    val sessionId: Int,
    val outcome: InstallSessionOutcome,
    val timestampMs: Long = System.currentTimeMillis()
)

data class StoreSessionRecord(
    val sessionId: Int,
    val appId: String,
    val packageName: String,
    val versionCode: Long,
    val versionName: String,
    val startedAtMs: Long,
    val traceSessionId: String?
)
