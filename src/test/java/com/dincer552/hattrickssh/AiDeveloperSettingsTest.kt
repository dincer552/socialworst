package com.dincer552.hattrickssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AiDeveloperSettingsTest {
    @Test
    fun normalizesTheRootHttpsGatewayAddress() {
        assertEquals(
            "https://ai.dinceryuk.com",
            AiDeveloperSettings.normalizeBaseUrl("  https://ai.dinceryuk.com/  ")
        )
    }

    @Test
    fun rejectsNonHttpsGatewayAddresses() {
        assertThrows(IllegalArgumentException::class.java) {
            AiDeveloperSettings.normalizeBaseUrl("http://ai.dinceryuk.com")
        }
    }

    @Test
    fun rejectsCredentialsQueryFragmentsAndPaths() {
        listOf(
            "https://user:pass@ai.dinceryuk.com",
            "https://ai.dinceryuk.com?token=hidden",
            "https://ai.dinceryuk.com/#fragment",
            "https://ai.dinceryuk.com/other"
        ).forEach { url ->
            assertThrows(IllegalArgumentException::class.java) {
                AiDeveloperSettings.normalizeBaseUrl(url)
            }
        }
    }
}
