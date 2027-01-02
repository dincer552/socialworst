package com.dincer552.hattrickssh

import android.content.pm.PackageInstaller
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoreInstallEngineTest {
    @Test
    fun classifiesSuccessSeparatelyFromCancelAndFailure() {
        val success = StoreInstallStatusClassifier.classify(PackageInstaller.STATUS_SUCCESS, null)
        assertTrue(success is InstallSessionOutcome.Success)

        val pending = StoreInstallStatusClassifier.classify(PackageInstaller.STATUS_PENDING_USER_ACTION, null)
        assertTrue(pending is InstallSessionOutcome.PendingUserAction)

        val cancelled = StoreInstallStatusClassifier.classify(PackageInstaller.STATUS_FAILURE_ABORTED, "User rejected")
        assertTrue(cancelled is InstallSessionOutcome.UserCancelled)
        assertTrue(cancelled.message.contains("iptal"))

        val conflict = StoreInstallStatusClassifier.classify(PackageInstaller.STATUS_FAILURE_CONFLICT, "INSTALL_FAILED_UPDATE_INCOMPATIBLE", -7)
        assertTrue(conflict is InstallSessionOutcome.Failure)
        assertEquals(-7, (conflict as InstallSessionOutcome.Failure).legacyStatusCode)
        assertTrue(conflict.message.contains("İmza"))

        val storage = StoreInstallStatusClassifier.classify(PackageInstaller.STATUS_FAILURE_STORAGE, null)
        assertTrue(storage is InstallSessionOutcome.Failure)
        assertTrue(storage.message.contains("depolama"))
    }

    @Test
    fun resolvesAssetAliasesAndSingleApkFallback() {
        // Exact match wins
        assertEquals(
            "zeroclaw-mobile.apk",
            StoreCatalogManager.selectMatchingAssetName(
                listOf("zeroclaw-mobile-0.1.3-debug.apk", "zeroclaw-mobile.apk"),
                "zeroclaw-mobile.apk",
                listOf("zeroclaw-mobile-0.1.3-debug.apk")
            )
        )
        // Alias match when primary asset is absent
        assertEquals(
            "zeroclaw-mobile-0.1.3-debug.apk",
            StoreCatalogManager.selectMatchingAssetName(
                listOf("zeroclaw-mobile-0.1.3-debug.apk"),
                "zeroclaw-mobile.apk",
                listOf("zeroclaw-mobile-0.1.3-debug.apk")
            )
        )
        // Case-insensitive match
        assertEquals(
            "TeamToPhone.apk",
            StoreCatalogManager.selectMatchingAssetName(
                listOf("TeamToPhone.apk", "notes.txt"),
                "teamtophone.apk"
            )
        )
        // Single APK fallback when catalog name differs
        assertEquals(
            "klasorum-release.apk",
            StoreCatalogManager.selectMatchingAssetName(
                listOf("klasorum-release.apk", "checksums.txt"),
                "klasor.apk"
            )
        )
        // Ambiguous multiple unmatched APKs return null instead of guessing
        assertNull(
            StoreCatalogManager.selectMatchingAssetName(
                listOf("app-arm64.apk", "app-armeabi.apk"),
                "klasor.apk"
            )
        )
    }
}
