package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.ProviderCardEntry
import com.example.data.local.ProviderCardStore
import org.json.JSONObject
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
        context.getSharedPreferences(ProviderCardStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        ProviderCardStore.resetInMemoryCacheForTest()
    }

    @Test
    fun getProviderKeyUnifiesAllProviderVariantsBeforeSplitting() {
        val fadhaVariants = listOf(
            "FADHA.NET_40",
            "FADHA.NET_41",
            "FADHA.NET_41 5G",
            "#__FADHAA.NET_16",
            "#__FADHAA.NET_16\uD83D\uDE80 5G",
            "#_FADHAA.NET_91 5G",
            "\u200F#_FADHAA.NET_91",
            "FADHAA.NeT-60 2G",
            "FADHAA1",
            "FADHAA NET 17",
            "\"FADHA.NET_40\""
        )
        for (ssid in fadhaVariants) {
            assertEquals("Expected FADHA for $ssid", "FADHA", ProviderCardStore.getProviderKey(ssid))
        }

        assertEquals("AQAMAR", ProviderCardStore.getProviderKey("AQAMAR-NET-08"))
        assertEquals("AQAMAR", ProviderCardStore.getProviderKey("AQAMARNET - _-18"))
        assertEquals("AQAMAR", ProviderCardStore.getProviderKey("AQMARNET- 20"))
        assertEquals("SPIDER", ProviderCardStore.getProviderKey("SPIDER. NET-340"))
        assertEquals("SPIDER", ProviderCardStore.getProviderKey("SPIDER. NET_130_4G"))
        assertEquals("ATAQ", ProviderCardStore.getProviderKey("7-ATAQ.NET"))
        assertEquals("STEP", ProviderCardStore.getProviderKey("STEP.NET-2"))
        assertEquals("STEP", ProviderCardStore.getProviderKey("STPE.NET-57"))
        assertEquals("AL_HADATH", ProviderCardStore.getProviderKey("AL_HADATH.NET_505_4G"))
        assertEquals("", ProviderCardStore.getProviderKey("<unknown ssid>"))
        assertEquals("", ProviderCardStore.getProviderKey(null))
    }

    @Test
    fun maskCardCodeShowsFirstFourAndLastTwoDigits() {
        assertEquals("6601••52", ProviderCardStore.maskCardCode("6601164252"))
        assertEquals("1234••67", ProviderCardStore.maskCardCode("1234567"))
        assertEquals("1234••56", ProviderCardStore.maskCardCode("123456"))
        assertEquals("1234", ProviderCardStore.maskCardCode("1234"))
    }

    @Test
    fun savesJsonInFastPrefsByProviderKeyAndRetrievesAcrossSiblingTowers() {
        ProviderCardStore.saveLastCardForSsid(
            context = context,
            ssid = "FADHA.NET_40",
            code = "6601164252",
            time = 1000L
        )

        // Verify exact JSON schema stored in karti_bubble_fast_prefs -> last_card_by_provider
        val rawJson = context.getSharedPreferences(ProviderCardStore.PREFS_NAME, Context.MODE_PRIVATE)
            .getString(ProviderCardStore.KEY_LAST_CARD_BY_PROVIDER, "")
            .orEmpty()
        val root = JSONObject(rawJson)
        val fadhaObj = root.getJSONObject("FADHA")
        assertEquals("6601164252", fadhaObj.getString("code"))
        assertEquals("FADHA.NET_40", fadhaObj.getString("ssid"))
        assertEquals(1000L, fadhaObj.getLong("time"))

        // Clear memory cache to verify synchronous SharedPreferences read across sibling towers
        ProviderCardStore.resetInMemoryCacheForTest()

        val siblingKey = ProviderCardStore.getProviderKey("#__FADHAA.NET_16\uD83D\uDE80 5G")
        val matchedFromSibling = ProviderCardStore.readLastCardForProvider(context, siblingKey)
        assertNotNull(matchedFromSibling)
        assertEquals("6601164252", matchedFromSibling?.code)

        val matchedFromFadhaa1 = ProviderCardStore.readLastCardForProvider(
            context,
            ProviderCardStore.getProviderKey("FADHAA1")
        )
        assertNotNull(matchedFromFadhaa1)
        assertEquals("6601164252", matchedFromFadhaa1?.code)

        // Flexible includes match even with non-normalized keys
        val mapWithLongKey = mapOf(
            "MYCUSTOMPROVIDERNET" to ProviderCardEntry("9988776655", "MY_CUSTOM", 2000L)
        )
        val flexMatch = ProviderCardStore.findMatchingCard(mapWithLongKey, "MYCUSTOM")
        assertNotNull(flexMatch)
        assertEquals("9988776655", flexMatch?.code)

        // Unknown / never-used provider returns null
        val noMatch = ProviderCardStore.readLastCardForProvider(
            context,
            ProviderCardStore.getProviderKey("SPIDER. NET-340")
        )
        assertNull(noMatch)
    }
}
