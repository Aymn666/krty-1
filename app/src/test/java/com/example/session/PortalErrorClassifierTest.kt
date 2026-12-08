package com.example.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PortalErrorClassifierTest {

    @Test
    fun `classifies english and arabic mikrotik errors accurately`() {
        val cases = listOf(
            "no more sessions are allowed for user voucher-x" to LoginFailureReason.ALREADY_IN_USE,
            "هذا الكرت مستخدم في جهاز آخر" to LoginFailureReason.ALREADY_IN_USE,
            "account has expired" to LoginFailureReason.EXPIRED_CARD,
            "انتهت صلاحية هذا الحساب" to LoginFailureReason.EXPIRED_CARD,
            "uptime limit reached" to LoginFailureReason.TIME_EXHAUSTED,
            "انتهى الوقت المحدد للكرت" to LoginFailureReason.TIME_EXHAUSTED,
            "traffic limit reached" to LoginFailureReason.NO_BALANCE,
            "انتهى الرصيد الخاص بالباقة" to LoginFailureReason.NO_BALANCE,
            "invalid username or password" to LoginFailureReason.INVALID_CARD,
            "رقم الكرت غير صحيح أو غير مسجل" to LoginFailureReason.INVALID_CARD,
            "net::ERR_CONNECTION_TIMED_OUT timeout" to LoginFailureReason.TIMEOUT,
            "net::ERR_NAME_NOT_RESOLVED" to LoginFailureReason.PORTAL_UNREACHABLE,
            "connected without internet" to LoginFailureReason.CONNECTED_NO_INTERNET,
            "unverified login response" to LoginFailureReason.UNVERIFIED_AFTER_SUBMIT,
            "some unfamiliar gateway error" to LoginFailureReason.UNKNOWN
        )

        for ((message, expected) in cases) {
            val classified = PortalErrorClassifier.classifyPortalError(message)
            assertEquals("Failed for: $message", expected, classified.reason)
            assertTrue(classified.userMessage.isNotBlank())
        }
    }

    @Test
    fun `sanitizes raw card code out of portal error message`() {
        val rawSample = "9988776655"
        val sensitive = SensitiveCardCode.from(rawSample)
        val classified = PortalErrorClassifier.classifyPortalError(
            rawMessage = "invalid username or password for user $rawSample",
            cardCodeToRedact = sensitive
        )

        assertEquals(LoginFailureReason.INVALID_CARD, classified.reason)
        assertFalse(classified.sanitizedRawMessage.contains(rawSample))
        assertTrue(classified.sanitizedRawMessage.contains("9988••55"))
        assertFalse(classified.toString().contains(rawSample))
    }

    @Test
    fun `classifyFailure preserves explicit reason and refines UNKNOWN from raw text`() {
        val preserved = PortalErrorClassifier.classifyFailure(
            explicitReason = LoginFailureReason.FORM_NOT_FOUND,
            rawPortalMessage = "timeout waiting for DOM"
        )
        assertEquals(LoginFailureReason.FORM_NOT_FOUND, preserved.reason)

        val refined = PortalErrorClassifier.classifyFailure(
            explicitReason = LoginFailureReason.UNKNOWN,
            rawPortalMessage = "انتهى الرصيد"
        )
        assertEquals(LoginFailureReason.NO_BALANCE, refined.reason)
    }
}
