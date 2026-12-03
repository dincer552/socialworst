package com.dincer552.hattrickssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AiDeveloperSettingsTest {
    @Test
    fun normalizesTheRootHttpsGatewayAddress() {
        assertEquals(
            "https://ai.dinceryuksek.com",
            AiDeveloperSettings.normalizeBaseUrl("  https://ai.dinceryuksek.com/  ")
        )
    }

    @Test
    fun rejectsNonHttpsGatewayAddresses() {
        assertThrows(IllegalArgumentException::class.java) {
            AiDeveloperSettings.normalizeBaseUrl("http://ai.dinceryuksek.com")
        }
    }

    @Test
    fun rejectsCredentialsQueryFragmentsAndPaths() {
        listOf(
            "https://user:pass@ai.dinceryuk.com",
            "https://ai.dinceryuksek.com?token=hidden",
            "https://ai.dinceryuksek.com/#fragment",
            "https://ai.dinceryuksek.com/other"
        ).forEach { url ->
            assertThrows(IllegalArgumentException::class.java) {
                AiDeveloperSettings.normalizeBaseUrl(url)
            }
        }
    }
}
