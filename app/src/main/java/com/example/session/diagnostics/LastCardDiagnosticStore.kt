package com.example.session.diagnostics

import android.content.Context
import android.content.SharedPreferences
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
 * Independent, thread-safe circular diagnostic store for the "Last Card for This Network" feature.
 *
 * - Keeps at most [maxEntries] (default 100) redacted events within [retentionMs] (default 24h).
 * - Never stores, exposes, or exports unmasked card codes or raw SharedPreferences card values.
 * - Persists asynchronously to isolated SharedPreferences (`karti_last_card_diagnostics`).
 */
class LastCardDiagnosticStore(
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
    private val _events = MutableStateFlow<List<LastCardDiagnosticEvent>>(emptyList())
    val events: StateFlow<List<LastCardDiagnosticEvent>> = _events.asStateFlow()

    private val _snapshot = MutableStateFlow(LastCardDiagnosticSnapshot())
    val snapshot: StateFlow<LastCardDiagnosticSnapshot> = _snapshot.asStateFlow()

    init {
        loadFromPersistenceSafely()
    }

    fun recordCacheCleared(clearedKeyCount: Int) {
        updateSnapshot { current ->
            current.copy(
                storedKey = current.bubbleProviderKey.takeIf { it.isNotBlank() }?.let { "last_card_code_$it" }.orEmpty(),
                storageProviderKey = current.bubbleProviderKey,
                hasStoredKey = false,
                cardFound = false,
                maskedCardCode = "",
                lastSavedTimeMs = 0L,
                lastSavedSsid = "",
                readSource = LastCardReadSource.NONE,
                buttonDisableReason = "لا يوجد كرت سابق لهذه الشبكة",
                lastSaveResult = LastCardSaveResultStatus.SKIPPED,
                lastSaveSkipReason = "LEGACY_CACHE_CLEARED ($clearedKeyCount)",
                lastSaveProviderKey = "",
                lastSaveStoredKey = "",
                lastSaveMaskedCode = "",
                wasPortalHostUsedAsProvider = false,
                successEvidence = LastCardSuccessEvidence.UNKNOWN,
                lastSaveRejectedReason = LastCardSaveRejectedReason.LEGACY_CACHE_CLEARED,
                lastSaveIdentitySource = LastCardIdentitySource.NONE,
                lastSaveIdentityNote = ""
            )
        }
        recordEvent(
            LastCardDiagnosticEvent(
                timestamp = timeProvider(),
                eventType = LastCardDiagnosticEventType.LAST_CARD_CACHE_CLEARED_FOR_PROVIDER_ISOLATION_FIX,
                reason = "cleared_keys=$clearedKeyCount",
                rejectedReason = LastCardSaveRejectedReason.LEGACY_CACHE_CLEARED
            )
        )
    }

    fun recordSaveAttempt(
        ssid: String,
        providerKey: String,
        identitySource: LastCardIdentitySource,
        storedKey: String,
        maskedCode: String,
        networkSessionProviderKey: String = "",
        portalHostEvidence: String = "",
        successEvidence: LastCardSuccessEvidence = LastCardSuccessEvidence.UNKNOWN
    ) {
        val safeMasked = ensureMaskedCardCode(maskedCode)
        recordEvent(
            LastCardDiagnosticEvent(
                timestamp = timeProvider(),
                eventType = LastCardDiagnosticEventType.LAST_CARD_SAVE_ATTEMPT,
                ssid = sanitizeText(ssid),
                providerKey = sanitizeProvider(providerKey),
                identitySource = identitySource,
                storedKey = sanitizeText(storedKey),
                maskedCode = safeMasked,
                portalHostEvidence = sanitizeHostEvidence(portalHostEvidence),
                successEvidence = successEvidence
            )
        )
        val safeSessionProvider = sanitizeProvider(networkSessionProviderKey)
        val safePortalHost = sanitizeHostEvidence(portalHostEvidence)
        updateSnapshot { current ->
            current.copy(
                networkSessionProviderKey = safeSessionProvider.ifBlank { current.networkSessionProviderKey },
                portalHostEvidence = safePortalHost.ifBlank { current.portalHostEvidence },
                lastSaveIdentitySource = identitySource,
                lastSaveIdentityNote = "",
                wasPortalHostUsedAsProvider = false
            )
        }
    }

    fun recordSaveSuccess(
        ssid: String,
        providerKey: String,
        identitySource: LastCardIdentitySource,
        storedKey: String,
        maskedCode: String,
        savedTimeMs: Long,
        networkSessionProviderKey: String = "",
        portalHostEvidence: String = "",
        successEvidence: LastCardSuccessEvidence = LastCardSuccessEvidence.UNKNOWN
    ) {
        val safeSsid = sanitizeText(ssid)
        val safeProvider = sanitizeProvider(providerKey)
        val safeKey = sanitizeText(storedKey)
        val safeMasked = ensureMaskedCardCode(maskedCode)
        val safeSessionProvider = sanitizeProvider(networkSessionProviderKey)
        val safePortalHost = sanitizeHostEvidence(portalHostEvidence)
        val snapshotNote = if (identitySource == LastCardIdentitySource.ATTEMPT_SNAPSHOT) {
            "تم الحفظ عبر ATTEMPT_SNAPSHOT لأن NetworkSession كانت متأخرة (بديل مقبول وليس خطأ)"
        } else {
            ""
        }
        val eventReason = if (identitySource == LastCardIdentitySource.ATTEMPT_SNAPSHOT) {
            "saved_via_attempt_snapshot_delayed_network_session"
        } else {
            null
        }
        updateSnapshot { current ->
            val sameActiveProvider = current.bubbleProviderKey == safeProvider || current.bubbleProviderKey.isBlank()
            current.copy(
                bubbleSsid = if (sameActiveProvider) current.bubbleSsid.ifBlank { safeSsid } else current.bubbleSsid,
                bubbleProviderKey = if (sameActiveProvider) current.bubbleProviderKey.ifBlank { safeProvider } else current.bubbleProviderKey,
                lastSavedTimeMs = savedTimeMs,
                lastSavedSsid = safeSsid,
                lastSaveResult = LastCardSaveResultStatus.SUCCESS,
                lastSaveSkipReason = null,
                lastSaveProviderKey = safeProvider,
                lastSaveStoredKey = safeKey,
                lastSaveMaskedCode = safeMasked,
                storageProviderKey = safeProvider,
                networkSessionProviderKey = safeSessionProvider.ifBlank { current.networkSessionProviderKey },
                portalHostEvidence = safePortalHost.ifBlank { current.portalHostEvidence },
                wasPortalHostUsedAsProvider = false,
                successEvidence = successEvidence,
                lastSaveRejectedReason = LastCardSaveRejectedReason.NONE,
                lastSaveIdentitySource = identitySource,
                lastSaveIdentityNote = snapshotNote,
                hasStoredKey = if (sameActiveProvider) true else current.hasStoredKey,
                cardFound = if (sameActiveProvider) true else current.cardFound,
                maskedCardCode = if (sameActiveProvider) safeMasked else current.maskedCardCode,
                storedKey = if (sameActiveProvider) safeKey else current.storedKey,
                readSource = if (sameActiveProvider) LastCardReadSource.SHARED_PREFERENCES else current.readSource,
                buttonDisableReason = if (sameActiveProvider) "مفعّل" else current.buttonDisableReason
            )
        }
        recordEvent(
            LastCardDiagnosticEvent(
                timestamp = timeProvider(),
                eventType = LastCardDiagnosticEventType.LAST_CARD_SAVE_SUCCESS,
                ssid = safeSsid,
                providerKey = safeProvider,
                identitySource = identitySource,
                storedKey = safeKey,
                maskedCode = safeMasked,
                reason = eventReason,
                portalHostEvidence = safePortalHost,
                successEvidence = successEvidence,
                rejectedReason = LastCardSaveRejectedReason.NONE
            )
        )
    }

    fun recordSaveSkipped(
        eventType: LastCardDiagnosticEventType,
        ssid: String,
        providerKey: String,
        identitySource: LastCardIdentitySource,
        storedKey: String,
        maskedCode: String,
        reason: String,
        rejectedReason: LastCardSaveRejectedReason = LastCardSaveRejectedReason.NONE,
        networkSessionProviderKey: String = "",
        portalHostEvidence: String = ""
    ) {
        val safeReason = sanitizeText(reason)
        val safeProvider = sanitizeProvider(providerKey)
        val safeSessionProvider = sanitizeProvider(networkSessionProviderKey)
        val safePortalHost = sanitizeHostEvidence(portalHostEvidence)
        updateSnapshot { current ->
            current.copy(
                lastSaveResult = LastCardSaveResultStatus.SKIPPED,
                lastSaveSkipReason = safeReason,
                lastSaveProviderKey = safeProvider,
                lastSaveStoredKey = sanitizeText(storedKey),
                lastSaveMaskedCode = ensureMaskedCardCode(maskedCode),
                storageProviderKey = safeProvider.ifBlank { current.storageProviderKey },
                networkSessionProviderKey = safeSessionProvider.ifBlank { current.networkSessionProviderKey },
                portalHostEvidence = safePortalHost.ifBlank { current.portalHostEvidence },
                wasPortalHostUsedAsProvider = false,
                lastSaveRejectedReason = rejectedReason,
                lastSaveIdentitySource = identitySource,
                lastSaveIdentityNote = ""
            )
        }
        recordEvent(
            LastCardDiagnosticEvent(
                timestamp = timeProvider(),
                eventType = eventType,
                ssid = sanitizeText(ssid),
                providerKey = safeProvider,
                identitySource = identitySource,
                storedKey = sanitizeText(storedKey),
                maskedCode = ensureMaskedCardCode(maskedCode),
                reason = safeReason,
                portalHostEvidence = safePortalHost,
                rejectedReason = rejectedReason
            )
        )
    }

    fun recordSaveSkippedAlreadyAuthenticatedNoSubmit(
        ssid: String,
        providerKey: String,
        identitySource: LastCardIdentitySource,
        storedKey: String,
        maskedCode: String,
        networkSessionProviderKey: String = "",
        portalHostEvidence: String = ""
    ) {
        recordSaveSkipped(
            eventType = LastCardDiagnosticEventType.LAST_CARD_SAVE_SKIPPED_ALREADY_AUTHENTICATED_NO_SUBMIT,
            ssid = ssid,
            providerKey = providerKey,
            identitySource = identitySource,
            storedKey = storedKey,
            maskedCode = maskedCode,
            reason = REASON_ALREADY_AUTHENTICATED_WITHOUT_SUBMIT,
            rejectedReason = LastCardSaveRejectedReason.ALREADY_AUTHENTICATED_WITHOUT_SUBMIT,
            networkSessionProviderKey = networkSessionProviderKey,
            portalHostEvidence = portalHostEvidence
        )
    }

    fun recordSaveRejected(
        ssid: String,
        providerKey: String,
        identitySource: LastCardIdentitySource,
        storedKey: String,
        maskedCode: String,
        rejectedReason: LastCardSaveRejectedReason,
        networkSessionProviderKey: String = "",
        portalHostEvidence: String = "",
        reason: String = rejectedReason.name,
        emitEvent: Boolean = true
    ) {
        val safeProvider = sanitizeProvider(providerKey)
        val safeReason = sanitizeText(reason)
        val safeSessionProvider = sanitizeProvider(networkSessionProviderKey)
        val safePortalHost = sanitizeHostEvidence(portalHostEvidence)
        updateSnapshot { current ->
            current.copy(
                lastSaveResult = LastCardSaveResultStatus.SKIPPED,
                lastSaveSkipReason = safeReason,
                lastSaveProviderKey = safeProvider.ifBlank { current.lastSaveProviderKey },
                lastSaveStoredKey = sanitizeText(storedKey).ifBlank { current.lastSaveStoredKey },
                lastSaveMaskedCode = ensureMaskedCardCode(maskedCode).ifBlank { current.lastSaveMaskedCode },
                networkSessionProviderKey = safeSessionProvider.ifBlank { current.networkSessionProviderKey },
                portalHostEvidence = safePortalHost.ifBlank { current.portalHostEvidence },
                wasPortalHostUsedAsProvider = false,
                lastSaveRejectedReason = rejectedReason,
                lastSaveIdentitySource = identitySource,
                lastSaveIdentityNote = ""
            )
        }
        if (emitEvent) {
            recordEvent(
                LastCardDiagnosticEvent(
                    timestamp = timeProvider(),
                    eventType = LastCardDiagnosticEventType.LAST_CARD_SAVE_REJECTED,
                    ssid = sanitizeText(ssid),
                    providerKey = safeProvider,
                    identitySource = identitySource,
                    storedKey = sanitizeText(storedKey),
                    maskedCode = ensureMaskedCardCode(maskedCode),
                    reason = safeReason,
                    portalHostEvidence = safePortalHost,
                    rejectedReason = rejectedReason
                )
            )
        }
    }

    fun recordSaveFailed(
        ssid: String,
        providerKey: String,
        identitySource: LastCardIdentitySource,
        storedKey: String,
        maskedCode: String,
        reason: String,
        rejectedReason: LastCardSaveRejectedReason = LastCardSaveRejectedReason.COMMIT_FAILED,
        networkSessionProviderKey: String = "",
        portalHostEvidence: String = ""
    ) {
        val safeReason = sanitizeText(reason)
        val safeProvider = sanitizeProvider(providerKey)
        val safeSessionProvider = sanitizeProvider(networkSessionProviderKey)
        val safePortalHost = sanitizeHostEvidence(portalHostEvidence)
        updateSnapshot { current ->
            current.copy(
                lastSaveResult = LastCardSaveResultStatus.FAILED,
                lastSaveSkipReason = safeReason,
                lastSaveProviderKey = safeProvider,
                lastSaveStoredKey = sanitizeText(storedKey),
                lastSaveMaskedCode = ensureMaskedCardCode(maskedCode),
                storageProviderKey = safeProvider.ifBlank { current.storageProviderKey },
                networkSessionProviderKey = safeSessionProvider.ifBlank { current.networkSessionProviderKey },
                portalHostEvidence = safePortalHost.ifBlank { current.portalHostEvidence },
                wasPortalHostUsedAsProvider = false,
                lastSaveRejectedReason = rejectedReason,
                lastSaveIdentitySource = identitySource,
                lastSaveIdentityNote = ""
            )
        }
        recordEvent(
            LastCardDiagnosticEvent(
                timestamp = timeProvider(),
                eventType = LastCardDiagnosticEventType.LAST_CARD_SAVE_FAILED,
                ssid = sanitizeText(ssid),
                providerKey = safeProvider,
                identitySource = identitySource,
                storedKey = sanitizeText(storedKey),
                maskedCode = ensureMaskedCardCode(maskedCode),
                reason = safeReason,
                portalHostEvidence = safePortalHost,
                rejectedReason = rejectedReason
            )
        )
    }

    fun recordReadOutcome(
        bubbleSsid: String,
        bubbleProviderKey: String,
        identitySource: LastCardIdentitySource,
        storedKey: String,
        hasStoredKey: Boolean,
        cardFound: Boolean,
        maskedCardCode: String,
        lastSavedTimeMs: Long,
        lastSavedSsid: String,
        readSource: LastCardReadSource,
        buttonDisableReason: String,
        emitBubbleRefresh: Boolean = true,
        migratedFromRoom: Boolean = false,
        networkSessionProviderKey: String = "",
        portalHostEvidence: String = ""
    ) {
        val safeSsid = sanitizeText(bubbleSsid)
        val safeProvider = sanitizeProvider(bubbleProviderKey)
        val safeKey = sanitizeText(storedKey)
        val safeMasked = if (cardFound) ensureMaskedCardCode(maskedCardCode) else ""
        val safeSavedSsid = sanitizeText(lastSavedSsid)
        val safeDisableReason = sanitizeText(buttonDisableReason)
        val safeSessionProvider = sanitizeProvider(networkSessionProviderKey)
        val safePortalHost = sanitizeHostEvidence(portalHostEvidence)

        updateSnapshot { current ->
            current.copy(
                bubbleSsid = safeSsid,
                bubbleProviderKey = safeProvider,
                identitySource = identitySource,
                networkSessionProviderKey = safeSessionProvider.ifBlank {
                    if (identitySource == LastCardIdentitySource.NETWORK_SESSION) safeProvider else current.networkSessionProviderKey
                },
                storageProviderKey = safeProvider,
                portalHostEvidence = safePortalHost.ifBlank { current.portalHostEvidence },
                wasPortalHostUsedAsProvider = false,
                storedKey = safeKey,
                hasStoredKey = hasStoredKey,
                cardFound = cardFound,
                maskedCardCode = safeMasked,
                lastSavedTimeMs = if (lastSavedTimeMs > 0L) lastSavedTimeMs else current.lastSavedTimeMs,
                lastSavedSsid = safeSavedSsid.ifBlank { current.lastSavedSsid },
                readSource = readSource,
                buttonDisableReason = safeDisableReason
            )
        }

        val now = timeProvider()
        if (emitBubbleRefresh) {
            recordEvent(
                LastCardDiagnosticEvent(
                    timestamp = now,
                    eventType = LastCardDiagnosticEventType.LAST_CARD_BUBBLE_REFRESH,
                    ssid = safeSsid,
                    providerKey = safeProvider,
                    identitySource = identitySource,
                    storedKey = safeKey,
                    maskedCode = safeMasked,
                    readSource = readSource,
                    reason = if (!cardFound) safeDisableReason else null,
                    portalHostEvidence = safePortalHost
                )
            )
        }
        if (migratedFromRoom) {
            recordEvent(
                LastCardDiagnosticEvent(
                    timestamp = now,
                    eventType = LastCardDiagnosticEventType.LAST_CARD_ROOM_FALLBACK_FOUND,
                    ssid = safeSavedSsid.ifBlank { safeSsid },
                    providerKey = safeProvider,
                    identitySource = identitySource,
                    storedKey = safeKey,
                    maskedCode = safeMasked,
                    readSource = LastCardReadSource.ROOM_MIGRATION,
                    portalHostEvidence = safePortalHost
                )
            )
        }
        recordEvent(
            LastCardDiagnosticEvent(
                timestamp = now,
                eventType = if (cardFound) {
                    LastCardDiagnosticEventType.LAST_CARD_READ_FOUND
                } else {
                    LastCardDiagnosticEventType.LAST_CARD_READ_NOT_FOUND
                },
                ssid = safeSsid,
                providerKey = safeProvider,
                identitySource = identitySource,
                storedKey = safeKey,
                maskedCode = safeMasked,
                readSource = readSource,
                reason = if (!cardFound) safeDisableReason else null,
                portalHostEvidence = safePortalHost
            )
        )
    }

    fun recordEvent(event: LastCardDiagnosticEvent): LastCardDiagnosticEvent? {
        val sanitized = sanitizeEvent(event)
        val snapshotToSave: List<LastCardDiagnosticEvent>
        synchronized(lock) {
            val cutoff = timeProvider() - retentionMs
            val active = _events.value.filter { it.timestamp >= cutoff }
            if (sanitized.timestamp < cutoff) {
                _events.value = active
                scheduleSave(active, _snapshot.value)
                return null
            }
            val last = active.lastOrNull()
            if (last != null && isDuplicate(last, sanitized)) {
                return null
            }
            val combined = active + sanitized
            val bounded = if (combined.size > maxEntries) combined.takeLast(maxEntries) else combined
            _events.value = bounded
            snapshotToSave = bounded
        }
        scheduleSave(snapshotToSave, _snapshot.value)
        return sanitized
    }

    fun pruneExpired(): List<LastCardDiagnosticEvent> {
        val bounded: List<LastCardDiagnosticEvent>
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

    fun clear() {
        synchronized(lock) {
            _events.value = emptyList()
            _snapshot.value = LastCardDiagnosticSnapshot()
        }
        if (persistence != null) {
            runAsyncSafely { persistence.clear() }
        }
    }

    fun exportSafeSummary(): String {
        val currentEvents = pruneExpired()
        val snap = _snapshot.value
        val activeProvider = snap.bubbleProviderKey.ifBlank { snap.lastSaveProviderKey }.ifBlank { "-" }
        val storageProvider = snap.storageProviderKey.ifBlank { activeProvider }
        val activeStoredKey = snap.storedKey.ifBlank { snap.lastSaveStoredKey }.ifBlank { "-" }
        val activeMasked = snap.maskedCardCode.ifBlank { snap.lastSaveMaskedCode }.ifBlank { "-" }

        return buildString {
            append("=== Last Card Diagnostics ===\n")
            append("[Snapshot]\n")
            append("Bubble SSID=").append(snap.bubbleSsid.ifBlank { "غير متاح" }).append('\n')
            append("providerKey=").append(activeProvider).append('\n')
            append("Provider identity source=").append(snap.identitySource.name).append('\n')
            append("providerKey from NetworkSession=").append(snap.networkSessionProviderKey.ifBlank { "-" }).append('\n')
            append("providerKey used for storage=").append(storageProvider).append('\n')
            append("portalHost for evidence only=").append(snap.portalHostEvidence.ifBlank { "-" }).append('\n')
            append("Was portalHost used as provider?=").append(if (snap.wasPortalHostUsedAsProvider) "نعم" else "لا").append('\n')
            append("Stored key=").append(activeStoredKey).append('\n')
            append("Stored key exists=").append(if (snap.hasStoredKey) "نعم" else "لا").append('\n')
            append("Card found=").append(if (snap.cardFound) "نعم" else "لا").append('\n')
            append("Card=").append(if (snap.cardFound) activeMasked else "-").append('\n')
            append("Last save time=").append(
                if (snap.lastSavedTimeMs > 0L) formatDateTime(snap.lastSavedTimeMs) else "-"
            ).append('\n')
            append("Saved from SSID=").append(snap.lastSavedSsid.ifBlank { "-" }).append('\n')
            append("Read source=").append(snap.readSource.name).append('\n')
            append("Disable reason=").append(snap.buttonDisableReason.ifBlank { "-" }).append('\n')
            append("Last save result=").append(snap.lastSaveResult.name).append('\n')
            append("Identity source for save=").append(snap.lastSaveIdentitySource.name).append('\n')
            if (snap.lastSaveIdentityNote.isNotBlank()) {
                append("Save identity note=").append(snap.lastSaveIdentityNote).append('\n')
            }
            append("Success evidence=").append(snap.successEvidence.name).append('\n')
            append("Last save rejected reason=").append(snap.lastSaveRejectedReason.name).append('\n')
            append("Last save skip reason=").append(snap.lastSaveSkipReason.orEmpty().ifBlank { "-" }).append("\n\n")

            append("[Last Card Events: ").append(currentEvents.size).append("]\n")
            if (currentEvents.isEmpty()) {
                append("لا توجد أحداث تشخيص لآخر كرت بعد.")
            } else {
                currentEvents.asReversed().forEach { ev ->
                    append(formatClockTime(ev.timestamp))
                        .append(" — ")
                        .append(ev.eventType.name)
                        .append('\n')
                    if (ev.ssid.isNotBlank()) append("  SSID: ").append(ev.ssid).append('\n')
                    if (ev.providerKey.isNotBlank()) append("  providerKey: ").append(ev.providerKey).append('\n')
                    append("  Identity source: ").append(ev.identitySource.name).append('\n')
                    if (ev.portalHostEvidence.isNotBlank()) {
                        append("  portalHost (evidence only): ").append(ev.portalHostEvidence).append('\n')
                    }
                    if (ev.successEvidence != LastCardSuccessEvidence.UNKNOWN) {
                        append("  Success evidence: ").append(ev.successEvidence.name).append('\n')
                    }
                    if (ev.rejectedReason != LastCardSaveRejectedReason.NONE) {
                        append("  Rejected reason: ").append(ev.rejectedReason.name).append('\n')
                    }
                    if (ev.storedKey.isNotBlank()) append("  Stored key: ").append(ev.storedKey).append('\n')
                    if (ev.maskedCode.isNotBlank()) append("  Card: ").append(ev.maskedCode).append('\n')
                    if (ev.readSource != LastCardReadSource.NONE) {
                        append("  Read source: ").append(ev.readSource.name).append('\n')
                    }
                    if (!ev.reason.isNullOrBlank()) {
                        append("  Reason: ").append(ev.reason).append('\n')
                    }
                }
            }
        }.trimEnd()
    }

    private fun updateSnapshot(transform: (LastCardDiagnosticSnapshot) -> LastCardDiagnosticSnapshot) {
        val currentEventsSnapshot: List<LastCardDiagnosticEvent>
        val updatedSnapshot: LastCardDiagnosticSnapshot
        synchronized(lock) {
            updatedSnapshot = transform(_snapshot.value).copy(wasPortalHostUsedAsProvider = false)
            _snapshot.value = updatedSnapshot
            currentEventsSnapshot = _events.value
        }
        scheduleSave(currentEventsSnapshot, updatedSnapshot)
    }

    private fun loadFromPersistenceSafely() {
        val raw = runCatching { persistence?.loadRawJson() }.getOrNull().orEmpty()
        if (raw.isBlank()) return
        runCatching {
            val root = JSONObject(raw)
            val snapObj = root.optJSONObject("snapshot")
            val loadedSnapshot = snapObj?.let(::decodeSnapshot) ?: LastCardDiagnosticSnapshot()
            val arr = root.optJSONArray("events") ?: JSONArray()
            val cutoff = timeProvider() - retentionMs
            val parsed = ArrayList<LastCardDiagnosticEvent>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val ev = decodeEvent(obj) ?: continue
                if (ev.timestamp >= cutoff) {
                    parsed.add(sanitizeEvent(ev))
                }
            }
            val bounded = if (parsed.size > maxEntries) parsed.takeLast(maxEntries) else parsed
            synchronized(lock) {
                _snapshot.value = loadedSnapshot.copy(wasPortalHostUsedAsProvider = false)
                _events.value = bounded
            }
        }
    }

    private fun scheduleSave(
        eventsSnapshot: List<LastCardDiagnosticEvent>,
        diagSnapshot: LastCardDiagnosticSnapshot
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
        eventsList: List<LastCardDiagnosticEvent>,
        diagSnapshot: LastCardDiagnosticSnapshot
    ): String {
        val arr = JSONArray()
        for (ev in eventsList) {
            arr.put(
                JSONObject().apply {
                    put("ts", ev.timestamp)
                    put("type", ev.eventType.name)
                    put("ssid", ev.ssid)
                    put("provider", ev.providerKey)
                    put("src", ev.identitySource.name)
                    put("key", ev.storedKey)
                    put("code", ev.maskedCode)
                    put("readSrc", ev.readSource.name)
                    if (ev.portalHostEvidence.isNotBlank()) put("portalHost", ev.portalHostEvidence)
                    if (ev.successEvidence != LastCardSuccessEvidence.UNKNOWN) put("ev", ev.successEvidence.name)
                    if (ev.rejectedReason != LastCardSaveRejectedReason.NONE) put("rej", ev.rejectedReason.name)
                    if (!ev.reason.isNullOrBlank()) put("reason", ev.reason)
                }
            )
        }
        val snapObj = JSONObject().apply {
            put("bubbleSsid", diagSnapshot.bubbleSsid)
            put("bubbleProvider", diagSnapshot.bubbleProviderKey)
            put("idSrc", diagSnapshot.identitySource.name)
            put("sessProv", diagSnapshot.networkSessionProviderKey)
            put("storeProv", diagSnapshot.storageProviderKey)
            put("portalHost", diagSnapshot.portalHostEvidence)
            put("storedKey", diagSnapshot.storedKey)
            put("hasKey", diagSnapshot.hasStoredKey)
            put("found", diagSnapshot.cardFound)
            put("maskedCode", diagSnapshot.maskedCardCode)
            put("savedTime", diagSnapshot.lastSavedTimeMs)
            put("savedSsid", diagSnapshot.lastSavedSsid)
            put("readSrc", diagSnapshot.readSource.name)
            put("disableReason", diagSnapshot.buttonDisableReason)
            put("saveRes", diagSnapshot.lastSaveResult.name)
            if (!diagSnapshot.lastSaveSkipReason.isNullOrBlank()) {
                put("skipReason", diagSnapshot.lastSaveSkipReason)
            }
            put("saveProvider", diagSnapshot.lastSaveProviderKey)
            put("saveKey", diagSnapshot.lastSaveStoredKey)
            put("saveCode", diagSnapshot.lastSaveMaskedCode)
            put("succEv", diagSnapshot.successEvidence.name)
            put("rejReason", diagSnapshot.lastSaveRejectedReason.name)
            put("saveIdSrc", diagSnapshot.lastSaveIdentitySource.name)
            if (diagSnapshot.lastSaveIdentityNote.isNotBlank()) {
                put("saveIdNote", diagSnapshot.lastSaveIdentityNote)
            }
        }
        return JSONObject().apply {
            put("snapshot", snapObj)
            put("events", arr)
        }.toString()
    }

    private fun decodeEvent(obj: JSONObject): LastCardDiagnosticEvent? {
        val type = runCatching {
            LastCardDiagnosticEventType.valueOf(obj.optString("type", ""))
        }.getOrNull() ?: return null
        val idSource = runCatching {
            LastCardIdentitySource.valueOf(obj.optString("src", LastCardIdentitySource.NONE.name))
        }.getOrDefault(LastCardIdentitySource.NONE)
        val readSrc = runCatching {
            LastCardReadSource.valueOf(obj.optString("readSrc", LastCardReadSource.NONE.name))
        }.getOrDefault(LastCardReadSource.NONE)
        val successEv = runCatching {
            LastCardSuccessEvidence.valueOf(obj.optString("ev", LastCardSuccessEvidence.UNKNOWN.name))
        }.getOrDefault(LastCardSuccessEvidence.UNKNOWN)
        val rejReason = runCatching {
            LastCardSaveRejectedReason.valueOf(obj.optString("rej", LastCardSaveRejectedReason.NONE.name))
        }.getOrDefault(LastCardSaveRejectedReason.NONE)

        return LastCardDiagnosticEvent(
            timestamp = obj.optLong("ts", 0L),
            eventType = type,
            ssid = obj.optString("ssid", ""),
            providerKey = obj.optString("provider", ""),
            identitySource = idSource,
            storedKey = obj.optString("key", ""),
            maskedCode = obj.optString("code", ""),
            readSource = readSrc,
            reason = obj.optString("reason", "").takeIf { it.isNotBlank() },
            portalHostEvidence = obj.optString("portalHost", ""),
            successEvidence = successEv,
            rejectedReason = rejReason
        )
    }

    private fun decodeSnapshot(obj: JSONObject): LastCardDiagnosticSnapshot {
        val idSrc = runCatching {
            LastCardIdentitySource.valueOf(obj.optString("idSrc", LastCardIdentitySource.NONE.name))
        }.getOrDefault(LastCardIdentitySource.NONE)
        val readSrc = runCatching {
            LastCardReadSource.valueOf(obj.optString("readSrc", LastCardReadSource.NONE.name))
        }.getOrDefault(LastCardReadSource.NONE)
        val saveRes = runCatching {
            LastCardSaveResultStatus.valueOf(obj.optString("saveRes", LastCardSaveResultStatus.NONE.name))
        }.getOrDefault(LastCardSaveResultStatus.NONE)
        val successEv = runCatching {
            LastCardSuccessEvidence.valueOf(obj.optString("succEv", LastCardSuccessEvidence.UNKNOWN.name))
        }.getOrDefault(LastCardSuccessEvidence.UNKNOWN)
        val rejReason = runCatching {
            LastCardSaveRejectedReason.valueOf(obj.optString("rejReason", LastCardSaveRejectedReason.NONE.name))
        }.getOrDefault(LastCardSaveRejectedReason.NONE)
        val saveIdSrc = runCatching {
            LastCardIdentitySource.valueOf(obj.optString("saveIdSrc", LastCardIdentitySource.NONE.name))
        }.getOrDefault(LastCardIdentitySource.NONE)

        return LastCardDiagnosticSnapshot(
            bubbleSsid = sanitizeText(obj.optString("bubbleSsid", "")),
            bubbleProviderKey = sanitizeProvider(obj.optString("bubbleProvider", "")),
            identitySource = idSrc,
            networkSessionProviderKey = sanitizeProvider(obj.optString("sessProv", "")),
            storageProviderKey = sanitizeProvider(obj.optString("storeProv", "")),
            portalHostEvidence = sanitizeHostEvidence(obj.optString("portalHost", "")),
            wasPortalHostUsedAsProvider = false,
            storedKey = sanitizeText(obj.optString("storedKey", "")),
            hasStoredKey = obj.optBoolean("hasKey", false),
            cardFound = obj.optBoolean("found", false),
            maskedCardCode = ensureMaskedCardCode(obj.optString("maskedCode", "")),
            lastSavedTimeMs = obj.optLong("savedTime", 0L),
            lastSavedSsid = sanitizeText(obj.optString("savedSsid", "")),
            readSource = readSrc,
            buttonDisableReason = sanitizeText(obj.optString("disableReason", "")),
            lastSaveResult = saveRes,
            lastSaveSkipReason = obj.optString("skipReason", "").takeIf { it.isNotBlank() }?.let(::sanitizeText),
            lastSaveProviderKey = sanitizeProvider(obj.optString("saveProvider", "")),
            lastSaveStoredKey = sanitizeText(obj.optString("saveKey", "")),
            lastSaveMaskedCode = ensureMaskedCardCode(obj.optString("saveCode", "")),
            successEvidence = successEv,
            lastSaveRejectedReason = rejReason,
            lastSaveIdentitySource = saveIdSrc,
            lastSaveIdentityNote = sanitizeText(obj.optString("saveIdNote", ""))
        )
    }

    private fun sanitizeEvent(event: LastCardDiagnosticEvent): LastCardDiagnosticEvent {
        return event.copy(
            ssid = sanitizeText(event.ssid),
            providerKey = sanitizeProvider(event.providerKey),
            storedKey = sanitizeText(event.storedKey),
            maskedCode = ensureMaskedCardCode(event.maskedCode),
            portalHostEvidence = sanitizeHostEvidence(event.portalHostEvidence),
            reason = event.reason?.let(::sanitizeText)?.takeIf { it.isNotBlank() }
        )
    }

    private fun isDuplicate(a: LastCardDiagnosticEvent, b: LastCardDiagnosticEvent): Boolean {
        return a.eventType == b.eventType &&
            a.ssid == b.ssid &&
            a.providerKey == b.providerKey &&
            a.identitySource == b.identitySource &&
            a.storedKey == b.storedKey &&
            a.maskedCode == b.maskedCode &&
            a.readSource == b.readSource &&
            a.portalHostEvidence == b.portalHostEvidence &&
            a.successEvidence == b.successEvidence &&
            a.rejectedReason == b.rejectedReason &&
            a.reason == b.reason
    }

    private fun sanitizeProvider(raw: String): String =
        sanitizeText(raw).uppercase(Locale.ROOT)

    private fun sanitizeHostEvidence(raw: String): String =
        NetworkIdentityNormalizer.extractPortalHostForEvidence(raw)
            .let { host -> LONG_DIGIT_CODE_REGEX.replace(host, "[code-redacted]").trim() }

    private fun sanitizeText(raw: String): String {
        var text = NetworkIdentityNormalizer.cleanSsid(raw).ifBlank {
            raw.replace(Regex("\\s+"), " ").trim()
        }
        if (text.isEmpty()) return ""
        text = LONG_DIGIT_CODE_REGEX.replace(text, "[code-redacted]")
        return text.trim()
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
        const val PREFS_NAME = "karti_last_card_diagnostics"
        private const val KEY_PAYLOAD_JSON = "last_card_diag_payload"
        const val DEFAULT_MAX_ENTRIES: Int = 100
        val DEFAULT_RETENTION_MS: Long = TimeUnit.HOURS.toMillis(24)
        const val REASON_ALREADY_AUTHENTICATED_WITHOUT_SUBMIT: String = "already_authenticated_without_submit"

        private val ALREADY_MASKED_CODE_REGEX = Regex("^[^•\\s]{1,4}••[^•\\s]{1,2}$")
        private val LONG_DIGIT_CODE_REGEX = Regex("(?<!\\d)\\d{6,}(?!\\d)")

        @Volatile
        private var instance: LastCardDiagnosticStore? = null

        fun getInstance(context: Context): LastCardDiagnosticStore {
            instance?.let { return it }
            return synchronized(this) {
                instance ?: create(context.applicationContext).also { instance = it }
            }
        }

        fun create(
            applicationContext: Context,
            maxEntries: Int = DEFAULT_MAX_ENTRIES,
            retentionMs: Long = DEFAULT_RETENTION_MS
        ): LastCardDiagnosticStore {
            val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "KartiLastCardDiagIO").apply { isDaemon = true }
            }
            return LastCardDiagnosticStore(
                maxEntries = maxEntries,
                retentionMs = retentionMs,
                persistence = SharedPrefsPersistence(applicationContext),
                backgroundExecutor = ioExecutor
            )
        }

        fun resetInstanceForTesting() {
            synchronized(this) {
                instance?.clear()
                instance = null
            }
        }

        fun maskCardCode(code: String?): String {
            val clean = code?.trim().orEmpty()
            if (clean.isBlank()) return ""
            if (ALREADY_MASKED_CODE_REGEX.matches(clean)) return clean
            return if (clean.length >= 6) {
                "${clean.take(4)}••${clean.takeLast(2)}"
            } else {
                "••" + clean.takeLast(1)
            }
        }

        fun ensureMaskedCardCode(raw: String?): String {
            val clean = raw?.trim().orEmpty()
            if (clean.isBlank()) return ""
            if (ALREADY_MASKED_CODE_REGEX.matches(clean)) return clean
            return maskCardCode(clean)
        }

        fun formatClockTime(timestampMs: Long): String {
            return runCatching {
                SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(timestampMs))
            }.getOrDefault("--:--:--")
        }

        fun formatDateTime(timestampMs: Long): String {
            return runCatching {
                SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(timestampMs))
            }.getOrDefault("-")
        }
    }
}
