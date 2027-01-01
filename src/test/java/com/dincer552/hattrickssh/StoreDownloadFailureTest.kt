package com.dincer552.hattrickssh

import android.app.DownloadManager
import org.junit.Assert.assertTrue
import org.junit.Test

class StoreDownloadFailureTest {
    @Test
    fun reportsMissingReleaseAssetForHttp404() {
        val message = describeStoreDownloadFailure("Klasörüm", 404)
        assertTrue(message.contains("Klasörüm"))
        assertTrue(message.contains("HTTP 404"))
        assertTrue(message.contains("APK"))
    }

    @Test
    fun reportsForbiddenReleaseAssetForHttp403() {
        val message = describeStoreDownloadFailure("Klasörüm", 403)
        assertTrue(message.contains("HTTP 403"))
        assertTrue(message.contains("herkese açık"))
    }

    @Test
    fun explainsInsufficientStorage() {
        val message = describeStoreDownloadFailure(
            "InstaViewer",
            DownloadManager.ERROR_INSUFFICIENT_SPACE
        )
        assertTrue(message.contains("boş alan"))
    }

    @Test
    fun keepsUnknownPlatformReasonVisible() {
        val message = describeStoreDownloadFailure("DYSSH", 9876)
        assertTrue(message.contains("9876"))
    }
}
