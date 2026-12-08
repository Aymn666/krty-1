package com.example.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginAttemptStateTest {

    @Test
    fun `terminal states cannot transition to any state`() {
        val terminals = listOf(
            LoginAttemptState.SUCCESS,
            LoginAttemptState.FAILURE,
            LoginAttemptState.CANCELLED
        )
        for (terminal in terminals) {
            assertTrue(terminal.isTerminal)
            assertFalse(terminal.isActive)
            for (target in LoginAttemptState.entries) {
                assertFalse(
                    "$terminal should not transition to $target",
                    terminal.canTransitionTo(target)
                )
            }
        }
    }

    @Test
    fun `filling or submitting cannot transition directly to success without verifying`() {
        assertFalse(LoginAttemptState.IDLE.canTransitionTo(LoginAttemptState.SUCCESS))
        assertFalse(LoginAttemptState.PREPARING.canTransitionTo(LoginAttemptState.SUCCESS))
        assertFalse(LoginAttemptState.LOADING_PORTAL.canTransitionTo(LoginAttemptState.SUCCESS))
        assertFalse(LoginAttemptState.FORM_DETECTED.canTransitionTo(LoginAttemptState.SUCCESS))
        assertFalse(LoginAttemptState.SUBMITTING.canTransitionTo(LoginAttemptState.SUCCESS))
        assertTrue(LoginAttemptState.VERIFYING.canTransitionTo(LoginAttemptState.SUCCESS))
    }

    @Test
    fun `standard silent login progression is valid`() {
        assertTrue(LoginAttemptState.IDLE.canTransitionTo(LoginAttemptState.PREPARING))
        assertTrue(LoginAttemptState.PREPARING.canTransitionTo(LoginAttemptState.LOADING_PORTAL))
        assertTrue(LoginAttemptState.LOADING_PORTAL.canTransitionTo(LoginAttemptState.FORM_DETECTED))
        assertTrue(LoginAttemptState.FORM_DETECTED.canTransitionTo(LoginAttemptState.SUBMITTING))
        assertTrue(LoginAttemptState.SUBMITTING.canTransitionTo(LoginAttemptState.VERIFYING))
        assertTrue(LoginAttemptState.VERIFYING.canTransitionTo(LoginAttemptState.SUCCESS))
    }

    @Test
    fun `needs user action supports recovery back to verifying failure or cancel`() {
        assertTrue(LoginAttemptState.SUBMITTING.canTransitionTo(LoginAttemptState.NEEDS_USER_ACTION))
        assertTrue(LoginAttemptState.NEEDS_USER_ACTION.canTransitionTo(LoginAttemptState.VERIFYING))
        assertTrue(LoginAttemptState.NEEDS_USER_ACTION.canTransitionTo(LoginAttemptState.SUCCESS))
        assertTrue(LoginAttemptState.NEEDS_USER_ACTION.canTransitionTo(LoginAttemptState.FAILURE))
        assertTrue(LoginAttemptState.NEEDS_USER_ACTION.canTransitionTo(LoginAttemptState.CANCELLED))
    }
}
