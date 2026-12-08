package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.ProviderCardEntry
import com.example.data.local.ProviderCardStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ProviderCardStoreTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("karti_provider_cards_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        ProviderCardStore.resetInMemoryCacheForTest()
    }

    @Test
    fun getProviderKeyUnifiesSameProviderNetworks() {
        val fadhaVariants = listOf(
            "FADHA.NET_40",
            "FADHA.NET_41",
            "FADHA.NET_41 5G",
            "#_FADHAA.NET_91 5G",
            "#__FADHAA.NET_46 5G",
            "FADHAA.NeT-60 2G",
            "\"FADHA.NET_40\""
        )
        for (ssid in fadhaVariants) {
            assertEquals("Expected FADHA for $ssid", "FADHA", ProviderCardStore.getProviderKey(ssid))
        }

        assertEquals("AQAMAR", ProviderCardStore.getProviderKey("AQAMAR-NET-08"))
        assertEquals("AQAMAR", ProviderCardStore.getProviderKey("AQAMARNET - _-18"))
        assertEquals("SPIDER", ProviderCardStore.getProviderKey("SPIDER.NET_2"))
        assertEquals("SPIDER", ProviderCardStore.getProviderKey("SPIDER. NET_130_5G"))
        assertEquals("ATAQ", ProviderCardStore.getProviderKey("ATAQ.NET_1"))
        assertEquals("STEP", ProviderCardStore.getProviderKey("STEP.NET-1"))
        assertEquals("STEP", ProviderCardStore.getProviderKey("STPE.NET-57"))
        assertEquals("ALHADATH", ProviderCardStore.getProviderKey("ALHADATH.NET_12"))
    }

    @Test
    fun maskCardCodeShowsFirstFourAndLastTwoDigits() {
        assertEquals("6601••52", ProviderCardStore.maskCardCode("6601164252"))
        assertEquals("1234••67", ProviderCardStore.maskCardCode("1234567"))
        assertEquals("12••56", ProviderCardStore.maskCardCode("123456"))
    }

    @Test
    fun savesAndRetrievesLastCardByProviderWithFlexibleIncludesMatching() {
        ProviderCardStore.recordSuccessfulLogin(
            context = context,
            code = "6601164252",
            fallbackNetworkName = "FADHA.NET_40",
            time = 1000L
        )

        // Reset in-memory cache to verify genuine persistence across restarts
        ProviderCardStore.resetInMemoryCacheForTest()

        val savedMap = ProviderCardStore.getLastCardByProvider(context)
        val matchedFromVariant = ProviderCardStore.findMatchingCard(
            savedMap,
            ProviderCardStore.getProviderKey("#_FADHAA.NET_91 5G")
        )
        assertNotNull(matchedFromVariant)
        assertEquals("6601164252", matchedFromVariant?.code)

        // Flexible includes match even with non-normalized key variants
        val mapWithLongKey = mapOf(
            "ALHADATHNET" to ProviderCardEntry("9988776655", 2000L)
        )
        val flexMatch = ProviderCardStore.findMatchingCard(mapWithLongKey, "ALHADATH")
        assertNotNull(flexMatch)
        assertEquals("9988776655", flexMatch?.code)

        // Unknown / never-used provider must return null
        val noMatch = ProviderCardStore.findMatchingCard(
            savedMap,
            ProviderCardStore.getProviderKey("SPIDER.NET_2")
        )
        assertNull(noMatch)
    }
}
