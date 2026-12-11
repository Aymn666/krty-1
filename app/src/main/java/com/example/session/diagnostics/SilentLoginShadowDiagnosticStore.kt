package com.example.session.diagnostics

import android.content.Context
import android.content.SharedPreferences
import com.example.session.CardCodeRedactor
import com.example.session.LoginAttempt
import com.example.session.NetworkIdentityNormalizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Independent, redacted, persistent circular diagnostic store for Silent Login Shadow Mode.
 *
 * Isolation & safety guarantees:
 * - Persists strictly to `karti_login_attempt_diagnostics` (SharedPreferences).
 * - Never modifies or deletes Room card history, `karti_bubble_fast_prefs`,
 *   `karti_shadow_diagnostics`, or `karti_last_card_diagnostics`.
 * - Retains at most [maxEntries] (default 100) events within [retentionMs] (default 24 hours).
 * - Never blocks callers if persistence throws; writes run asynchronously off the main thread.
 * - Redacts raw card codes, cookies, Set-Cookie headers, passwords, tokens, secrets, DOM/HTML,
 *   Base64 payloads, URL paths/query parameters, full MAC/BSSID addresses, and 6+ digit numbers.
 */
class SilentLoginShadowDiagnosticStore(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val retentionMs: Long = DEFAULT_RETENTION_MS,
    private val timeProvider: () -> Long = { System.currentTimeMillis() },
    private val persistence: Persistence? = null,
    private val backgroundExecutor: ExecutorService? = null
) {
    interface Persistence {
        fun loadRawJson(): String?
        fun saveRawJson(rawJson: String)
        fun clear()
    }

    init {
        require(maxEntries > 0) { "maxEntries must be > 0" }
        require(retentionMs > 0L) { "retentionMs must be > 0" }
    }

    private val lock = Any()
    private val _events = MutableStateFlow<List<SilentLoginShadowEvent>>(emptyList())
    val events: StateFlow<List<SilentLoginShadowEvent>> = _events.asStateFlow()

    private val _snapshot = MutableStateFlow(SilentLoginShadowSnapshot())
    val snapshot: StateFlow<SilentLoginShadowSnapshot> = _snapshot.asStateFlow()

    init {
        loadFromPersistenceSafely()
    }

    fun updateSnapshotFromAttempt(
        attempt: LoginAttempt,
        finalResultOverride: String? = null,
        isWeakEvidenceSuccess: Boolean = false,
        evidencesOverride: List<String>? = null,
        reasonOverride: String? = null,
        saveLastCardResultOverride: String? = null,
        finalSideEffectsExecutedOverride: Boolean? = null
    ) {
        val currentEventsSnapshot: List<SilentLoginShadowEvent>
        val updatedSnapshot: SilentLoginShadowSnapshot
        synchronized(lock) {
            val prev = _snapshot.value
            val shortAttempt = shortenId(attempt.attemptId)
            val isNewAttempt = shortAttempt != "-" && shortAttempt != prev.shortAttemptId
            val isResetState = attempt.state == com.example.session.LoginAttemptState.PREPARING ||
                attempt.state == com.example.session.LoginAttemptState.IDLE
            val isControlled = isControlledMode(attempt.mode.name)

            val safeHost = sanitizePortalHost(attempt.portalHost)
            val safeMasked = ensureMaskedCardCode(attempt.maskedCardCode)
            val safeResult = finalResultOverride?.let { sanitizeText(it, secretCardCode = null) }
                ?: resolveFinalResultLabel(attempt, isWeakEvidenceSuccess)
            val safeEvidences = (evidencesOverride ?: attempt.evidences.map { it.name })
                .map { sanitizeText(it, secretCardCode = null) }
                .filter { it.isNotBlank() }
                .distinct()
            val safeReason = reasonOverride?.let { sanitizeText(it, secretCardCode = null) }
                ?: resolveSnapshotReason(attempt)

            val baseSaveResult = if (isNewAttempt || isResetState) "-" else prev.saveLastCardResult
            val resolvedSaveResult = saveLastCardResultOverride?.trim()?.takeIf { it.isNotBlank() }
                ?: when {
                    attempt.state == com.example.session.LoginAttemptState.ALREADY_AUTHENTICATED ||
                        attempt.state == com.example.session.LoginAttemptState.FAILURE ||
                        attempt.state == com.example.session.LoginAttemptState.CANCELLED -> {
                        if (baseSaveResult == "-") "SKIPPED" else baseSaveResult
                    }
                    else -> baseSaveResult
                }

            updatedSnapshot = SilentLoginShadowSnapshot(
                monitoringMode = if (isControlled) "Official Control" else "Shadow Mode",
                controlsLogin = isControlled,
                officialResultSource = if (isControlled) "LoginAttemptManager" else "Legacy Preview",
                shortAttemptId = shortAttempt,
                shortSessionId = shortenId(attempt.sessionId),
                ssid = sanitizeSsid(attempt.ssid),
                providerKey = sanitizeProvider(attempt.providerKey),
                loginMode = attempt.mode.name,
                state = attempt.state.name,
                portalHost = safeHost,
                startedAtMs = attempt.startedAt,
                submittedAtMs = attempt.submittedAt ?: 0L,
                finishedAtMs = attempt.finishedAt ?: 0L,
                formDetected = attempt.formDetected,
                codeFilled = attempt.codeFilled,
                submitClicked = attempt.submitClicked,
                movedAwayFromLogin = attempt.movedAwayFromLogin,
                internetCheckPassed = attempt.internetCheckPassed,
                verificationEvidences = safeEvidences,
                failureReason = attempt.failureReason?.name.orEmpty(),
                finalResult = safeResult,
                maskedCardCode = safeMasked,
                isWeakEvidenceSuccess = isWeakEvidenceSuccess,
                balanceSummary = if (isNewAttempt || isResetState) "" else prev.balanceSummary,
                balanceSource = if (isNewAttempt || isResetState) "-" else prev.balanceSource,
                saveLastCardResult = resolvedSaveResult,
                finalSideEffectsExecuted = finalSideEffectsExecutedOverride
                    ?: if (isNewAttempt || isResetState) false else prev.finalSideEffectsExecuted,
                duplicateTerminalCallbacksIgnored = if (isNewAttempt || isResetState) {
                    0
                } else {
                    prev.duplicateTerminalCallbacksIgnored
                },
                lastUpdatedAtMs = timeProvider(),
                alreadyAuthenticated = attempt.alreadyAuthenticated,
                shouldSaveLastCard = attempt.shouldSaveLastCard,
                reason = safeReason
            )
            _snapshot.value = updatedSnapshot
            currentEventsSnapshot = _events.value
        }
        scheduleSave(currentEventsSnapshot, updatedSnapshot)
    }

    fun recordLastCardSaveResult(
        attemptId: String,
        result: String
    ) {
        val cleanResult = result.trim().uppercase(Locale.ROOT).takeIf {
            it == "SUCCESS" || it == "SKIPPED" || it == "FAILED"
        } ?: return
        val currentEventsSnapshot: List<SilentLoginShadowEvent>
        val updatedSnapshot: SilentLoginShadowSnapshot
        synchronized(lock) {
            val prev = _snapshot.value
            val shortAttempt = shortenId(attemptId)
            if (shortAttempt != "-" && prev.shortAttemptId != "-" && shortAttempt != prev.shortAttemptId) {
                return
            }
            updatedSnapshot = prev.copy(
                saveLastCardResult = cleanResult,
                lastUpdatedAtMs = timeProvider()
            )
            _snapshot.value = updatedSnapshot
            currentEventsSnapshot = _events.value
        }
        scheduleSave(currentEventsSnapshot, updatedSnapshot)
    }

    fun recordSideEffectsExecuted(attemptId: String) {
        val currentEventsSnapshot: List<SilentLoginShadowEvent>
        val updatedSnapshot: SilentLoginShadowSnapshot
        synchronized(lock) {
            val prev = _snapshot.value
            val shortAttempt = shortenId(attemptId)
            if (shortAttempt != "-" && prev.shortAttemptId != "-" && shortAttempt != prev.shortAttemptId) {
                return
            }
            updatedSnapshot = prev.copy(
                finalSideEffectsExecuted = true,
                lastUpdatedAtMs = timeProvider()
            )
            _snapshot.value = updatedSnapshot
            currentEventsSnapshot = _events.value
        }
        scheduleSave(currentEventsSnapshot, updatedSnapshot)
    }

    fun recordDuplicateTerminalCallbackIgnored(attemptId: String) {
        val currentEventsSnapshot: List<SilentLoginShadowEvent>
        val updatedSnapshot: SilentLoginShadowSnapshot
        synchronized(lock) {
            val prev = _snapshot.value
            val shortAttempt = shortenId(attemptId)
            if (shortAttempt != "-" && prev.shortAttemptId != "-" && shortAttempt != prev.shortAttemptId) {
                return
            }
            updatedSnapshot = prev.copy(
                duplicateTerminalCallbacksIgnored = prev.duplicateTerminalCallbacksIgnored + 1,
                lastUpdatedAtMs = timeProvider()
            )
            _snapshot.value = updatedSnapshot
            currentEventsSnapshot = _events.value
        }
        scheduleSave(currentEventsSnapshot, updatedSnapshot)
    }

    fun recordBalanceObservation(
        balanceText: String,
        timeLeftText: String,
        loginMode: String = "SILENT",
        attemptId: String = "-",
        sessionId: String = "-",
        ssid: String = "",
        providerKey: String = "",
        portalHost: String = "",
        cardCodeToRedact: String = "",
        notAvailableReason: String = REASON_PAGE_LACKS_BALANCE_FIELDS
    ): SilentLoginShadowEvent? {
        val safeSummary = sanitizeBalanceSummary(
            balanceText = balanceText,
            timeLeftText = timeLeftText,
            secretCardCode = cardCodeToRedact
        )
        val hasValidBalance = safeSummary.isNotBlank()
        val sanitizedReason = if (hasValidBalance) {
            null
        } else {
            normalizeNotAvailableReason(notAvailableReason)
        }
        val currentEventsSnapshot: List<SilentLoginShadowEvent>
        val updatedSnapshot: SilentLoginShadowSnapshot
        synchronized(lock) {
            val prev = _snapshot.value
            val effectiveSession = shortenId(sessionId).takeIf { it != "-" } ?: prev.shortSessionId
            val effectiveAttempt = shortenId(attemptId).takeIf { it != "-" } ?: prev.shortAttemptId
            val effectiveSsid = sanitizeSsid(ssid).ifBlank { prev.ssid }
            val effectiveProvider = sanitizeProvider(providerKey).ifBlank { prev.providerKey }
            val effectiveHost = sanitizePortalHost(portalHost).ifBlank { prev.portalHost }
            val effectiveMasked = ensureMaskedCardCode(cardCodeToRedact).ifBlank { prev.maskedCardCode }
            val effectiveMode = sanitizeText(loginMode, cardCodeToRedact).ifBlank { prev.loginMode }
            val isControlled = isControlledMode(effectiveMode)

            updatedSnapshot = prev.copy(
                monitoringMode = if (isControlled) "Official Control" else "Shadow Mode",
                controlsLogin = isControlled,
                officialResultSource = if (isControlled) "LoginAttemptManager" else "Legacy Preview",
                shortAttemptId = effectiveAttempt,
                shortSessionId = effectiveSession,
                ssid = effectiveSsid,
                providerKey = effectiveProvider,
                loginMode = effectiveMode,
                portalHost = effectiveHost,
                maskedCardCode = effectiveMasked,
                balanceSummary = if (hasValidBalance) safeSummary else "",
                balanceSource = if (hasValidBalance) "DOM" else "NONE",
                lastUpdatedAtMs = timeProvider()
            )
            _snapshot.value = updatedSnapshot
            currentEventsSnapshot = _events.value
        }
        scheduleSave(currentEventsSnapshot, updatedSnapshot)

        val snap = _snapshot.value
        return recordEvent(
            event = SilentLoginShadowEvent(
                timestamp = timeProvider(),
                eventType = if (hasValidBalance) {
                    SilentLoginShadowEventType.BALANCE_EXTRACTED
                } else {
                    SilentLoginShadowEventType.BALANCE_NOT_AVAILABLE
                },
                shortAttemptId = snap.shortAttemptId,
                shortSessionId = snap.shortSessionId,
                ssid = snap.ssid,
                providerKey = snap.providerKey,
                loginMode = snap.loginMode,
                state = snap.state,
                portalHost = snap.portalHost,
                maskedCardCode = snap.maskedCardCode,
                formDetected = snap.formDetected,
                codeFilled = snap.codeFilled,
                submitClicked = snap.submitClicked,
                movedAwayFromLogin = snap.movedAwayFromLogin,
                internetCheckPassed = snap.internetCheckPassed,
                verificationEvidences = snap.verificationEvidences,
                failureReason = snap.failureReason.takeIf { it.isNotBlank() },
                finalResult = snap.finalResult.takeIf { it.isNotBlank() },
                reason = sanitizedReason,
                isWeakEvidenceSuccess = snap.isWeakEvidenceSuccess,
                balanceSummary = safeSummary,
                alreadyAuthenticated = snap.alreadyAuthenticated,
                shouldSaveLastCard = snap.shouldSaveLastCard
            ),
            secretCardCode = cardCodeToRedact
        )
    }

    fun recordEvent(
        event: SilentLoginShadowEvent,
        secretCardCode: String? = null
    ): SilentLoginShadowEvent? {
        val sanitized = sanitizeEvent(event, secretCardCode)
        val snapshotToSave: List<SilentLoginShadowEvent>
        val diagSnapshot: SilentLoginShadowSnapshot
        synchronized(lock) {
            val now = timeProvider()
            val cutoff = now - retentionMs
            val active = _events.value.filter { it.timestamp >= cutoff }

            if (sanitized.timestamp < cutoff) {
                _events.value = active
                scheduleSave(active, _snapshot.value)
                return null
            }

            val last = active.lastOrNull()
            if (last != null && isSemanticDuplicate(last, sanitized)) {
                return null
            }

            val combined = active + sanitized
            val bounded = if (combined.size > maxEntries) {
                combined.takeLast(maxEntries)
            } else {
                combined
            }
            _events.value = bounded
            snapshotToSave = bounded
            diagSnapshot = _snapshot.value
        }
        scheduleSave(snapshotToSave, diagSnapshot)
        return sanitized
    }

    fun pruneExpired(): List<SilentLoginShadowEvent> {
        val bounded: List<SilentLoginShadowEvent>
        synchronized(lock) {
            val cutoff = timeProvider() - retentionMs
            bounded = _events.value.filter { it.timestamp >= cutoff }
            if (bounded.size != _events.value.size) {
                _events.value = bounded
                scheduleSave(bounded, _snapshot.value)
            }
        }
        return bounded
    }

    /**
     * Clears ONLY silent login attempt diagnostics (never card history, network session, or last card).
     */
    fun clear() {
        synchronized(lock) {
            _events.value = emptyList()
            _snapshot.value = SilentLoginShadowSnapshot()
        }
        if (persistence != null) {
            runAsyncSafely { persistence.clear() }
        }
    }

    fun exportSafeSummary(): String {
        val currentEvents = pruneExpired()
        val snap = _snapshot.value
        val rawReport = buildString {
            append("=== Karti Silent Login Attempt Shadow Diagnostics ===\n")
            append("[Snapshot]\n")
            append("Monitoring mode=").append(snap.monitoringMode).append('\n')
            append("Controls login=").append(if (snap.controlsLogin) "نعم" else "لا").append('\n')
            append("Official result source=").append(snap.officialResultSource.ifBlank { "-" }).append('\n')
            append("Attempt ID=").append(snap.shortAttemptId.ifBlank { "-" }).append('\n')
            append("Session ID=").append(snap.shortSessionId.ifBlank { "-" }).append('\n')
            append("SSID=").append(snap.ssid.ifBlank { "غير متاح" }).append('\n')
            append("Provider=").append(snap.providerKey.ifBlank { "-" }).append('\n')
            append("Login mode=").append(snap.loginMode.ifBlank { "-" }).append('\n')
            append("State=").append(snap.state.ifBlank { "-" }).append('\n')
            append("Portal host=").append(snap.portalHost.ifBlank { "-" }).append('\n')
            append("Started at=").append(formatTimeOrDash(snap.startedAtMs)).append('\n')
            append("Submitted at=").append(formatTimeOrDash(snap.submittedAtMs)).append('\n')
            append("Finished at=").append(formatTimeOrDash(snap.finishedAtMs)).append('\n')
            append("Form detected=").append(if (snap.formDetected) "نعم" else "لا").append('\n')
            append("Code filled=").append(if (snap.codeFilled) "نعم" else "لا").append('\n')
            append("Submit clicked=").append(if (snap.submitClicked) "نعم" else "لا").append('\n')
            append("Moved away from login=").append(if (snap.movedAwayFromLogin) "نعم" else "لا").append('\n')
            append("Internet check passed=").append(
                when (snap.internetCheckPassed) {
                    true -> "نعم"
                    false -> "لا"
                    null -> "-"
                }
            ).append('\n')
            append("Verification evidence=").append(
                if (snap.verificationEvidences.isEmpty()) "-" else snap.verificationEvidences.joinToString(", ")
            ).append('\n')
            append("Weak evidence success=").append(if (snap.isWeakEvidenceSuccess) "نعم" else "لا").append('\n')
            append("Failure reason=").append(snap.failureReason.ifBlank { "-" }).append('\n')
            append("Final result=").append(snap.finalResult.ifBlank { "-" }).append('\n')
            append("Already authenticated=").append(if (snap.alreadyAuthenticated) "نعم" else "لا").append('\n')
            append("Card submitted=").append(if (snap.submitClicked) "نعم" else "لا").append('\n')
            append("Should save last card=").append(if (snap.shouldSaveLastCard) "نعم" else "لا").append('\n')
            append("Save last card result=").append(snap.saveLastCardResult.ifBlank { "-" }).append('\n')
            append("Balance source=").append(snap.balanceSource.ifBlank { "-" }).append('\n')
            append("Final side effects executed=").append(if (snap.finalSideEffectsExecuted) "نعم" else "لا").append('\n')
            append("Duplicate terminal callbacks ignored=").append(snap.duplicateTerminalCallbacksIgnored).append('\n')
            append("Reason=").append(snap.reason.ifBlank { "-" }).append('\n')
            append("Balance=").append(snap.balanceSummary.ifBlank { "-" }).append('\n')
            append("Card=").append(snap.maskedCardCode.ifBlank { "-" }).append("\n\n")

            append("[Login Attempt Events: ").append(currentEvents.size).append("]\n")
            if (currentEvents.isEmpty()) {
                append("لا توجد أحداث لمحاولات الدخول الصامت بعد.")
            } else {
                currentEvents.asReversed().forEach { ev ->
                    append(formatClockTime(ev.timestamp))
                        .append(" — ")
                        .append(ev.eventType.name)
                        .append('\n')
                    append("  Attempt: ").append(ev.shortAttemptId)
                        .append(" | Session: ").append(ev.shortSessionId)
                        .append(" | Mode: ").append(ev.loginMode.ifBlank { "-" })
                        .append(" | State: ").append(ev.state)
                        .append('\n')
                    if (ev.ssid.isNotBlank()) append("  SSID: ").append(ev.ssid).append('\n')
                    if (ev.providerKey.isNotBlank()) append("  Provider: ").append(ev.providerKey).append('\n')
                    if (ev.portalHost.isNotBlank()) append("  Portal host: ").append(ev.portalHost).append('\n')
                    if (ev.maskedCardCode.isNotBlank()) append("  Card: ").append(ev.maskedCardCode).append('\n')
                    if (ev.balanceSummary.isNotBlank()) append("  Balance: ").append(ev.balanceSummary).append('\n')
                    append("  Flags: form=").append(ev.formDetected)
                        .append(" filled=").append(ev.codeFilled)
                        .append(" submit=").append(ev.submitClicked)
                        .append(" moved=").append(ev.movedAwayFromLogin)
                        .append(" netOk=").append(ev.internetCheckPassed?.toString() ?: "-")
                        .append(" alreadyAuth=").append(ev.alreadyAuthenticated)
                        .append(" saveLast=").append(ev.shouldSaveLastCard)
                        .append('\n')
                    if (ev.verificationEvidences.isNotEmpty()) {
                        append("  Evidence: ").append(ev.verificationEvidences.joinToString(", ")).append('\n')
                    }
                    if (!ev.failureReason.isNullOrBlank()) {
                        append("  Failure reason: ").append(ev.failureReason).append('\n')
                    }
                    if (!ev.finalResult.isNullOrBlank()) {
                        append("  Result: ").append(ev.finalResult).append('\n')
                    }
                    if (ev.isWeakEvidenceSuccess) {
                        append("  Weak evidence: نعم\n")
                    }
                    if (!ev.reason.isNullOrBlank()) {
                        append("  Reason: ").append(ev.reason).append('\n')
                    }
                }
            }
        }
        return defensiveSanitizeReport(rawReport).trimEnd()
    }

    private fun resolveFinalResultLabel(
        attempt: LoginAttempt,
        isWeakEvidenceSuccess: Boolean
    ): String {
        if (isWeakEvidenceSuccess) return "SUCCESS_WITH_WEAK_EVIDENCE"
        return when (attempt.state) {
            com.example.session.LoginAttemptState.SUCCESS -> "SUCCESS"
            com.example.session.LoginAttemptState.ALREADY_AUTHENTICATED -> "ALREADY_AUTHENTICATED"
            com.example.session.LoginAttemptState.FAILURE -> "FAILURE"
            com.example.session.LoginAttemptState.CANCELLED -> "CANCELLED"
            com.example.session.LoginAttemptState.NEEDS_USER_ACTION -> "NEEDS_USER_ACTION"
            else -> if (attempt.isActive) "IN_PROGRESS" else "-"
        }
    }

    private fun resolveSnapshotReason(attempt: LoginAttempt): String {
        return if (attempt.alreadyAuthenticated ||
            attempt.state == com.example.session.LoginAttemptState.ALREADY_AUTHENTICATED
        ) {
            com.example.session.LoginAttemptManager.ALREADY_AUTHENTICATED_REASON_AR
        } else {
            ""
        }
    }

    private fun loadFromPersistenceSafely() {
        val raw = runCatching { persistence?.loadRawJson() }.getOrNull().orEmpty()
        if (raw.isBlank()) return
        runCatching {
            val root = JSONObject(raw)
            val snapObj = root.optJSONObject("snapshot")
            val loadedSnapshot = snapObj?.let(::decodeSnapshot) ?: SilentLoginShadowSnapshot()
            val arr = root.optJSONArray("events") ?: JSONArray()
            val cutoff = timeProvider() - retentionMs
            val parsed = ArrayList<SilentLoginShadowEvent>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val ev = decodeEvent(obj) ?: continue
                if (ev.timestamp >= cutoff) {
                    parsed.add(sanitizeEvent(ev, secretCardCode = null))
                }
            }
            val bounded = if (parsed.size > maxEntries) parsed.takeLast(maxEntries) else parsed
            val isControlled = isControlledMode(loadedSnapshot.loginMode)
            synchronized(lock) {
                _snapshot.value = loadedSnapshot.copy(
                    monitoringMode = if (isControlled) "Official Control" else "Shadow Mode",
                    controlsLogin = isControlled,
                    officialResultSource = if (isControlled) "LoginAttemptManager" else "Legacy Preview"
                )
                _events.value = bounded
            }
        }
    }

    private fun scheduleSave(
        eventsSnapshot: List<SilentLoginShadowEvent>,
        diagSnapshot: SilentLoginShadowSnapshot
    ) {
        if (persistence == null) return
        val eventsCopy = eventsSnapshot.toList()
        runAsyncSafely {
            persistence.saveRawJson(encodePayload(eventsCopy, diagSnapshot))
        }
    }

    private fun runAsyncSafely(block: () -> Unit) {
        val executor = backgroundExecutor
        if (executor != null) {
            runCatching { executor.execute { runCatching { block() } } }
        } else {
            runCatching { block() }
        }
    }

    private fun encodePayload(
        eventsList: List<SilentLoginShadowEvent>,
        diagSnapshot: SilentLoginShadowSnapshot
    ): String {
        val arr = JSONArray()
        for (ev in eventsList) {
            arr.put(
                JSONObject().apply {
                    put("ts", ev.timestamp)
                    put("type", ev.eventType.name)
                    put("aid", ev.shortAttemptId)
                    put("sid", ev.shortSessionId)
                    put("ssid", ev.ssid)
                    put("provider", ev.providerKey)
                    put("mode", ev.loginMode)
                    put("state", ev.state)
                    put("host", ev.portalHost)
                    put("card", ev.maskedCardCode)
                    put("form", ev.formDetected)
                    put("filled", ev.codeFilled)
                    put("submit", ev.submitClicked)
                    put("moved", ev.movedAwayFromLogin)
                    if (ev.internetCheckPassed != null) put("netOk", ev.internetCheckPassed)
                    put("evidences", JSONArray(ev.verificationEvidences))
                    if (!ev.failureReason.isNullOrBlank()) put("fail", ev.failureReason)
                    if (!ev.finalResult.isNullOrBlank()) put("res", ev.finalResult)
                    if (!ev.reason.isNullOrBlank()) put("reason", ev.reason)
                    put("weak", ev.isWeakEvidenceSuccess)
                    if (ev.balanceSummary.isNotBlank()) put("bal", ev.balanceSummary)
                    put("alreadyAuth", ev.alreadyAuthenticated)
                    put("saveLast", ev.shouldSaveLastCard)
                }
            )
        }
        val snapObj = JSONObject().apply {
            put("aid", diagSnapshot.shortAttemptId)
            put("sid", diagSnapshot.shortSessionId)
            put("ssid", diagSnapshot.ssid)
            put("provider", diagSnapshot.providerKey)
            put("mode", diagSnapshot.loginMode)
            put("state", diagSnapshot.state)
            put("host", diagSnapshot.portalHost)
            put("startedAt", diagSnapshot.startedAtMs)
            put("submittedAt", diagSnapshot.submittedAtMs)
            put("finishedAt", diagSnapshot.finishedAtMs)
            put("form", diagSnapshot.formDetected)
            put("filled", diagSnapshot.codeFilled)
            put("submit", diagSnapshot.submitClicked)
            put("moved", diagSnapshot.movedAwayFromLogin)
            if (diagSnapshot.internetCheckPassed != null) put("netOk", diagSnapshot.internetCheckPassed)
            put("evidences", JSONArray(diagSnapshot.verificationEvidences))
            put("fail", diagSnapshot.failureReason)
            put("res", diagSnapshot.finalResult)
            put("card", diagSnapshot.maskedCardCode)
            put("weak", diagSnapshot.isWeakEvidenceSuccess)
            put("bal", diagSnapshot.balanceSummary)
            put("balSrc", diagSnapshot.balanceSource)
            put("saveRes", diagSnapshot.saveLastCardResult)
            put("sideFx", diagSnapshot.finalSideEffectsExecuted)
            put("dupIgn", diagSnapshot.duplicateTerminalCallbacksIgnored)
            put("officialSrc", diagSnapshot.officialResultSource)
            put("updatedAt", diagSnapshot.lastUpdatedAtMs)
            put("alreadyAuth", diagSnapshot.alreadyAuthenticated)
            put("saveLast", diagSnapshot.shouldSaveLastCard)
            if (diagSnapshot.reason.isNotBlank()) put("snapReason", diagSnapshot.reason)
        }
        return JSONObject().apply {
            put("snapshot", snapObj)
            put("events", arr)
        }.toString()
    }

    private fun decodeEvent(obj: JSONObject): SilentLoginShadowEvent? {
        val type = runCatching {
            SilentLoginShadowEventType.valueOf(obj.optString("type", ""))
        }.getOrNull() ?: return null
        val evidencesArr = obj.optJSONArray("evidences")
        val evidences = buildList {
            if (evidencesArr != null) {
                for (i in 0 until evidencesArr.length()) {
                    val v = evidencesArr.optString(i, "")
                    if (v.isNotBlank()) add(v)
                }
            }
        }
        val netOk: Boolean? = if (obj.has("netOk")) obj.optBoolean("netOk") else null
        return SilentLoginShadowEvent(
            timestamp = obj.optLong("ts", 0L),
            eventType = type,
            shortAttemptId = obj.optString("aid", "-"),
            shortSessionId = obj.optString("sid", "-"),
            ssid = obj.optString("ssid", ""),
            providerKey = obj.optString("provider", ""),
            loginMode = obj.optString("mode", "SILENT"),
            state = obj.optString("state", "IDLE"),
            portalHost = obj.optString("host", ""),
            maskedCardCode = obj.optString("card", ""),
            formDetected = obj.optBoolean("form", false),
            codeFilled = obj.optBoolean("filled", false),
            submitClicked = obj.optBoolean("submit", false),
            movedAwayFromLogin = obj.optBoolean("moved", false),
            internetCheckPassed = netOk,
            verificationEvidences = evidences,
            failureReason = obj.optString("fail", "").takeIf { it.isNotBlank() },
            finalResult = obj.optString("res", "").takeIf { it.isNotBlank() },
            reason = obj.optString("reason", "").takeIf { it.isNotBlank() },
            isWeakEvidenceSuccess = obj.optBoolean("weak", false),
            balanceSummary = obj.optString("bal", ""),
            alreadyAuthenticated = obj.optBoolean("alreadyAuth", false),
            shouldSaveLastCard = obj.optBoolean("saveLast", true)
        )
    }

    private fun decodeSnapshot(obj: JSONObject): SilentLoginShadowSnapshot {
        val evidencesArr = obj.optJSONArray("evidences")
        val evidences = buildList {
            if (evidencesArr != null) {
                for (i in 0 until evidencesArr.length()) {
                    val v = evidencesArr.optString(i, "").trim()
                    if (v.isNotBlank()) add(sanitizeText(v, secretCardCode = null))
                }
            }
        }
        val netOk: Boolean? = if (obj.has("netOk")) obj.optBoolean("netOk") else null
        val modeName = sanitizeText(obj.optString("mode", "SILENT"), null)
        val isControlled = isControlledMode(modeName)
        return SilentLoginShadowSnapshot(
            monitoringMode = if (isControlled) "Official Control" else "Shadow Mode",
            controlsLogin = isControlled,
            officialResultSource = sanitizeText(
                obj.optString("officialSrc", if (isControlled) "LoginAttemptManager" else "Legacy Preview"),
                null
            ).ifBlank { if (isControlled) "LoginAttemptManager" else "Legacy Preview" },
            shortAttemptId = shortenId(obj.optString("aid", "-")),
            shortSessionId = shortenId(obj.optString("sid", "-")),
            ssid = sanitizeSsid(obj.optString("ssid", "")),
            providerKey = sanitizeProvider(obj.optString("provider", "")),
            loginMode = modeName,
            state = sanitizeText(obj.optString("state", "IDLE"), null),
            portalHost = sanitizePortalHost(obj.optString("host", "")),
            startedAtMs = obj.optLong("startedAt", 0L),
            submittedAtMs = obj.optLong("submittedAt", 0L),
            finishedAtMs = obj.optLong("finishedAt", 0L),
            formDetected = obj.optBoolean("form", false),
            codeFilled = obj.optBoolean("filled", false),
            submitClicked = obj.optBoolean("submit", false),
            movedAwayFromLogin = obj.optBoolean("moved", false),
            internetCheckPassed = netOk,
            verificationEvidences = evidences,
            failureReason = sanitizeText(obj.optString("fail", ""), null),
            finalResult = sanitizeText(obj.optString("res", ""), null),
            maskedCardCode = ensureMaskedCardCode(obj.optString("card", "")),
            isWeakEvidenceSuccess = obj.optBoolean("weak", false),
            balanceSummary = sanitizeSingleBalanceLine(obj.optString("bal", ""), null),
            balanceSource = sanitizeText(obj.optString("balSrc", "-"), null).ifBlank { "-" },
            saveLastCardResult = sanitizeText(obj.optString("saveRes", "-"), null).ifBlank { "-" },
            finalSideEffectsExecuted = obj.optBoolean("sideFx", false),
            duplicateTerminalCallbacksIgnored = obj.optInt("dupIgn", 0).coerceAtLeast(0),
            lastUpdatedAtMs = obj.optLong("updatedAt", 0L),
            alreadyAuthenticated = obj.optBoolean("alreadyAuth", false),
            shouldSaveLastCard = obj.optBoolean("saveLast", true),
            reason = sanitizeText(obj.optString("snapReason", ""), null)
        )
    }

    private fun isControlledMode(modeName: String): Boolean =
        modeName.trim().equals(com.example.session.LoginMode.SILENT.name, ignoreCase = true)

    private fun sanitizeEvent(
        event: SilentLoginShadowEvent,
        secretCardCode: String?
    ): SilentLoginShadowEvent {
        return event.copy(
            shortAttemptId = shortenId(event.shortAttemptId),
            shortSessionId = shortenId(event.shortSessionId),
            ssid = sanitizeSsid(event.ssid),
            providerKey = sanitizeProvider(event.providerKey),
            loginMode = sanitizeText(event.loginMode, secretCardCode),
            state = sanitizeText(event.state, secretCardCode),
            portalHost = sanitizePortalHost(event.portalHost),
            maskedCardCode = ensureMaskedCardCode(event.maskedCardCode),
            verificationEvidences = event.verificationEvidences
                .map { sanitizeText(it, secretCardCode) }
                .filter { it.isNotBlank() }
                .distinct(),
            failureReason = event.failureReason?.let { sanitizeText(it, secretCardCode) }?.takeIf { it.isNotBlank() },
            finalResult = event.finalResult?.let { sanitizeText(it, secretCardCode) }?.takeIf { it.isNotBlank() },
            reason = event.reason?.let { sanitizeText(it, secretCardCode) }?.takeIf { it.isNotBlank() },
            balanceSummary = sanitizeSingleBalanceLine(event.balanceSummary, secretCardCode)
        )
    }

    private fun isSemanticDuplicate(
        a: SilentLoginShadowEvent,
        b: SilentLoginShadowEvent
    ): Boolean {
        return a.eventType == b.eventType &&
            a.shortAttemptId == b.shortAttemptId &&
            a.shortSessionId == b.shortSessionId &&
            a.ssid == b.ssid &&
            a.providerKey == b.providerKey &&
            a.loginMode == b.loginMode &&
            a.state == b.state &&
            a.portalHost == b.portalHost &&
            a.maskedCardCode == b.maskedCardCode &&
            a.formDetected == b.formDetected &&
            a.codeFilled == b.codeFilled &&
            a.submitClicked == b.submitClicked &&
            a.movedAwayFromLogin == b.movedAwayFromLogin &&
            a.internetCheckPassed == b.internetCheckPassed &&
            a.verificationEvidences == b.verificationEvidences &&
            a.failureReason == b.failureReason &&
            a.finalResult == b.finalResult &&
            a.reason == b.reason &&
            a.isWeakEvidenceSuccess == b.isWeakEvidenceSuccess &&
            a.balanceSummary == b.balanceSummary &&
            a.alreadyAuthenticated == b.alreadyAuthenticated &&
            a.shouldSaveLastCard == b.shouldSaveLastCard
    }

    private class SharedPrefsPersistence(context: Context) : Persistence {
        private val prefs: SharedPreferences = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        override fun loadRawJson(): String? = prefs.getString(KEY_PAYLOAD_JSON, null)

        override fun saveRawJson(rawJson: String) {
            prefs.edit().putString(KEY_PAYLOAD_JSON, rawJson).apply()
        }

        override fun clear() {
            prefs.edit().remove(KEY_PAYLOAD_JSON).apply()
        }
    }

    companion object {
        const val PREFS_NAME = "karti_login_attempt_diagnostics"
        private const val KEY_PAYLOAD_JSON = "silent_login_shadow_payload"
        const val DEFAULT_MAX_ENTRIES: Int = 100
        val DEFAULT_RETENTION_MS: Long = TimeUnit.HOURS.toMillis(24)
        const val REASON_BALANCE_TIMEOUT_OR_PARSE_FAILURE = "timeout_or_parse_failure"
        const val REASON_PAGE_LACKS_BALANCE_FIELDS = "page_lacks_balance_fields"
        private const val MAX_SAFE_BALANCE_LENGTH = 48

        private val ALREADY_MASKED_CODE_REGEX = Regex("^[^•\\s]{1,4}••[^•\\s]{1,2}$")
        private val FULL_MAC_REGEX = Regex("\\b([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}\\b")
        private val HTML_TAG_REGEX = Regex("<[^>]{1,200}>")
        private val URL_WITH_QUERY_OR_PATH_REGEX = Regex("https?://[^\\s]+", RegexOption.IGNORE_CASE)
        private val QUERY_PARAM_REGEX = Regex("\\?[^\\s]+")
        private val COOKIE_HEADER_REGEX = Regex("(set-cookie|cookie)\\s*[:=]\\s*[^\\n,;]+", RegexOption.IGNORE_CASE)
        private val SECRET_KV_REGEX = Regex(
            "(password|passwd|pwd|token|secret|auth|authorization|bearer|session_key|cardcode|voucher|code|github_token|keystore)\\s*[:=]\\s*[^\\s,;\\n]+",
            RegexOption.IGNORE_CASE
        )
        private val BASE64_BLOB_REGEX = Regex("\\b[A-Za-z0-9+/]{28,}={0,2}\\b")
        private val LONG_DIGIT_CODE_REGEX = Regex("(?<!\\d)\\d{6,}(?!\\d)")

        fun shortenId(id: String?): String {
            val clean = id?.trim().orEmpty()
            if (clean.isBlank() || clean == "-") return "-"
            val shortened = clean.take(6)
            return LONG_DIGIT_CODE_REGEX.replace(shortened, "[id]")
        }

        fun ensureMaskedCardCode(raw: String?): String {
            val clean = raw?.trim().orEmpty()
            if (clean.isBlank()) return ""
            if (ALREADY_MASKED_CODE_REGEX.matches(clean)) return clean
            return CardCodeRedactor.mask(clean)
        }

        fun sanitizePortalHost(rawHostOrUrl: String?): String {
            val host = NetworkIdentityNormalizer.extractPortalHostForEvidence(rawHostOrUrl)
            if (host.isBlank()) return ""
            return LONG_DIGIT_CODE_REGEX.replace(host, "[host-redacted]").trim()
        }

        fun sanitizeSsid(rawSsid: String?): String {
            val cleaned = NetworkIdentityNormalizer.cleanSsid(rawSsid)
            return sanitizeText(cleaned, secretCardCode = null)
        }

        fun sanitizeProvider(rawProvider: String?): String {
            val clean = rawProvider?.trim().orEmpty()
            if (clean.isBlank() || NetworkIdentityNormalizer.isPortalUrlOrHost(clean)) return ""
            return sanitizeText(clean, secretCardCode = null).uppercase(Locale.ROOT)
        }

        fun sanitizeBalanceSummary(
            balanceText: String?,
            timeLeftText: String?,
            secretCardCode: String? = null
        ): String {
            val safeBalance = sanitizeSingleBalanceLine(balanceText, secretCardCode)
            val safeTime = sanitizeSingleBalanceLine(timeLeftText, secretCardCode)
            val combined = when {
                safeBalance.isNotBlank() && safeTime.isNotBlank() -> "$safeBalance • $safeTime"
                safeBalance.isNotBlank() -> safeBalance
                safeTime.isNotBlank() -> safeTime
                else -> ""
            }
            return combined.take(MAX_SAFE_BALANCE_LENGTH).trim()
        }

        private fun sanitizeSingleBalanceLine(raw: String?, secretCardCode: String?): String {
            val cleaned = sanitizeText(raw, secretCardCode)
                .replace("[code-redacted]", "")
                .replace("[secret-redacted]", "")
                .replace("[cookie-redacted]", "")
                .replace("[url-redacted]", "")
                .replace("[blob-redacted]", "")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (cleaned.isBlank() || cleaned == "-" || cleaned == "•") return ""
            return cleaned.take(MAX_SAFE_BALANCE_LENGTH).trim()
        }

        private fun normalizeNotAvailableReason(raw: String): String {
            return when (raw.trim()) {
                REASON_BALANCE_TIMEOUT_OR_PARSE_FAILURE -> REASON_BALANCE_TIMEOUT_OR_PARSE_FAILURE
                else -> REASON_PAGE_LACKS_BALANCE_FIELDS
            }
        }

        fun sanitizeText(raw: String?, secretCardCode: String? = null): String {
            var text = raw?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
            if (text.isEmpty()) return ""
            if (!secretCardCode.isNullOrBlank()) {
                text = CardCodeRedactor.redactInText(text, secretCardCode, CardCodeRedactor::mask)
            }
            text = HTML_TAG_REGEX.replace(text, " ")
            text = COOKIE_HEADER_REGEX.replace(text, "[cookie-redacted]")
            text = URL_WITH_QUERY_OR_PATH_REGEX.replace(text) { match ->
                val hostOnly = sanitizePortalHost(match.value)
                if (hostOnly.isNotBlank()) hostOnly else "[url-redacted]"
            }
            text = QUERY_PARAM_REGEX.replace(text, "")
            text = SECRET_KV_REGEX.replace(text, "[secret-redacted]")
            text = FULL_MAC_REGEX.replace(text) { match ->
                val octets = match.value.split(':', '-')
                if (octets.size == 6) {
                    "${octets[0]}:${octets[1]}:••:••:${octets[4]}:${octets[5]}".lowercase(Locale.ROOT)
                } else {
                    "••••"
                }
            }
            text = BASE64_BLOB_REGEX.replace(text, "[blob-redacted]")
            text = LONG_DIGIT_CODE_REGEX.replace(text, "[code-redacted]")
            return text.replace(Regex("\\s+"), " ").trim()
        }

        /**
         * Defensive final pass over the entire exported report string so no raw 6+ digit code,
         * Cookie/Set-Cookie header, URL query string, or secret/password/token/code assignment can leak.
         */
        fun defensiveSanitizeReport(rawReport: String): String {
            var out = rawReport
            out = COOKIE_HEADER_REGEX.replace(out, "[cookie-redacted]")
            out = QUERY_PARAM_REGEX.replace(out, "")
            out = SECRET_KV_REGEX.replace(out, "[secret-redacted]")
            out = FULL_MAC_REGEX.replace(out) { match ->
                val octets = match.value.split(':', '-')
                if (octets.size == 6) {
                    "${octets[0]}:${octets[1]}:••:••:${octets[4]}:${octets[5]}".lowercase(Locale.ROOT)
                } else {
                    "••••"
                }
            }
            out = BASE64_BLOB_REGEX.replace(out, "[blob-redacted]")
            out = LONG_DIGIT_CODE_REGEX.replace(out, "[code-redacted]")
            return out
        }

        fun formatClockTime(timestampMs: Long): String {
            return runCatching {
                SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(timestampMs))
            }.getOrDefault("--:--:--")
        }

        fun formatTimeOrDash(timestampMs: Long): String {
            return if (timestampMs > 0L) formatClockTime(timestampMs) else "-"
        }

        fun create(
            applicationContext: Context,
            maxEntries: Int = DEFAULT_MAX_ENTRIES,
            retentionMs: Long = DEFAULT_RETENTION_MS
        ): SilentLoginShadowDiagnosticStore {
            val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "KartiLoginAttemptDiagIO").apply { isDaemon = true }
            }
            return SilentLoginShadowDiagnosticStore(
                maxEntries = maxEntries,
                retentionMs = retentionMs,
                persistence = SharedPrefsPersistence(applicationContext),
                backgroundExecutor = ioExecutor
            )
        }
    }
}
