package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.NetworkCheck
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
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
import com.example.session.NetworkSession
import com.example.session.diagnostics.NetworkSessionShadowDiagnosticEvent
import com.example.session.diagnostics.NetworkSessionShadowDiagnosticStore
import com.example.session.diagnostics.ShadowDiagnosticEventType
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
import kotlinx.coroutines.flow.MutableStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun NetworkSessionDiagnosticsDialog(
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val app = remember(context) { KartiApplication.fromOrNull(context) }
    val sessionRepository = app?.networkSessionRepository
    val diagnosticStore = app?.shadowDiagnosticStore

    var refreshTick by remember { mutableIntStateOf(0) }

    val emptySessionFlow = remember { MutableStateFlow(NetworkSession.Disconnected) }
    val emptyEventsFlow = remember { MutableStateFlow<List<NetworkSessionShadowDiagnosticEvent>>(emptyList()) }

    val currentSession by (sessionRepository?.currentSession ?: emptySessionFlow)
        .collectAsStateWithLifecycle()
    val events by (diagnosticStore?.events ?: emptyEventsFlow)
        .collectAsStateWithLifecycle()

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
                            imageVector = Icons.Default.NetworkCheck,
                            contentDescription = null,
                            tint = EmeraldPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "تشخيص جلسة الشبكة",
                            fontFamily = ReemKufiFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            color = Color.White
                        )
                        Text(
                            text = "وضع المراقبة الموازي Shadow Mode (منقّح)",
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
                            contentDescription = "إغلاق تشخيص جلسة الشبكة",
                            tint = Color.White
                        )
                    }
                }

                // Action Buttons (2 rows x 2 buttons for clean mobile ergonomics, >= 48dp touch targets)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = {
                                runCatching {
                                    diagnosticStore?.pruneExpired()
                                    refreshTick++
                                    Toast.makeText(context, "تم تحديث الحالة والأحداث", Toast.LENGTH_SHORT).show()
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
                                    diagnosticStore?.clear()
                                    refreshTick++
                                    Toast.makeText(context, "تم مسح أحداث التشخيص", Toast.LENGTH_SHORT).show()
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
                            Text("مسح الأحداث", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                // Snapshot + Events List
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item(key = "snapshot_card") {
                        CurrentSessionSnapshotCard(
                            session = currentSession,
                            ssidUnavailableReason = ssidUnavailableReason
                        )
                    }

                    item(key = "events_header") {
                        Text(
                            text = "سجل الأحداث (${events.size})",
                            style = MaterialTheme.typography.titleSmall,
                            color = CyanSecondary,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }

                    if (events.isEmpty()) {
                        item(key = "empty_events") {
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
                                        text = "لا توجد أحداث شبكة مسجلة بعد. اتصل بشبكة Wi-Fi ذات بوابة تسجيل دخول ثم عد إلى هذه الصفحة.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        }
                    } else {
                        val newestFirst = events.asReversed()
                        items(newestFirst) { event ->
                            ShadowDiagnosticEventCard(event = event)
                        }
                    }
                }
            }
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
private fun <T> mutableStateHolder(initial: T) = androidx.compose.runtime.mutableStateOf(initial)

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
    session: NetworkSession,
    reason: String?
): String {
    return runCatching {
        store?.exportSafeSummary(
            currentSession = session,
            ssidUnavailableReason = reason
        ) ?: "Context غير متوقع: تعذر الوصول إلى مخزن تشخيص جلسة الشبكة."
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
            putExtra(Intent.EXTRA_SUBJECT, "تشخيص جلسة الشبكة — كرتي")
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
