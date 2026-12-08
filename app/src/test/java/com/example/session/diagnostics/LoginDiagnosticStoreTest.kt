package com.example.session.diagnostics

import com.example.session.LoginAttempt
import com.example.session.LoginAttemptState
import com.example.session.LoginFailureReason
import com.example.session.LoginMode
import com.example.session.SensitiveCardCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class LoginDiagnosticStoreTest {

    @Test
    fun `redacts raw card code and url query parameters`() {
        val rawSample = "9988776655"
        val store = LoginDiagnosticStore(
            timeProvider = { 5_000L }
        )
        val attempt = LoginAttempt(
            attemptId = "att-1",
            sessionId = "sess-1",
            cardCode = SensitiveCardCode.from(rawSample),
            ssid = "FADHA.NET_40",
            providerKey = "FADHA",
            portalHost = "http://10.0.0.1/login?username=$rawSample&token=secret123",
            mode = LoginMode.SILENT,
            startedAt = 4_000L,
            finishedAt = 5_000L,
            state = LoginAttemptState.FAILURE,
            failureReason = LoginFailureReason.INVALID_CARD,
            formDetected = true,
            codeFilled = true,
            submitClicked = true
        )

        val recorded = store.record(
            attempt = attempt,
            userMessage = "فشل الدخول للكرت $rawSample"
        )

        assertEquals("10.0.0.1", recorded.portalHost)
        assertEquals("9988••55", recorded.maskedCardCode)
        assertFalse(recorded.userMessage.orEmpty().contains(rawSample))
        assertTrue(recorded.userMessage.orEmpty().contains("9988••55"))
        assertFalse(recorded.toString().contains(rawSample))

        val summary = store.exportSafeSummary()
        assertFalse(summary.contains(rawSample))
        assertFalse(summary.contains("secret123"))
        assertTrue(summary.contains("9988••55"))
        assertTrue(summary.contains("10.0.0.1"))
    }

    @Test
    fun `enforces maxEntries circular buffer and retention pruning`() {
        val now = TimeUnit.DAYS.toMillis(10)
        val store = LoginDiagnosticStore(
            maxEntries = 3,
            retentionMs = TimeUnit.DAYS.toMillis(7),
            timeProvider = { now }
        )

        // Add one old event outside 7-day window
        store.recordEvent(
            LoginDiagnosticEvent(
                attemptId = "old",
                sessionId = "s-old",
                timestamp = now - TimeUnit.DAYS.toMillis(8),
                providerKey = "FADHA",
                ssid = "FADHA_1",
                mode = LoginMode.SILENT,
                finalState = LoginAttemptState.FAILURE,
                formDetected = false,
                codeFilled = false,
                submitClicked = false,
                movedAwayFromLogin = false,
                maskedCardCode = "1111••11"
            )
        )
        assertEquals(0, store.events.value.size)

        // Add 5 fresh events -> capped to newest 3
        for (i in 1..5) {
            store.recordEvent(
                LoginDiagnosticEvent(
                    attemptId = "att-$i",
                    sessionId = "sess-$i",
                    timestamp = now + i,
                    providerKey = "FADHA",
                    ssid = "FADHA_$i",
                    mode = LoginMode.SILENT,
                    finalState = LoginAttemptState.SUCCESS,
                    formDetected = true,
                    codeFilled = true,
                    submitClicked = true,
                    movedAwayFromLogin = true,
                    maskedCardCode = "5011••0$i"
                )
            )
        }

        val current = store.events.value
        assertEquals(3, current.size)
        assertEquals(listOf("att-3", "att-4", "att-5"), current.map { it.attemptId })
    }

    @Test
    fun `default store capacity keeps last 100 events when 101 events are recorded`() {
        val fixedNow = TimeUnit.DAYS.toMillis(30)
        val store = LoginDiagnosticStore(
            timeProvider = { fixedNow }
        )

        for (i in 1..101) {
            store.recordEvent(
                LoginDiagnosticEvent(
                    attemptId = "att-$i",
                    sessionId = "sess-$i",
                    timestamp = fixedNow + i,
                    providerKey = "FADHA",
                    ssid = "FADHA_$i",
                    mode = LoginMode.SILENT,
                    finalState = LoginAttemptState.SUCCESS,
                    formDetected = true,
                    codeFilled = true,
                    submitClicked = true,
                    movedAwayFromLogin = true,
                    maskedCardCode = "9988••55"
                )
            )
        }

        val current = store.events.value
        assertEquals(100, current.size)
        assertFalse(current.any { it.attemptId == "att-1" })
        assertEquals((2..101).map { "att-$it" }, current.map { it.attemptId })
    }
}
