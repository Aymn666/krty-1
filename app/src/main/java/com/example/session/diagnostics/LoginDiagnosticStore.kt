package com.example.session.diagnostics

import com.example.session.CardCodeRedactor
import com.example.session.LoginAttempt
import com.example.session.LoginResult
import com.example.session.SensitiveCardCode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * In-memory bounded circular diagnostic buffer with time-based retention and strict redaction.
 * Keeps up to [maxEntries] sanitized [LoginDiagnosticEvent] items within [retentionMs].
 */
class LoginDiagnosticStore(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val retentionMs: Long = DEFAULT_RETENTION_MS,
    private val timeProvider: () -> Long = { System.currentTimeMillis() },
    private val cardMasker: (String) -> String = CardCodeRedactor::mask
) {
    init {
        require(maxEntries > 0) { "maxEntries must be > 0" }
        require(retentionMs > 0L) { "retentionMs must be > 0" }
    }

    private val lock = Any()
    private val _events = MutableStateFlow<List<LoginDiagnosticEvent>>(emptyList())
    val events: StateFlow<List<LoginDiagnosticEvent>> = _events.asStateFlow()

    fun record(attempt: LoginAttempt, userMessage: String? = null): LoginDiagnosticEvent {
        val resolvedMessage = userMessage ?: when (val result = attempt.result) {
            is LoginResult.Failure -> result.userMessage
            is LoginResult.NeedsUserAction -> result.userMessage
            else -> null
        }

        val redactedMessage = redactCardCode(resolvedMessage, attempt.cardCode)
        val safeMasked = attempt.maskedCardCode

        val event = LoginDiagnosticEvent(
            attemptId = attempt.attemptId,
            sessionId = attempt.sessionId,
            timestamp = attempt.finishedAt ?: timeProvider(),
            providerKey = attempt.providerKey,
            ssid = attempt.ssid,
            portalHost = sanitizePortalHost(attempt.portalHost),
            mode = attempt.mode,
            finalState = attempt.state,
            formDetected = attempt.formDetected,
            codeFilled = attempt.codeFilled,
            submitClicked = attempt.submitClicked,
            movedAwayFromLogin = attempt.movedAwayFromLogin,
            internetCheckPassed = attempt.internetCheckPassed,
            failureReason = attempt.failureReason,
            userMessage = redactedMessage,
            maskedCardCode = safeMasked,
            alreadyAuthenticated = attempt.alreadyAuthenticated,
            shouldSaveLastCard = attempt.shouldSaveLastCard
        )
        return recordEvent(event)
    }

    fun recordEvent(event: LoginDiagnosticEvent): LoginDiagnosticEvent {
        val sanitized = event.copy(
            portalHost = sanitizePortalHost(event.portalHost),
            maskedCardCode = cardMasker(event.maskedCardCode),
            userMessage = event.userMessage?.trim()?.takeIf { it.isNotBlank() }
        )
        synchronized(lock) {
            val now = timeProvider()
            val cutoff = now - retentionMs
            val retained = (_events.value + sanitized)
                .filter { it.timestamp >= cutoff }
            val bounded = if (retained.size > maxEntries) {
                retained.takeLast(maxEntries)
            } else {
                retained
            }
            _events.value = bounded
        }
        return sanitized
    }

    fun exportSafeSummary(): String {
        val snapshot = _events.value
        if (snapshot.isEmpty()) return "No login diagnostics recorded."
        return snapshot.joinToString(separator = "\n") { event ->
            buildString {
                append("[")
                append(event.timestamp)
                append("] ")
                append(event.mode.name)
                append(" -> ")
                append(event.finalState.name)
                if (event.failureReason != null) {
                    append(" (")
                    append(event.failureReason.name)
                    append(")")
                }
                append(" ssid=")
                append(event.ssid.ifBlank { "-" })
                append(" provider=")
                append(event.providerKey.ifBlank { "-" })
                append(" host=")
                append(event.portalHost ?: "-")
                append(" card=")
                append(event.maskedCardCode.ifBlank { "-" })
                append(" form=")
                append(event.formDetected)
                append(" filled=")
                append(event.codeFilled)
                append(" submit=")
                append(event.submitClicked)
                append(" moved=")
                append(event.movedAwayFromLogin)
                append(" netOk=")
                append(event.internetCheckPassed?.toString() ?: "-")
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            _events.value = emptyList()
        }
    }

    private fun redactCardCode(message: String?, sensitiveCardCode: SensitiveCardCode): String? {
        val cleanMsg = message?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return sensitiveCardCode.redactIn(cleanMsg, cardMasker)
    }

    private fun sanitizePortalHost(rawHostOrUrl: String?): String? {
        val trimmed = rawHostOrUrl?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val noQueryOrFragment = trimmed.substringBefore('?').substringBefore('#')
        if (noQueryOrFragment.contains("://")) {
            val parsedHost = runCatching { URI(noQueryOrFragment).host }.getOrNull()
            if (!parsedHost.isNullOrBlank()) return parsedHost
        }
        return noQueryOrFragment
            .substringAfter("://")
            .substringBefore('/')
            .trim()
            .takeIf { it.isNotBlank() }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 100
        val DEFAULT_RETENTION_MS: Long = TimeUnit.DAYS.toMillis(7)
    }
}
