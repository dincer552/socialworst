package com.dincer552.hattrickssh

import android.app.DownloadManager
import android.content.pm.PackageInstaller
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers all 10 required end-to-end queue, download, validation, cancellation,
 * lifecycle recovery, duplicate-tap, and failure-isolation scenarios.
 */
class StoreQueueCoordinatorTest {

    // Scenario 1: Single APK download, validation, and install
    @Test
    fun scenario01_singleApkDownloadAndInstall() {
        val c = StoreQueueCoordinator()
        assertTrue(c.enqueueDownload("aramalar"))
        assertEquals(StoreAppInstallStatus.QUEUED, c.statusOf("aramalar"))
        assertTrue(c.installQueueActive)

        c.markDownloadStarted(
            StoreActiveDownloadInfo("aramalar", "com.dincer.aramalar", 6L, 101L, 1000L, "https://example.com/aramalar.apk")
        )
        assertEquals(StoreAppInstallStatus.DOWNLOADING, c.statusOf("aramalar"))
        assertTrue(c.isKnownManualDownload(101L))

        c.markDownloadCompletedWaitingValidation("aramalar")
        assertEquals(StoreAppInstallStatus.VALIDATING, c.statusOf("aramalar"))

        c.markValidationSucceeded("aramalar")
        assertEquals(StoreAppInstallStatus.READY_TO_INSTALL, c.statusOf("aramalar"))
        // Downloading & validating MUST NEVER mark an app as INSTALLED
        assertEquals(
            StoreAppInstallStatus.READY_TO_INSTALL,
            c.resolveDisplayStatus("aramalar", StorePackageState.NOT_INSTALLED, hasReadyApk = true)
        )

        c.markInstallStarted(StoreActiveInstallInfo("aramalar", "com.dincer.aramalar", 6L, 55, 2000L, true))
        assertEquals(StoreAppInstallStatus.AWAITING_CONFIRMATION, c.statusOf("aramalar"))

        c.markInstallCommitting("aramalar", 55)
        assertEquals(StoreAppInstallStatus.INSTALLING, c.statusOf("aramalar"))

        c.completeInstall("aramalar", InstallSessionOutcome.Success(PackageInstaller.STATUS_SUCCESS, "OK"))
        assertEquals(StoreAppInstallStatus.INSTALLED, c.statusOf("aramalar"))
        assertTrue(c.readyQueue.isEmpty())
        assertTrue(c.isTrulyIdle())
        assertFalse(c.installQueueActive)
    }

    // Scenario 2: Back-to-back 6-app FIFO download queue
    @Test
    fun scenario02_sixAppsQueuedInStrictFifoOrder() {
        val ids = listOf("dyssh", "instaviewer", "tv-remote", "zeroclaw-mobile", "teamtophone", "aramalar")
        val c = StoreQueueCoordinator()
        ids.forEach { assertTrue(c.enqueueDownload(it)) }
        assertEquals(ids, c.downloadQueue)

        ids.forEachIndexed { idx, id ->
            assertEquals(id, c.peekNextDownload())
            c.markDownloadStarted(StoreActiveDownloadInfo(id, "pkg.$id", (idx + 1).toLong(), 200L + idx, 1000L, "https://example.com/$id.apk"))
            assertNull(c.peekNextDownload()) // Only one active download at a time
            c.markDownloadCompletedWaitingValidation(id)
            c.markValidationSucceeded(id)
        }

        assertTrue(c.downloadQueue.isEmpty())
        assertEquals(ids, c.readyQueue)
        assertTrue(c.installQueueActive)
    }

    // Scenario 3: One APK returns HTTP 404 -> refreshes URL once, never blindly retries forever, other apps continue
    @Test
    fun scenario03_http404RefreshesOnceThenFailsWithoutBlockingOthers() {
        val c = StoreQueueCoordinator()
        c.enqueueDownload("klasor")
        c.enqueueDownload("aramalar")

        c.markDownloadStarted(StoreActiveDownloadInfo("klasor", "com.aistudio.klasorum.vzrkqm", 8L, 301L, 1000L, "https://example.com/old.apk"))
        val firstDecision = c.handleDownloadFailure("klasor", 404, "404")
        assertTrue(firstDecision is DownloadRetryDecision.RefreshAssetAndRetry)
        assertEquals("klasor", c.peekNextDownload())
        assertTrue(c.hasRefreshedUrl("klasor"))

        // Second 404 after URL refresh gives up immediately instead of looping
        c.markDownloadStarted(StoreActiveDownloadInfo("klasor", "com.aistudio.klasorum.vzrkqm", 8L, 302L, 2000L, "https://example.com/refreshed.apk"))
        val secondDecision = c.handleDownloadFailure("klasor", 404, "Klasörüm HTTP 404")
        assertTrue(secondDecision is DownloadRetryDecision.GiveUp)
        assertEquals(StoreAppInstallStatus.DOWNLOAD_FAILED, c.statusOf("klasor"))
        assertTrue(c.installQueueActive) // Must remain active for aramalar!
        assertEquals("aramalar", c.peekNextDownload())
    }

    // Scenario 4: Signature validation failure marks only that app failed; queue continues
    @Test
    fun scenario04_signatureValidationFailureDoesNotStopQueue() {
        val c = StoreQueueCoordinator()
        c.enqueueDownload("dyssh")
        c.enqueueDownload("aramalar")

        c.markDownloadStarted(StoreActiveDownloadInfo("dyssh", "com.dincer552.dyssh", 266L, 401L, 1000L, "https://example.com/dyssh.apk"))
        c.markDownloadCompletedWaitingValidation("dyssh")
        c.markValidationFailed("dyssh", "İmza uyuşmazlığı.")

        assertEquals(StoreAppInstallStatus.INSTALL_FAILED, c.statusOf("dyssh"))
        assertEquals("İmza uyuşmazlığı.", c.errorOf("dyssh"))
        assertFalse(c.readyQueue.contains("dyssh"))
        assertTrue(c.installQueueActive)
        assertEquals("aramalar", c.peekNextDownload())
    }

    // Scenario 5: User cancels Android install -> recorded as USER_CANCELLED, next app installs
    @Test
    fun scenario05_userCancellationAllowsNextAppToContinue() {
        val c = StoreQueueCoordinator()
        c.enqueueReadyInstall("aramalar")
        c.enqueueReadyInstall("dyssh")

        c.markInstallStarted(StoreActiveInstallInfo("aramalar", "com.dincer.aramalar", 6L, 10, 1000L, true))
        c.completeInstall("aramalar", StoreInstallStatusClassifier.classify(PackageInstaller.STATUS_FAILURE_ABORTED, "User cancelled"))

        assertEquals(StoreAppInstallStatus.USER_CANCELLED, c.statusOf("aramalar"))
        assertTrue(c.readyQueue.contains("aramalar")) // Kept ready for manual retry
        assertTrue(c.installQueueActive) // MUST NOT deactivate!
        assertEquals("dyssh", c.peekNextInstall())
    }

    // Scenario 6: Store goes to background during install -> snapshot preserves active session & queue
    @Test
    fun scenario06_backgroundingPreservesActiveSessionAndQueue() {
        val c = StoreQueueCoordinator()
        c.enqueueDownload("instaviewer")
        c.enqueueReadyInstall("aramalar")
        c.enqueueReadyInstall("dyssh")
        c.markInstallStarted(StoreActiveInstallInfo("aramalar", "com.dincer.aramalar", 6L, 77, 1000L, true))

        val restored = StoreQueueCoordinator(c.snapshot())
        assertEquals(77, restored.activeInstall?.sessionId)
        assertEquals("aramalar", restored.activeInstall?.appId)
        assertEquals(listOf("aramalar", "dyssh"), restored.readyQueue)
        assertEquals(listOf("instaviewer"), restored.downloadQueue)
        assertTrue(restored.installQueueActive)
    }

    // Scenario 7: Phone reboot -> orphaned session cleared safely, queued/ready items preserved
    @Test
    fun scenario07_rebootRecoversOrphanedSessionWithoutLosingQueue() {
        val c = StoreQueueCoordinator()
        c.enqueueDownload("tv-remote")
        c.enqueueReadyInstall("aramalar")
        c.enqueueReadyInstall("dyssh")
        c.markInstallStarted(StoreActiveInstallInfo("aramalar", "com.dincer.aramalar", 6L, 88, 1000L, true))

        val afterReboot = StoreQueueCoordinator(c.snapshot())
        afterReboot.recoverOrphanedInstall("Cihaz yeniden başlatıldı.")

        assertNull(afterReboot.activeInstall)
        assertTrue(afterReboot.installQueueActive)
        assertEquals(listOf("tv-remote"), afterReboot.downloadQueue)
        assertEquals("dyssh", afterReboot.peekNextInstall())
    }

    // Scenario 8: Duplicate taps on active/queued/validating/installing app are ignored
    @Test
    fun scenario08_duplicateTapsAreBlockedAcrossAllActiveStates() {
        val c = StoreQueueCoordinator()
        assertTrue(c.enqueueDownload("aramalar"))
        assertFalse(c.enqueueDownload("aramalar")) // already queued

        c.markDownloadStarted(StoreActiveDownloadInfo("aramalar", "com.dincer.aramalar", 6L, 99L, 1000L, "https://example.com/a.apk"))
        assertFalse(c.enqueueDownload("aramalar")) // already downloading

        c.markDownloadCompletedWaitingValidation("aramalar")
        assertFalse(c.enqueueDownload("aramalar")) // already validating

        c.markValidationSucceeded("aramalar")
        c.markInstallStarted(StoreActiveInstallInfo("aramalar", "com.dincer.aramalar", 6L, 12, 2000L, true))
        assertFalse(c.enqueueDownload("aramalar")) // already installing
        assertFalse(c.enqueueReadyInstall("aramalar"))
    }

    // Scenario 9: Returning to Store after installation succeeds updates real state immediately
    @Test
    fun scenario09_returningAfterInstallUpdatesObservedState() {
        val c = StoreQueueCoordinator()
        c.enqueueReadyInstall("aramalar")
        c.syncObservedInstalled("aramalar", isUpToDate = true)

        assertTrue(c.readyQueue.isEmpty())
        assertFalse(c.installQueueActive)
        assertEquals(
            StoreAppInstallStatus.UP_TO_DATE,
            c.resolveDisplayStatus("aramalar", StorePackageState.UP_TO_DATE, hasReadyApk = false)
        )
    }

    // Scenario 10: One app fails install -> next app in queue proceeds immediately
    @Test
    fun scenario10_installFailureIsolatesAppAndContinuesQueue() {
        val c = StoreQueueCoordinator()
        c.enqueueReadyInstall("klasor")
        c.enqueueReadyInstall("aramalar")
        c.enqueueReadyInstall("dyssh")

        c.markInstallStarted(StoreActiveInstallInfo("klasor", "com.aistudio.klasorum.vzrkqm", 8L, 21, 1000L, false))
        c.completeInstall("klasor", StoreInstallStatusClassifier.classify(PackageInstaller.STATUS_FAILURE_CONFLICT, "Signatures do not match"))

        assertEquals(StoreAppInstallStatus.INSTALL_FAILED, c.statusOf("klasor"))
        assertNotNull(c.errorOf("klasor"))
        assertTrue(c.installQueueActive)
        assertEquals("aramalar", c.peekNextInstall())

        c.markInstallStarted(StoreActiveInstallInfo("aramalar", "com.dincer.aramalar", 6L, 22, 2000L, false))
        c.completeInstall("aramalar", InstallSessionOutcome.Success(PackageInstaller.STATUS_SUCCESS, "OK"))
        assertEquals(StoreAppInstallStatus.INSTALLED, c.statusOf("aramalar"))
        assertEquals("dyssh", c.peekNextInstall())
    }

    @Test
    fun transientNetworkErrorsRetryBoundedlyWhile403GivesUp() {
        val retry1 = DownloadRetryPolicy.decide(503, 0, alreadyRefreshedUrl = false)
        assertTrue(retry1 is DownloadRetryDecision.RetryAfterDelay)
        val retry2 = DownloadRetryPolicy.decide(DownloadManager.ERROR_HTTP_DATA_ERROR, 1, alreadyRefreshedUrl = false)
        assertTrue(retry2 is DownloadRetryDecision.RetryAfterDelay)
        val exhausted = DownloadRetryPolicy.decide(503, DownloadRetryPolicy.MAX_TRANSIENT_RETRIES, alreadyRefreshedUrl = false)
        assertTrue(exhausted is DownloadRetryDecision.GiveUp)

        val forbidden = DownloadRetryPolicy.decide(403, 0, alreadyRefreshedUrl = false)
        assertTrue(forbidden is DownloadRetryDecision.GiveUp)
    }
}
