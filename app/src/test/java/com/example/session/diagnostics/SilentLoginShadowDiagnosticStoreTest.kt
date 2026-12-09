package com.example.session.diagnostics

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.KartiApplication
import com.example.data.local.LastCardByProviderStore
import com.example.session.LoginAttempt
import com.example.session.LoginAttemptState
import com.example.session.LoginFailureReason
import com.example.session.LoginMode
import com.example.session.LoginVerificationEvidence
import com.example.session.NetworkDiscoverySource
import com.example.session.SensitiveCardCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SilentLoginShadowDiagnosticStoreTest {

    private lateinit var app: KartiApplication

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.silentLoginShadowDiagnosticStore.clear()
        app.shadowDiagnosticStore.clear()
        LastCardDiagnosticStore.resetInstanceForTesting()
        app.getSharedPreferences(SilentLoginShadowDiagnosticStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    private fun sampleEvent(
        timestamp: Long,
        index: Int,
        type: SilentLoginShadowEventType = SilentLoginShadowEventType.LOADING_PORTAL
    ): SilentLoginShadowEvent = SilentLoginShadowEvent(
        timestamp = timestamp,
        eventType = type,
        shortAttemptId = "a$index",
        shortSessionId = "s$index",
        ssid = "FADHA.NET_$index",
        providerKey = "FADHA",
        loginMode = LoginMode.SILENT.name,
        state = LoginAttemptState.LOADING_PORTAL.name,
        portalHost = "c.net",
        maskedCardCode = "5011••26"
    )

    @Test
    fun `retains 100 events max and drops oldest first when 101 events are recorded`() {
        val fixedNow = TimeUnit.HOURS.toMillis(48)
        val store = SilentLoginShadowDiagnosticStore(timeProvider = { fixedNow })

        for (i in 1..101) {
            store.recordEvent(sampleEvent(timestamp = fixedNow + i, index = i))
        }

        val current = store.events.value
        assertEquals(100, current.size)
        assertFalse(current.any { it.shortAttemptId == "a1" })
        assertEquals("a2", current.first().shortAttemptId)
        assertEquals("a101", current.last().shortAttemptId)
    }

    @Test
    fun `prunes events older than 24 hours`() {
        var now = TimeUnit.HOURS.toMillis(48)
        val store = SilentLoginShadowDiagnosticStore(timeProvider = { now })

        store.recordEvent(sampleEvent(timestamp = now - TimeUnit.HOURS.toMillis(25), index = 1))
        assertTrue(store.events.value.isEmpty())

        store.recordEvent(sampleEvent(timestamp = now, index = 2))
        assertEquals(1, store.events.value.size)

        now += TimeUnit.HOURS.toMillis(24) + 1L
        val remaining = store.pruneExpired()
        assertTrue(remaining.isEmpty())
    }

    @Test
    fun `suppresses consecutive semantic duplicates while preserving distinct updates`() {
        val now = TimeUnit.HOURS.toMillis(48)
        val store = SilentLoginShadowDiagnosticStore(timeProvider = { now })

        val ev = sampleEvent(timestamp = now, index = 1)
        assertNotNull(store.recordEvent(ev))
        val dup = store.recordEvent(ev.copy(timestamp = now + 500L))
        assertEquals(null, dup)
        assertEquals(1, store.events.value.size)

        val changed = store.recordEvent(ev.copy(timestamp = now + 900L, state = LoginAttemptState.FORM_DETECTED.name))
        assertNotNull(changed)
        assertEquals(2, store.events.value.size)
    }

    @Test
    fun `persists across store recreation in isolated SharedPreferences`() {
        val now = System.currentTimeMillis()
        val prefs = app.getSharedPreferences(SilentLoginShadowDiagnosticStore.PREFS_NAME, Context.MODE_PRIVATE)
        val persistence = object : SilentLoginShadowDiagnosticStore.Persistence {
            override fun loadRawJson(): String? = prefs.getString("silent_login_shadow_payload", null)
            override fun saveRawJson(rawJson: String) {
                prefs.edit().putString("silent_login_shadow_payload", rawJson).commit()
            }
            override fun clear() {
                prefs.edit().remove("silent_login_shadow_payload").commit()
            }
        }

        val firstStore = SilentLoginShadowDiagnosticStore(
            timeProvider = { now },
            persistence = persistence
        )
        val attempt = LoginAttempt(
            attemptId = "abcdef12-3456",
            sessionId = "sess987654",
            cardCode = SensitiveCardCode.from("50118826"),
            ssid = "FADHA.NET_41",
            providerKey = "FADHA",
            portalHost = "http://c.net/login?user=50118826",
            mode = LoginMode.SILENT,
            startedAt = now - 2_000L,
            submittedAt = now - 1_000L,
            finishedAt = now,
            state = LoginAttemptState.SUCCESS,
            formDetected = true,
            codeFilled = true,
            submitClicked = true,
            movedAwayFromLogin = true,
            internetCheckPassed = true,
            evidences = setOf(LoginVerificationEvidence.STATUS_PAGE_DOM)
        )
        firstStore.updateSnapshotFromAttempt(attempt)
        firstStore.recordEvent(
            SilentLoginShadowEvent(
                timestamp = now,
                eventType = SilentLoginShadowEventType.SUCCESS_OBSERVED,
                shortAttemptId = attempt.attemptId,
                shortSessionId = attempt.sessionId,
                ssid = attempt.ssid,
                providerKey = attempt.providerKey,
                state = attempt.state.name,
                portalHost = attempt.portalHost.orEmpty(),
                maskedCardCode = attempt.maskedCardCode,
                formDetected = true,
                codeFilled = true,
                submitClicked = true,
                movedAwayFromLogin = true,
                internetCheckPassed = true,
                verificationEvidences = listOf("STATUS_PAGE_DOM"),
                finalResult = "SUCCESS"
            ),
            secretCardCode = "50118826"
        )

        val reloadedStore = SilentLoginShadowDiagnosticStore(
            timeProvider = { now + 5_000L },
            persistence = persistence
        )
        assertEquals(1, reloadedStore.events.value.size)
        assertEquals("abcdef", reloadedStore.snapshot.value.shortAttemptId)
        assertEquals("5011••26", reloadedStore.snapshot.value.maskedCardCode)
        assertEquals("c.net", reloadedStore.snapshot.value.portalHost)
        assertFalse(reloadedStore.exportSafeSummary().contains("50118826"))
    }

    @Test
    fun `clear deletes only login attempt diagnostics and keeps network last card and prefs intact`() {
        val now = System.currentTimeMillis()
        val prefs = app.getSharedPreferences(SilentLoginShadowDiagnosticStore.PREFS_NAME, Context.MODE_PRIVATE)
        val store = SilentLoginShadowDiagnosticStore.create(app)
        store.recordEvent(sampleEvent(timestamp = now, index = 1))
        assertEquals(1, store.events.value.size)

        app.shadowDiagnosticStore.recordEvent(
            NetworkSessionShadowDiagnosticEvent(
                timestamp = now,
                eventType = ShadowDiagnosticEventType.AVAILABLE,
                shortSessionId = "s1",
                networkHandle = 100L,
                ssid = "FADHA.NET_41",
                providerKey = "FADHA",
                isWifiConnected = true,
                isSsidMissing = false,
                isCaptive = true,
                isValidated = false,
                discoverySource = NetworkDiscoverySource.NETWORK_CALLBACK,
                sessionChanged = true
            )
        )
        LastCardByProviderStore.saveSuccessfulCard(app, "FADHA.NET_41", "50118826", time = now)

        store.clear()

        assertTrue(store.events.value.isEmpty())
        assertEquals("IDLE", store.snapshot.value.state)
        assertEquals(1, app.shadowDiagnosticStore.events.value.size)
        assertNotNull(LastCardByProviderStore.getLastCardByProvider(app, "FADHA"))
        assertFalse(prefs.contains("last_card_code_FADHA"))
    }

    @Test
    fun `aggressive redaction strips card code cookies queries secrets html base64 and full MAC`() {
        val now = TimeUnit.HOURS.toMillis(48)
        val store = SilentLoginShadowDiagnosticStore(timeProvider = { now })
        val rawCode = "50118826"
        val secretHtml = "<form><input name='password' value='hunter2'/></form>"
        val secretBase64 = "QWxhZGRpbjpvcGVuIHNlc2FtZSBhYmNkZWZnaGlqa2xtbg=="

        store.recordEvent(
            event = SilentLoginShadowEvent(
                timestamp = now,
                eventType = SilentLoginShadowEventType.FAILURE_OBSERVED,
                shortAttemptId = "att-sec",
                shortSessionId = "sess-sec",
                ssid = "FADHA.NET_41",
                providerKey = "FADHA",
                state = LoginAttemptState.FAILURE.name,
                portalHost = "http://c.net/login?username=$rawCode&token=tok_xyz99",
                maskedCardCode = rawCode,
                failureReason = LoginFailureReason.INVALID_CARD.name,
                finalResult = "FAILURE",
                reason = "Cookie: sid=abc123; Set-Cookie: auth=999888777; password=secretPass token=abcSecret " +
                    "code=$rawCode mac=AA:BB:CC:DD:EE:FF $secretHtml $secretBase64"
            ),
            secretCardCode = rawCode
        )

        val ev = store.events.value.single()
        val report = store.exportSafeSummary()

        assertEquals("c.net", ev.portalHost)
        assertEquals("5011••26", ev.maskedCardCode)
        assertTrue(report.contains("5011••26"))
        assertTrue(report.contains("c.net"))

        assertFalse(report.contains(rawCode))
        assertFalse(report.contains("999888777"))
        assertFalse(report.contains("Cookie:", ignoreCase = true))
        assertFalse(report.contains("Set-Cookie:", ignoreCase = true))
        assertFalse(report.contains("username="))
        assertFalse(report.contains("tok_xyz99"))
        assertFalse(report.contains("secretPass"))
        assertFalse(report.contains("abcSecret"))
        assertFalse(report.contains("hunter2"))
        assertFalse(report.contains("<form>"))
        assertFalse(report.contains(secretBase64))
        assertFalse(report.contains("AA:BB:CC:DD:EE:FF", ignoreCase = true))
        assertTrue(report.contains("aa:bb:••:••:ee:ff"))
    }

    @Test
    fun `survives persistence read or write failures without throwing`() {
        val now = TimeUnit.HOURS.toMillis(48)
        val brokenPersistence = object : SilentLoginShadowDiagnosticStore.Persistence {
            override fun loadRawJson(): String? = error("disk read error")
            override fun saveRawJson(rawJson: String) = error("disk full")
            override fun clear() = error("disk locked")
        }

        val store = SilentLoginShadowDiagnosticStore(
            timeProvider = { now },
            persistence = brokenPersistence
        )
        val recorded = store.recordEvent(sampleEvent(timestamp = now, index = 1))
        assertNotNull(recorded)
        assertEquals(1, store.events.value.size)

        store.clear()
        assertTrue(store.events.value.isEmpty())
    }
}
