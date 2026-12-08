package com.example.session

import com.example.session.diagnostics.LoginDiagnosticEvent
import com.example.session.diagnostics.LoginDiagnosticStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SensitiveCardCodeAndRedactionTest {

    @Test
    fun `masks short and standard card codes accurately`() {
        assertEquals("5011••26", CardCodeRedactor.mask("5011367226"))
        assertEquals("1•••5", CardCodeRedactor.mask("12345"))
        assertEquals("1••4", CardCodeRedactor.mask("1234"))
        assertEquals("1•3", CardCodeRedactor.mask("123"))
        assertEquals("••", CardCodeRedactor.mask("12"))
        assertEquals("•", CardCodeRedactor.mask("1"))

        assertEquals("5011••26", SensitiveCardCode.from("5011367226").masked)
        assertEquals("1•••5", SensitiveCardCode.from("12345").masked)
        assertEquals("1•3", SensitiveCardCode.from("123").masked)
        assertEquals("••", SensitiveCardCode.from("12").masked)
        assertEquals("•", SensitiveCardCode.from("1").masked)
    }

    @Test
    fun `empty or whitespace card code is rejected without leaking raw value in exception`() {
        val blankInputs = listOf("", "   ", "\t\n")
        for (input in blankInputs) {
            var thrown: IllegalArgumentException? = null
            try {
                SensitiveCardCode.from(input)
            } catch (ex: IllegalArgumentException) {
                thrown = ex
            }
            assertTrue("Expected IllegalArgumentException for blank input", thrown != null)
            assertTrue(thrown!!.message.orEmpty().contains("blank", ignoreCase = true))
        }
    }

    @Test
    fun `raw card code never appears in toString results diagnostics or exceptions`() {
        val rawSample = "9988776655"
        val sensitive = SensitiveCardCode.from(rawSample)

        assertEquals("9988••55", sensitive.masked)
        assertEquals("9988••55", sensitive.toString())
        assertFalse(sensitive.toString().contains(rawSample))

        val session = NetworkSession(
            sessionId = "sess-safe",
            ssid = "FADHA.NET_40",
            providerKey = "FADHA",
            isWifiConnected = true,
            isCaptive = true
        )
        val manager = LoginAttemptManager(
            timeProvider = { 5_000L },
            attemptIdGenerator = { "att-safe-1" }
        )

        val started = manager.startAttempt(
            session = session,
            cardCode = rawSample,
            mode = LoginMode.SILENT
        ) as StartAttemptResult.Started

        assertEquals("9988••55", started.attempt.maskedCardCode)
        assertFalse(started.toString().contains(rawSample))
        assertFalse(started.attempt.toString().contains(rawSample))
        assertTrue(started.attempt.toString().contains("9988••55"))

        val rejected = manager.startAttempt(
            session = session,
            cardCode = rawSample,
            mode = LoginMode.SILENT
        ) as StartAttemptResult.Rejected
        assertFalse(rejected.toString().contains(rawSample))

        val classified = PortalErrorClassifier.classifyPortalError(
            rawMessage = "invalid username or password for user $rawSample",
            cardCodeToRedact = sensitive
        )
        assertFalse(classified.sanitizedRawMessage.contains(rawSample))
        assertFalse(classified.userMessage.contains(rawSample))
        assertFalse(classified.toString().contains(rawSample))

        manager.markLoadingPortal(started.attempt.attemptId)
        manager.markFormDetected(started.attempt.attemptId)
        manager.markSubmitting(started.attempt.attemptId)
        manager.markVerifying(started.attempt.attemptId)
        manager.completeFailure(
            attemptId = started.attempt.attemptId,
            reason = LoginFailureReason.INVALID_CARD,
            rawPortalMessage = "invalid voucher $rawSample",
            userMessage = "فشل الكرت $rawSample"
        )

        val finished = manager.currentAttempt.value!!
        assertFalse(finished.toString().contains(rawSample))
        assertFalse(finished.result.toString().contains(rawSample))

        val event: LoginDiagnosticEvent = manager.diagnosticStore.events.value.single()
        assertEquals("9988••55", event.maskedCardCode)
        assertFalse(event.toString().contains(rawSample))
        assertFalse(manager.diagnosticStore.exportSafeSummary().contains(rawSample))

        var emptyEvidenceError: IllegalArgumentException? = null
        try {
            LoginResult.Success(
                maskedCardCode = sensitive.masked,
                ssid = session.ssid,
                providerKey = session.providerKey,
                evidences = emptySet()
            )
        } catch (ex: IllegalArgumentException) {
            emptyEvidenceError = ex
        }
        assertTrue(emptyEvidenceError != null)
        assertFalse(emptyEvidenceError!!.message.orEmpty().contains(rawSample))
        assertEquals(rawSample, sensitive.revealForSubmission())
        assertTrue(LoginDiagnosticStore.DEFAULT_MAX_ENTRIES == 100)
    }
}
