package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ConfirmationNumber
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Password
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.KartiApplication
import com.example.data.local.LastCardByProviderStore
import com.example.data.local.LastCardLookupOutcome
import com.example.session.NetworkSession
import com.example.session.diagnostics.LastCardDiagnosticEvent
import com.example.session.diagnostics.LastCardDiagnosticEventType
import com.example.session.diagnostics.LastCardDiagnosticSnapshot
import com.example.session.diagnostics.LastCardDiagnosticStore
import com.example.session.diagnostics.LastCardReadSource
import com.example.session.diagnostics.LastCardSaveRejectedReason
import com.example.session.diagnostics.LastCardSaveResultStatus
import com.example.session.diagnostics.LastCardSuccessEvidence
import com.example.session.diagnostics.NetworkSessionShadowDiagnosticEvent
import com.example.session.diagnostics.NetworkSessionShadowDiagnosticStore
import com.example.session.diagnostics.ShadowDiagnosticEventType
import com.example.session.diagnostics.SilentLoginShadowDiagnosticStore
import com.example.session.diagnostics.SilentLoginShadowEvent
import com.example.session.diagnostics.SilentLoginShadowEventType
import com.example.session.diagnostics.SilentLoginShadowSnapshot
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CyanSecondary
import com.example.ui.theme.DeepNavySurface
import com.example.ui.theme.ElevatedNavyCard
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.GlassBorder
import com.example.ui.theme.GlassCardBg
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.MidnightBg
import com.example.ui.theme.ReemKufiFontFamily
import com.example.utils.PermissionHelper
import com.example.utils.SwitchDiagnosticReport
import com.example.utils.WifiSignalOptimizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class DiagnosticsTab {
    NETWORK_SESSION,
    LAST_CARD,
    LOGIN_ATTEMPT
}

@Composable
fun NetworkSessionDiagnosticsDialog(
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val app = remember(context) { KartiApplication.fromOrNull(context) }
    val sessionRepository = app?.networkSessionRepository
    val diagnosticStore = app?.shadowDiagnosticStore
    val silentLoginStore = app?.silentLoginShadowDiagnosticStore
    val lastCardDiagStore = remember(context) {
        LastCardDiagnosticStore.getInstance(context.applicationContext)
    }

    var selectedTab by remember { mutableStateOf(DiagnosticsTab.NETWORK_SESSION) }
    var refreshTick by remember { mutableIntStateOf(0) }

    val emptySessionFlow = remember { MutableStateFlow(NetworkSession.Disconnected) }
    val emptyEventsFlow = remember { MutableStateFlow<List<NetworkSessionShadowDiagnosticEvent>>(emptyList()) }
    val emptySilentSnapshotFlow = remember { MutableStateFlow(SilentLoginShadowSnapshot()) }
    val emptySilentEventsFlow = remember { MutableStateFlow<List<SilentLoginShadowEvent>>(emptyList()) }

    val currentSession by (sessionRepository?.currentSession ?: emptySessionFlow)
        .collectAsStateWithLifecycle()
    val events by (diagnosticStore?.events ?: emptyEventsFlow)
        .collectAsStateWithLifecycle()
    val silentLoginSnapshot by (silentLoginStore?.snapshot ?: emptySilentSnapshotFlow)
        .collectAsStateWithLifecycle()
    val silentLoginEvents by (silentLoginStore?.events ?: emptySilentEventsFlow)
        .collectAsStateWithLifecycle()
    val lastCardSnapshot by lastCardDiagStore.snapshot.collectAsStateWithLifecycle()
    val lastCardEvents by lastCardDiagStore.events.collectAsStateWithLifecycle()
    val lastCardStoreVersion by LastCardByProviderStore.updatesFlow.collectAsStateWithLifecycle()
    val switchDiagnostic by WifiSignalOptimizer.lastSwitchDiagnostic.collectAsStateWithLifecycle()

    var liveLookup by remember {
        mutableStateOf(
            LastCardByProviderStore.readQuickMenuCardSync(
                context = context.applicationContext,
                emitDiagnostics = false
            )
        )
    }

    LaunchedEffect(
        refreshTick,
        lastCardStoreVersion,
        currentSession.sessionId,
        currentSession.providerKey,
        currentSession.ssid,
        currentSession.isWifiConnected
    ) {
        liveLookup = LastCardByProviderStore.loadLastCardForQuickMenu(
            context = context.applicationContext,
            emitDiagnostics = false
        )
    }

    val ssidUnavailableReason = remember(context, app, currentSession, refreshTick) {
        resolveSsidUnavailableReason(
            context = context,
            appAvailable = app != null,
            session = currentSession
        )
    }

    BackHandler(onBack = onDismiss)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .safeDrawingPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .widthIn(max = 620.dp)
                .border(1.dp, GlassBorder, RoundedCornerShape(24.dp)),
            shape = RoundedCornerShape(24.dp),
            color = DeepNavySurface,
            tonalElevation = 10.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(EmeraldPrimary.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = when (selectedTab) {
                                DiagnosticsTab.NETWORK_SESSION -> Icons.Default.NetworkCheck
                                DiagnosticsTab.LAST_CARD -> Icons.Default.ConfirmationNumber
                                DiagnosticsTab.LOGIN_ATTEMPT -> Icons.Default.Password
                            },
                            contentDescription = null,
                            tint = EmeraldPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when (selectedTab) {
                                DiagnosticsTab.NETWORK_SESSION -> "تشخيص جلسة الشبكة"
                                DiagnosticsTab.LAST_CARD -> "تشخيص آخر كرت"
                                DiagnosticsTab.LOGIN_ATTEMPT -> "تشخيص محاولة الدخول"
                            },
                            fontFamily = ReemKufiFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            color = Color.White
                        )
                        Text(
                            text = "تشخيص محلي منقّح على الهاتف",
                            style = MaterialTheme.typography.bodySmall,
                            color = CyanSecondary
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("shadow_diag_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "إغلاق التشخيص",
                            tint = Color.White
                        )
                    }
                }

                // Section Tabs: Network Session vs Last Card vs Silent Login Attempt
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DiagnosticsTabChip(
                        label = "جلسة الشبكة",
                        selected = selectedTab == DiagnosticsTab.NETWORK_SESSION,
                        testTag = "shadow_diag_tab_session",
                        modifier = Modifier.weight(1f),
                        onClick = { selectedTab = DiagnosticsTab.NETWORK_SESSION }
                    )
                    DiagnosticsTabChip(
                        label = "تشخيص آخر كرت",
                        selected = selectedTab == DiagnosticsTab.LAST_CARD,
                        testTag = "shadow_diag_tab_last_card",
                        modifier = Modifier.weight(1f),
                        onClick = {
                            selectedTab = DiagnosticsTab.LAST_CARD
                            refreshTick++
                        }
                    )
                    DiagnosticsTabChip(
                        label = "تشخيص محاولة الدخول",
                        selected = selectedTab == DiagnosticsTab.LOGIN_ATTEMPT,
                        testTag = "shadow_diag_tab_login_attempt",
                        modifier = Modifier.weight(1.1f),
                        onClick = {
                            selectedTab = DiagnosticsTab.LOGIN_ATTEMPT
                            refreshTick++
                        }
                    )
                }

                // Action Buttons (2 rows x 2 buttons for clean mobile ergonomics, >= 48dp touch targets)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = {
                                coroutineScope.launch {
                                    runCatching {
                                        diagnosticStore?.pruneExpired()
                                        silentLoginStore?.pruneExpired()
                                        lastCardDiagStore.pruneExpired()
                                        liveLookup = LastCardByProviderStore.loadLastCardForQuickMenu(
                                            context = context.applicationContext,
                                            emitDiagnostics = true
                                        )
                                        refreshTick++
                                        Toast.makeText(context, "تم تحديث الحالة والأحداث", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("shadow_diag_refresh_button")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text("تحديث", fontWeight = FontWeight.SemiBold)
                        }

                        Button(
                            onClick = {
                                val report = buildSafeReport(
                                    store = diagnosticStore,
                                    lastCardStore = lastCardDiagStore,
                                    silentLoginStore = silentLoginStore,
                                    session = currentSession,
                                    reason = ssidUnavailableReason
                                )
                                copyDiagnosticReport(context, report)
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("shadow_diag_copy_button"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = EmeraldPrimary,
                                contentColor = MidnightBg
                            )
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text("نسخ التقرير", fontWeight = FontWeight.Bold)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = {
                                val report = buildSafeReport(
                                    store = diagnosticStore,
                                    lastCardStore = lastCardDiagStore,
                                    silentLoginStore = silentLoginStore,
                                    session = currentSession,
                                    reason = ssidUnavailableReason
                                )
                                shareDiagnosticReport(context, report)
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("shadow_diag_share_button")
                        ) {
                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text("مشاركة التقرير", fontWeight = FontWeight.SemiBold)
                        }

                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    if (selectedTab == DiagnosticsTab.LOGIN_ATTEMPT) {
                                        silentLoginStore?.clear()
                                        refreshTick++
                                        Toast.makeText(context, "تم مسح أحداث محاولة الدخول", Toast.LENGTH_SHORT).show()
                                    } else {
                                        diagnosticStore?.clear()
                                        lastCardDiagStore.clear()
                                        refreshTick++
                                        Toast.makeText(context, "تم مسح أحداث التشخيص", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("shadow_diag_clear_button"),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            )
                        ) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text(
                                text = if (selectedTab == DiagnosticsTab.LOGIN_ATTEMPT) {
                                    "مسح أحداث محاولة الدخول"
                                } else {
                                    "مسح الأحداث"
                                },
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                fontSize = if (selectedTab == DiagnosticsTab.LOGIN_ATTEMPT) 11.sp else 13.sp
                            )
                        }
                    }
                }

                // Content List per Tab
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    when (selectedTab) {
                        DiagnosticsTab.NETWORK_SESSION -> {
                            item(key = "snapshot_card") {
                                CurrentSessionSnapshotCard(
                                    session = currentSession,
                                    ssidUnavailableReason = ssidUnavailableReason
                                )
                            }

                            switchDiagnostic?.let { diagReport ->
                                item(key = "switch_diagnostic_card") {
                                    SwitchDiagnosticSummaryCard(report = diagReport)
                                }
                            }

                            item(key = "events_header") {
                                Text(
                                    text = "سجل أحداث الشبكة (${events.size})",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = CyanSecondary,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                            }

                            if (events.isEmpty()) {
                                item(key = "empty_events") {
                                    EmptyDiagStateCard(
                                        message = "لا توجد أحداث شبكة مسجلة بعد. اتصل بشبكة Wi-Fi ذات بوابة تسجيل دخول ثم عد إلى هذه الصفحة."
                                    )
                                }
                            } else {
                                val newestFirst = events.asReversed()
                                items(newestFirst) { event ->
                                    ShadowDiagnosticEventCard(event = event)
                                }
                            }
                        }

                        DiagnosticsTab.LAST_CARD -> {
                            item(key = "last_card_snapshot_card") {
                                LastCardDiagnosticSnapshotCard(
                                    liveLookup = liveLookup,
                                    storedSnapshot = lastCardSnapshot
                                )
                            }

                            item(key = "last_card_events_header") {
                                Text(
                                    text = "سجل أحداث آخر كرت (${lastCardEvents.size})",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = CyanSecondary,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                            }

                            if (lastCardEvents.isEmpty()) {
                                item(key = "empty_last_card_events") {
                                    EmptyDiagStateCard(
                                        message = "لا توجد أحداث تشخيص لميزة آخر كرت بعد. امسح كرتاً وسجل دخولاً أو افتح القائمة السريعة ثم اضغط تحديث."
                                    )
                                }
                            } else {
                                val newestFirst = lastCardEvents.asReversed()
                                items(newestFirst) { event ->
                                    LastCardDiagnosticEventCard(event = event)
                                }
                            }
                        }

                        DiagnosticsTab.LOGIN_ATTEMPT -> {
                            item(key = "login_attempt_shadow_banner") {
                                val isOfficialControl = silentLoginSnapshot.controlsLogin
                                val bannerColor = if (isOfficialControl) EmeraldPrimary else AmberWarning
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .border(1.dp, bannerColor.copy(alpha = 0.45f), RoundedCornerShape(12.dp)),
                                    shape = RoundedCornerShape(12.dp),
                                    color = bannerColor.copy(alpha = 0.14f)
                                ) {
                                    Text(
                                        text = if (isOfficialControl) {
                                            "المصدر الرسمي لنتيجة الدخول الصامت: LoginAttemptManager (المعاينة لا تزال في Shadow Mode)."
                                        } else {
                                            "هذه البيانات للمراقبة فقط ولا تتحكم حالياً في نتيجة تسجيل الدخول."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = bannerColor,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                    )
                                }
                            }

                            item(key = "login_attempt_snapshot_card") {
                                SilentLoginShadowSnapshotCard(snapshot = silentLoginSnapshot)
                            }

                            item(key = "login_attempt_events_header") {
                                Text(
                                    text = "سجل أحداث محاولة الدخول (${silentLoginEvents.size})",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = CyanSecondary,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                            }

                            if (silentLoginEvents.isEmpty()) {
                                item(key = "empty_login_attempt_events") {
                                    EmptyDiagStateCard(
                                        message = "لا توجد أحداث مسجلة لمحاولات الدخول الصامت بعد. جرّب تسجيلاً صامتاً ثم عد إلى هنا واضغط تحديث."
                                    )
                                }
                            } else {
                                val newestFirst = silentLoginEvents.asReversed()
                                items(newestFirst) { event ->
                                    SilentLoginShadowEventCard(event = event)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticsTabChip(
    label: String,
    selected: Boolean,
    testTag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .border(
                width = 1.dp,
                color = if (selected) EmeraldPrimary else GlassBorder,
                shape = RoundedCornerShape(12.dp)
            )
            .clickable(onClick = onClick)
            .testTag(testTag),
        shape = RoundedCornerShape(12.dp),
        color = if (selected) EmeraldPrimary.copy(alpha = 0.18f) else ElevatedNavyCard
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 4.dp)
        ) {
            Text(
                text = label,
                fontFamily = ReemKufiFontFamily,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                fontSize = 12.sp,
                lineHeight = 14.sp,
                maxLines = 2,
                textAlign = TextAlign.Center,
                color = if (selected) EmeraldPrimary else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun EmptyDiagStateCard(message: String) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, GlassBorder, RoundedCornerShape(16.dp)),
        colors = CardDefaults.cardColors(containerColor = GlassCardBg),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Info,
                contentDescription = null,
                tint = CyanSecondary,
                modifier = Modifier.size(28.dp)
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun LastCardDiagnosticSnapshotCard(
    liveLookup: LastCardLookupOutcome,
    storedSnapshot: LastCardDiagnosticSnapshot
) {
    val activeSsid = liveLookup.identity.ssid.ifBlank { storedSnapshot.bubbleSsid }.ifBlank { "غير متاح" }
    val activeProvider = liveLookup.identity.providerKey
        .ifBlank { storedSnapshot.bubbleProviderKey }
        .ifBlank { storedSnapshot.lastSaveProviderKey }
        .ifBlank { "-" }
    val storedKeyName = liveLookup.storedKey
        .ifBlank { storedSnapshot.storedKey }
        .ifBlank { storedSnapshot.lastSaveStoredKey }
        .ifBlank { "-" }
    val keyExists = liveLookup.hasStoredKey || (storedKeyName != "-" && storedSnapshot.hasStoredKey)
    val cardFound = liveLookup.card != null
    val maskedCode = liveLookup.card?.code?.let(LastCardDiagnosticStore::maskCardCode)
        ?: if (cardFound) storedSnapshot.maskedCardCode else "-"
    val savedTimeMs = liveLookup.card?.time?.takeIf { it > 0L } ?: storedSnapshot.lastSavedTimeMs
    val savedFromSsid = liveLookup.card?.ssid?.takeIf { it.isNotBlank() }
        ?: storedSnapshot.lastSavedSsid.ifBlank { "-" }
    val readSource = if (liveLookup.card != null) liveLookup.readSource else storedSnapshot.readSource
    val disableReason = if (cardFound) "مفعّل" else liveLookup.disableReason.ifBlank { storedSnapshot.buttonDisableReason }
    val sessionProviderKey = liveLookup.identity.networkSessionProviderKey
        .ifBlank { storedSnapshot.networkSessionProviderKey }
        .ifBlank { "-" }
    val storageProviderKey = activeProvider
    val portalHostEvidence = liveLookup.identity.portalHostEvidence
        .ifBlank { storedSnapshot.portalHostEvidence }
        .ifBlank { "-" }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, CyanSecondary.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
            .testTag("last_card_diag_snapshot_card"),
        colors = CardDefaults.cardColors(containerColor = ElevatedNavyCard),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "تشخيص آخر كرت",
                style = MaterialTheme.typography.titleMedium,
                color = CyanSecondary,
                fontWeight = FontWeight.Bold
            )

            SnapshotRow("SSID القائمة العائمة", activeSsid)
            SnapshotRow("providerKey", activeProvider)
            SnapshotRow("Provider identity source", liveLookup.identity.source.name)
            SnapshotRow("providerKey from NetworkSession", sessionProviderKey)
            SnapshotRow("providerKey used for storage", storageProviderKey)
            SnapshotRow("portalHost for evidence only", portalHostEvidence)
            SnapshotRow("Was portalHost used as provider?", if (storedSnapshot.wasPortalHostUsedAsProvider) "نعم" else "لا")
            SnapshotRow("Stored key", storedKeyName)
            SnapshotRow("وجود المفتاح", if (keyExists) "نعم" else "لا")
            SnapshotRow("Card found", if (cardFound) "نعم" else "لا")
            SnapshotRow("Card (مخفي)", if (cardFound) maskedCode.ifBlank { "-" } else "-")
            SnapshotRow(
                "وقت آخر حفظ",
                if (savedTimeMs > 0L) LastCardDiagnosticStore.formatDateTime(savedTimeMs) else "-"
            )
            SnapshotRow("SSID الذي حُفظ منه", savedFromSsid)
            SnapshotRow("مصدر النتيجة", readSource.name)
            SnapshotRow("سبب تعطيل الزر", disableReason)
            SnapshotRow("Last save result", storedSnapshot.lastSaveResult.name)
            SnapshotRow("Identity source for save", storedSnapshot.lastSaveIdentitySource.name)
            if (storedSnapshot.lastSaveIdentityNote.isNotBlank()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = CyanSecondary.copy(alpha = 0.14f)
                ) {
                    Text(
                        text = storedSnapshot.lastSaveIdentityNote,
                        style = MaterialTheme.typography.bodySmall,
                        color = CyanSecondary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
            SnapshotRow("Success evidence", storedSnapshot.successEvidence.name)
            SnapshotRow("Last save rejected reason", storedSnapshot.lastSaveRejectedReason.name)
            if (!storedSnapshot.lastSaveSkipReason.isNullOrBlank()) {
                SnapshotRow("سبب تخطي/فشل الحفظ", storedSnapshot.lastSaveSkipReason)
            }
        }
    }
}

@Composable
private fun LastCardDiagnosticEventCard(
    event: LastCardDiagnosticEvent
) {
    val accent = when (event.eventType) {
        LastCardDiagnosticEventType.LAST_CARD_SAVE_SUCCESS,
        LastCardDiagnosticEventType.LAST_CARD_READ_FOUND -> EmeraldPrimary
        LastCardDiagnosticEventType.LAST_CARD_ROOM_FALLBACK_FOUND,
        LastCardDiagnosticEventType.LAST_CARD_CACHE_CLEARED_FOR_PROVIDER_ISOLATION_FIX,
        LastCardDiagnosticEventType.LAST_CARD_BUBBLE_REFRESH -> CyanSecondary
        LastCardDiagnosticEventType.LAST_CARD_SAVE_SKIPPED_NO_CODE,
        LastCardDiagnosticEventType.LAST_CARD_SAVE_SKIPPED_NO_NETWORK,
        LastCardDiagnosticEventType.LAST_CARD_SAVE_SKIPPED_ALREADY_AUTHENTICATED_NO_SUBMIT,
        LastCardDiagnosticEventType.LAST_CARD_SAVE_REJECTED,
        LastCardDiagnosticEventType.LAST_CARD_READ_NOT_FOUND -> AmberWarning
        LastCardDiagnosticEventType.LAST_CARD_SAVE_FAILED -> MaterialTheme.colorScheme.error
        LastCardDiagnosticEventType.LAST_CARD_SAVE_ATTEMPT -> Color.White
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, GlassBorder, RoundedCornerShape(14.dp)),
        colors = CardDefaults.cardColors(containerColor = GlassCardBg),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = "${LastCardDiagnosticStore.formatClockTime(event.timestamp)} — ${event.eventType.name}",
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                color = accent
            )
            if (event.ssid.isNotBlank()) EventLine("SSID", event.ssid)
            if (event.providerKey.isNotBlank()) EventLine("providerKey", event.providerKey)
            EventLine("Identity source", event.identitySource.name)
            if (event.portalHostEvidence.isNotBlank()) EventLine("portalHost (evidence only)", event.portalHostEvidence)
            if (event.successEvidence != LastCardSuccessEvidence.UNKNOWN) EventLine("Success evidence", event.successEvidence.name)
            if (event.rejectedReason != LastCardSaveRejectedReason.NONE) EventLine("Rejected reason", event.rejectedReason.name)
            if (event.storedKey.isNotBlank()) EventLine("Stored key", event.storedKey)
            if (event.maskedCode.isNotBlank()) EventLine("Card", event.maskedCode)
            if (event.readSource != LastCardReadSource.NONE) EventLine("Read source", event.readSource.name)
            if (!event.reason.isNullOrBlank()) EventLine("Reason", event.reason)
        }
    }
}

@Composable
private fun SwitchDiagnosticSummaryCard(report: SwitchDiagnosticReport) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, CyanSecondary.copy(alpha = 0.38f), RoundedCornerShape(16.dp))
            .testTag("switch_diag_summary_card"),
        colors = CardDefaults.cardColors(containerColor = ElevatedNavyCard),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(
                text = "تشخيص محاولة التبديل (قناص الإشارة)",
                style = MaterialTheme.typography.titleSmall,
                color = CyanSecondary,
                fontWeight = FontWeight.Bold
            )
            SnapshotRow("Before SSID", report.beforeSsid.ifBlank { "-" })
            SnapshotRow("Before BSSID", report.beforeBssidMasked.ifBlank { "-" })
            SnapshotRow("Target SSID", report.targetSsid.ifBlank { "-" })
            SnapshotRow("Target BSSID", report.targetBssidMasked.ifBlank { "-" })
            SnapshotRow("After SSID", report.afterSsid.ifBlank { "-" })
            SnapshotRow("After BSSID", report.afterBssidMasked.ifBlank { "-" })
            SnapshotRow("Method", report.methodUsed.ifBlank { "-" })
            SnapshotRow("SwitchResult", report.switchResult.name)
            SnapshotRow("Verified", if (report.verified) "نعم" else "لا")
        }
    }
}

@Composable
private fun CurrentSessionSnapshotCard(
    session: NetworkSession,
    ssidUnavailableReason: String?
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, EmeraldPrimary.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
            .testTag("shadow_diag_snapshot_card"),
        colors = CardDefaults.cardColors(containerColor = ElevatedNavyCard),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "لقطة الجلسة الحالية",
                style = MaterialTheme.typography.titleMedium,
                color = EmeraldPrimary,
                fontWeight = FontWeight.Bold
            )

            SnapshotRow("حالة Wi-Fi", if (session.isWifiConnected) "متصل" else "غير متصل")
            SnapshotRow("SSID الحالي", session.ssid.ifBlank { "غير متاح" })
            SnapshotRow("المزود", session.providerKey.ifBlank { "-" })
            SnapshotRow("sessionId (مختصر)", NetworkSessionShadowDiagnosticStore.shortenSessionId(session.sessionId))
            SnapshotRow("networkHandle", session.networkHandle.toString())
            SnapshotRow("Captive Portal", if (session.isCaptive) "نعم" else "لا")
            SnapshotRow("الإنترنت متحقق", if (session.isValidated) "نعم" else "لا")
            SnapshotRow("مصدر اكتشاف الشبكة", session.discoverySource.name)
            SnapshotRow(
                "وقت آخر تحديث",
                if (session.lastUpdatedAt > 0L) formatClockTime(session.lastUpdatedAt) else "-"
            )

            if (!ssidUnavailableReason.isNullOrBlank()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = AmberWarning.copy(alpha = 0.14f)
                ) {
                    Text(
                        text = "ملاحظة SSID: $ssidUnavailableReason",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmberWarning,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SnapshotRow(
    label: String,
    value: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = Color.White
        )
    }
}

@Composable
private fun ShadowDiagnosticEventCard(
    event: NetworkSessionShadowDiagnosticEvent
) {
    val accent = when (event.eventType) {
        ShadowDiagnosticEventType.SESSION_ROTATED -> EmeraldPrimary
        ShadowDiagnosticEventType.SESSION_PRESERVED -> CyanSecondary
        ShadowDiagnosticEventType.STALE_LOST_IGNORED,
        ShadowDiagnosticEventType.SHADOW_SKIPPED -> AmberWarning
        ShadowDiagnosticEventType.NETWORK_LOST -> MaterialTheme.colorScheme.error
        else -> Color.White
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, GlassBorder, RoundedCornerShape(14.dp)),
        colors = CardDefaults.cardColors(containerColor = GlassCardBg),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = "${formatClockTime(event.timestamp)} — ${event.eventType.name}",
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                color = accent
            )

            if (event.eventType == ShadowDiagnosticEventType.PORTAL_NOTIFICATION) {
                EventLine("Session preserved", if (!event.sessionChanged) "نعم" else "لا")
                EventLine("Trusted SSID replaced", if (event.trustedSsidReplaced) "نعم" else "لا")
            }

            EventLine("SSID", event.ssid.ifBlank { "غير متاح" })
            EventLine("Provider", event.providerKey.ifBlank { "-" })
            EventLine("Session", event.shortSessionId)
            EventLine("Handle", event.networkHandle.toString())
            EventLine("Captive", if (event.isCaptive) "نعم" else "لا")
            EventLine("Validated", if (event.isValidated) "نعم" else "لا")
            EventLine("Source", event.discoverySource.name)

            if (event.maskedBssid != "-" && event.maskedBssid.isNotBlank()) {
                EventLine("BSSID", event.maskedBssid)
            }
            if (!event.ignoreReason.isNullOrBlank()) {
                EventLine("Reason", event.ignoreReason)
            }
        }
    }
}

@Composable
private fun EventLine(key: String, value: String) {
    Text(
        text = "$key: $value",
        fontFamily = JetBrainsMonoFontFamily,
        fontSize = 12.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun SilentLoginShadowSnapshotCard(
    snapshot: SilentLoginShadowSnapshot
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, EmeraldPrimary.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
            .testTag("login_attempt_diag_snapshot_card"),
        colors = CardDefaults.cardColors(containerColor = ElevatedNavyCard),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = if (snapshot.controlsLogin) {
                    "لقطة محاولة الدخول (Official Control)"
                } else {
                    "لقطة محاولة الدخول (Shadow Mode)"
                },
                style = MaterialTheme.typography.titleMedium,
                color = EmeraldPrimary,
                fontWeight = FontWeight.Bold
            )

            SnapshotRow("وضع المراقبة", snapshot.monitoringMode)
            SnapshotRow("يتحكم في الدخول", if (snapshot.controlsLogin) "نعم" else "لا")
            SnapshotRow("Official result source", snapshot.officialResultSource.ifBlank { "-" })
            SnapshotRow("Attempt ID (مختصر)", snapshot.shortAttemptId.ifBlank { "-" })
            SnapshotRow("Session ID (مختصر)", snapshot.shortSessionId.ifBlank { "-" })
            SnapshotRow("SSID", snapshot.ssid.ifBlank { "غير متاح" })
            SnapshotRow("Provider", snapshot.providerKey.ifBlank { "-" })
            SnapshotRow("Login mode", snapshot.loginMode.ifBlank { "-" })
            SnapshotRow("State", snapshot.state.ifBlank { "-" })
            SnapshotRow("Portal host (منقح)", snapshot.portalHost.ifBlank { "-" })
            SnapshotRow("Started at", SilentLoginShadowDiagnosticStore.formatTimeOrDash(snapshot.startedAtMs))
            SnapshotRow("Submitted at", SilentLoginShadowDiagnosticStore.formatTimeOrDash(snapshot.submittedAtMs))
            SnapshotRow("Finished at", SilentLoginShadowDiagnosticStore.formatTimeOrDash(snapshot.finishedAtMs))
            SnapshotRow("Form detected", if (snapshot.formDetected) "نعم" else "لا")
            SnapshotRow("Code filled", if (snapshot.codeFilled) "نعم" else "لا")
            SnapshotRow("Submit clicked", if (snapshot.submitClicked) "نعم" else "لا")
            SnapshotRow("Moved away from login", if (snapshot.movedAwayFromLogin) "نعم" else "لا")
            SnapshotRow(
                "Internet check passed",
                when (snapshot.internetCheckPassed) {
                    true -> "نعم"
                    false -> "لا"
                    null -> "-"
                }
            )
            SnapshotRow(
                "Verification evidence",
                if (snapshot.verificationEvidences.isEmpty()) {
                    "-"
                } else {
                    snapshot.verificationEvidences.joinToString(", ")
                }
            )
            SnapshotRow("Failure reason", snapshot.failureReason.ifBlank { "-" })
            SnapshotRow("Final result", snapshot.finalResult.ifBlank { "-" })
            SnapshotRow("Already authenticated", if (snapshot.alreadyAuthenticated) "نعم" else "لا")
            SnapshotRow("Card submitted", if (snapshot.submitClicked) "نعم" else "لا")
            SnapshotRow("Should save last card", if (snapshot.shouldSaveLastCard) "نعم" else "لا")
            SnapshotRow("Save last card result", snapshot.saveLastCardResult.ifBlank { "-" })
            SnapshotRow("Balance source", snapshot.balanceSource.ifBlank { "-" })
            SnapshotRow(
                "Final side effects executed",
                if (snapshot.finalSideEffectsExecuted) "نعم" else "لا"
            )
            SnapshotRow(
                "Duplicate terminal callbacks ignored",
                snapshot.duplicateTerminalCallbacksIgnored.toString()
            )
            SnapshotRow("Reason", snapshot.reason.ifBlank { "-" })
            SnapshotRow("Balance (منقح)", snapshot.balanceSummary.ifBlank { "-" })
            SnapshotRow("Card (مخفي)", snapshot.maskedCardCode.ifBlank { "-" })
        }
    }
}

@Composable
private fun SilentLoginShadowEventCard(
    event: SilentLoginShadowEvent
) {
    val accent = when (event.eventType) {
        SilentLoginShadowEventType.SUCCESS_OBSERVED,
        SilentLoginShadowEventType.ALREADY_AUTHENTICATED_DETECTED,
        SilentLoginShadowEventType.BALANCE_EXTRACTED -> EmeraldPrimary
        SilentLoginShadowEventType.SUCCESS_OBSERVED_WITH_WEAK_EVIDENCE,
        SilentLoginShadowEventType.CARD_NOT_SUBMITTED,
        SilentLoginShadowEventType.LAST_CARD_SAVE_SKIPPED_ALREADY_AUTHENTICATED_NO_SUBMIT,
        SilentLoginShadowEventType.START_REJECTED_ACTIVE_ATTEMPT,
        SilentLoginShadowEventType.STALE_CALLBACK_REJECTED,
        SilentLoginShadowEventType.TERMINAL_CALLBACK_IGNORED,
        SilentLoginShadowEventType.NEEDS_USER_ACTION_OBSERVED,
        SilentLoginShadowEventType.BALANCE_NOT_AVAILABLE,
        SilentLoginShadowEventType.SHADOW_SKIPPED -> AmberWarning
        SilentLoginShadowEventType.FAILURE_OBSERVED,
        SilentLoginShadowEventType.LAST_CARD_SAVE_FAILED,
        SilentLoginShadowEventType.CANCELLED_OBSERVED,
        SilentLoginShadowEventType.SHADOW_ERROR_CONTAINED -> MaterialTheme.colorScheme.error
        else -> CyanSecondary
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, GlassBorder, RoundedCornerShape(14.dp)),
        colors = CardDefaults.cardColors(containerColor = GlassCardBg),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = "${SilentLoginShadowDiagnosticStore.formatClockTime(event.timestamp)} — ${event.eventType.name}",
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                color = accent
            )
            EventLine("Attempt / Session", "${event.shortAttemptId} / ${event.shortSessionId}")
            EventLine("Mode / State", "${event.loginMode.ifBlank { "-" }} / ${event.state}")
            if (event.ssid.isNotBlank()) EventLine("SSID", event.ssid)
            if (event.providerKey.isNotBlank()) EventLine("Provider", event.providerKey)
            if (event.portalHost.isNotBlank()) EventLine("Portal host", event.portalHost)
            if (event.maskedCardCode.isNotBlank()) EventLine("Card", event.maskedCardCode)
            if (event.balanceSummary.isNotBlank()) EventLine("Balance", event.balanceSummary)
            EventLine(
                "Flags",
                "form=${event.formDetected}, filled=${event.codeFilled}, submit=${event.submitClicked}, moved=${event.movedAwayFromLogin}, alreadyAuth=${event.alreadyAuthenticated}, saveLast=${event.shouldSaveLastCard}"
            )
            if (event.verificationEvidences.isNotEmpty()) {
                EventLine("Evidence", event.verificationEvidences.joinToString(", "))
            }
            if (!event.failureReason.isNullOrBlank()) {
                EventLine("Failure reason", event.failureReason)
            }
            if (!event.finalResult.isNullOrBlank()) {
                EventLine("Final result", event.finalResult)
            }
            if (!event.reason.isNullOrBlank()) {
                EventLine("Reason", event.reason)
            }
        }
    }
}

internal fun resolveSsidUnavailableReason(
    context: Context,
    appAvailable: Boolean,
    session: NetworkSession
): String? {
    if (!appAvailable) return "Context غير متوقع."
    if (!session.isWifiConnected) return "لا توجد شبكة Wi-Fi متصلة."
    if (!session.isSsidMissing) return null
    val locationGranted = runCatching { PermissionHelper.isLocationGranted(context) }.getOrDefault(true)
    if (!locationGranted) return "صلاحية Wi-Fi غير متاحة."
    val locationEnabled = runCatching { PermissionHelper.isLocationEnabled(context) }.getOrDefault(true)
    if (!locationEnabled) return "الموقع متوقف."
    return "النظام أعاد unknown SSID."
}

private fun buildSafeReport(
    store: NetworkSessionShadowDiagnosticStore?,
    lastCardStore: LastCardDiagnosticStore?,
    silentLoginStore: SilentLoginShadowDiagnosticStore?,
    session: NetworkSession,
    reason: String?
): String {
    return runCatching {
        val networkSection = store?.exportSafeSummary(
            currentSession = session,
            ssidUnavailableReason = reason
        ) ?: "Context غير متوقع: تعذر الوصول إلى مخزن تشخيص جلسة الشبكة."
        val silentLoginSection = silentLoginStore?.exportSafeSummary().orEmpty()
        val lastCardSection = lastCardStore?.exportSafeSummary().orEmpty()
        val switchSection = WifiSignalOptimizer.lastSwitchDiagnostic.value?.toSafeSummary().orEmpty()
        listOf(networkSection, silentLoginSection, lastCardSection, switchSection)
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
    }.getOrDefault("تعذر تجهيز تقرير تشخيص جلسة الشبكة.")
}

private fun copyDiagnosticReport(context: Context, report: String) {
    runCatching {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("Karti Shadow Diagnostics", report))
        Toast.makeText(context, "تم نسخ تقرير تشخيص الشبكة", Toast.LENGTH_SHORT).show()
    }.onFailure {
        Toast.makeText(context, "تعذر نسخ التقرير", Toast.LENGTH_SHORT).show()
    }
}

private fun shareDiagnosticReport(context: Context, report: String) {
    runCatching {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "تشخيص جلسة الشبكة وآخر كرت — كرتي")
            putExtra(Intent.EXTRA_TEXT, report)
        }
        val chooser = Intent.createChooser(shareIntent, "مشاركة تقرير تشخيص الشبكة").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }.onFailure {
        copyDiagnosticReport(context, report)
    }
}

private fun formatClockTime(timestampMs: Long): String {
    return runCatching {
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(timestampMs))
    }.getOrDefault("--:--:--")
}
