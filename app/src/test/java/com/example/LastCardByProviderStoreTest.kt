package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.LastCardByProviderStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LastCardByProviderStoreTest {

    private lateinit var app: KartiApplication

    @Before
    fun setUp() = runBlocking {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences(LastCardByProviderStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        app.cardHistoryRepository.clearAll()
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
            assertEquals("Expected FADHA for $ssid", "FADHA", LastCardByProviderStore.getProviderKey(ssid))
        }

        assertEquals("AQAMAR", LastCardByProviderStore.getProviderKey("AQAMAR-NET-08"))
        assertEquals("AQAMAR", LastCardByProviderStore.getProviderKey("AQAMARNET - _-18"))
        assertEquals("AQAMAR", LastCardByProviderStore.getProviderKey("AQMARNET- 20"))
        assertEquals("SPIDER", LastCardByProviderStore.getProviderKey("SPIDER. NET-340"))
        assertEquals("SPIDER", LastCardByProviderStore.getProviderKey("SPIDER. NET_130_4G"))
        assertEquals("ATAQ", LastCardByProviderStore.getProviderKey("7-ATAQ.NET"))
        assertEquals("STEP", LastCardByProviderStore.getProviderKey("STEP.NET-2"))
        assertEquals("STEP", LastCardByProviderStore.getProviderKey("STPE.NET-57"))
        assertEquals("AL_HADATH", LastCardByProviderStore.getProviderKey("AL_HADATH.NET_505_4G"))
        assertEquals("", LastCardByProviderStore.getProviderKey("<unknown ssid>"))
        assertEquals("", LastCardByProviderStore.getProviderKey(""))
        assertEquals("", LastCardByProviderStore.getProviderKey(null))
    }

    @Test
    fun saveOnOriginalFadhaAndRetrieveOnSiblingAndOriginalTowers() {
        val saved = LastCardByProviderStore.saveSuccessfulCard(
            context = app,
            ssid = "FADHA.NET_40",
            cardCode = "5011367226",
            time = 1_700_000_000_000L
        )
        assertTrue(saved)

        // Verify flat independent keys in karti_bubble_fast_prefs (NO single JSON map)
        val prefs = app.getSharedPreferences(LastCardByProviderStore.PREFS_NAME, Context.MODE_PRIVATE)
        assertEquals("5011367226", prefs.getString("last_card_code_FADHA", null))
        assertEquals("FADHA.NET_40", prefs.getString("last_card_ssid_FADHA", null))
        assertEquals(1_700_000_000_000L, prefs.getLong("last_card_time_FADHA", 0L))

        // Case 1: Retrieve from sibling tower #__FADHAA.NET_16
        val fromSibling = LastCardByProviderStore.getLastCard(app, "#__FADHAA.NET_16")
        assertNotNull(fromSibling)
        assertEquals("5011367226", fromSibling?.code)

        // Case 1b: Retrieve from emoji sibling #__FADHAA.NET_16🚀
        val fromEmojiSibling = LastCardByProviderStore.getLastCard(app, "#__FADHAA.NET_16\uD83D\uDE80")
        assertNotNull(fromEmojiSibling)
        assertEquals("5011367226", fromEmojiSibling?.code)

        // Case 2: Retrieve from original tower FADHA.NET_40
        val fromOriginal = LastCardByProviderStore.getLastCard(app, "FADHA.NET_40")
        assertNotNull(fromOriginal)
        assertEquals("5011367226", fromOriginal?.code)
    }

    @Test
    fun differentProviderReturnsNull() {
        LastCardByProviderStore.saveSuccessfulCard(
            context = app,
            ssid = "FADHA.NET_40",
            cardCode = "5011367226"
        )

        // Case 3: Different provider returns null
        assertNull(LastCardByProviderStore.getLastCard(app, "SPIDER. NET-340"))
    }

    @Test
    fun newCardOnSiblingOverwritesPreviousProviderCard() {
        LastCardByProviderStore.saveSuccessfulCard(
            context = app,
            ssid = "FADHA.NET_40",
            cardCode = "5011367226",
            time = 1000L
        )
        LastCardByProviderStore.saveSuccessfulCard(
            context = app,
            ssid = "#__FADHAA.NET_16",
            cardCode = "9998887776",
            time = 2000L
        )

        // Case 4: Latest card overwrites previous for FADHA provider
        val current = LastCardByProviderStore.getLastCard(app, "FADHA.NET_40")
        assertNotNull(current)
        assertEquals("9998887776", current?.code)
        assertEquals("#__FADHAA.NET_16", current?.ssid)
    }

    @Test
    fun rejectsUnknownEmptyOrBlankInputsWithoutOverwriting() {
        LastCardByProviderStore.saveSuccessfulCard(app, "FADHA.NET_40", "5011367226")

        // Case 5: Reject invalid inputs
        assertFalse(LastCardByProviderStore.saveSuccessfulCard(app, "<unknown ssid>", "111222333"))
        assertFalse(LastCardByProviderStore.saveSuccessfulCard(app, "", "111222333"))
        assertFalse(LastCardByProviderStore.saveSuccessfulCard(app, "   ", "111222333"))
        assertFalse(LastCardByProviderStore.saveSuccessfulCard(app, "FADHA.NET_40", ""))
        assertFalse(LastCardByProviderStore.saveSuccessfulCard(app, "FADHA.NET_40", "   "))

        assertEquals("5011367226", LastCardByProviderStore.getLastCard(app, "FADHA.NET_40")?.code)
    }

    @Test
    fun maskCardCodeFormatsCorrectly() {
        // Case 6: Masking rule
        assertEquals("5011••26", LastCardByProviderStore.maskCardCode("5011367226"))
        assertEquals("6601••52", LastCardByProviderStore.maskCardCode("6601164252"))
        assertEquals("1234••56", LastCardByProviderStore.maskCardCode("123456"))
        assertEquals("1234", LastCardByProviderStore.maskCardCode("1234"))
    }

    @Test
    fun roomFallbackMigratesSubmittedCardWithMatchingProviderOnce() = runBlocking {
        // Unsubmitted card should be ignored
        app.cardHistoryRepository.saveScannedCard(
            cardCode = "0000000001",
            networkName = "FADHA.NET_40",
            isAutoSubmitted = false
        )
        // Submitted card with blank networkName should not match across providers
        app.cardHistoryRepository.saveScannedCard(
            cardCode = "0000000002",
            networkName = "",
            isAutoSubmitted = true
        )
        // Valid submitted card on FADHA.NET_40
        app.cardHistoryRepository.saveScannedCard(
            cardCode = "5011367226",
            networkName = "FADHA.NET_40",
            isAutoSubmitted = true
        )

        val migrated = LastCardByProviderStore.findRoomFallbackAndMigrate(app, "#__FADHAA.NET_16\uD83D\uDE80")
        assertNotNull(migrated)
        assertEquals("5011367226", migrated?.code)

        // Verify it was migrated into flat SharedPreferences keys
        val directRead = LastCardByProviderStore.getLastCard(app, "FADHA.NET_40")
        assertNotNull(directRead)
        assertEquals("5011367226", directRead?.code)

        // Verify unrelated provider does not match
        assertNull(LastCardByProviderStore.findRoomFallbackAndMigrate(app, "SPIDER. NET-340"))
    }
}
