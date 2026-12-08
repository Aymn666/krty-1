package com.example.session

import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkIdentityNormalizerTest {

    @Test
    fun `providerKey resolves all supported network variants consistently`() {
        val cases = listOf(
            "FADHA.NET_40" to "FADHA",
            "#__FADHAA.NET_16" to "FADHA",
            "FADHAA.NeT-60 2G" to "FADHA",
            "AQAMAR-NET-08" to "AQAMAR",
            "SPIDER.NET-340" to "SPIDER",
            "7-ATAQ.NET" to "ATAQ",
            "STEP.NET-2" to "STEP",
            "STPE.NET-2" to "STEP",
            "AL_HADATH.NET_112_4G" to "AL_HADATH"
        )

        for ((rawSsid, expectedProvider) in cases) {
            assertEquals("Failed for SSID: $rawSsid", expectedProvider, NetworkIdentityNormalizer.providerKey(rawSsid))
        }
    }

    @Test
    fun `cleanSsid removes quotes directional marks and unknown placeholders`() {
        assertEquals("FADHA.NET_40", NetworkIdentityNormalizer.cleanSsid("  \"FADHA.NET_40\"  "))
        assertEquals("FADHA.NET_40", NetworkIdentityNormalizer.cleanSsid("\u200EFADHA.NET_40\u200F"))
        assertEquals("", NetworkIdentityNormalizer.cleanSsid("<unknown ssid>"))
        assertEquals("", NetworkIdentityNormalizer.cleanSsid("شبكة غير معروفة"))
        assertEquals("", NetworkIdentityNormalizer.cleanSsid("   "))
        assertEquals("", NetworkIdentityNormalizer.cleanSsid(null))
    }
}
