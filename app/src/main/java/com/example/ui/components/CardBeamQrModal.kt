package com.example.ui.components

import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrightnessHigh
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.example.ui.theme.CyanSecondary
import com.example.ui.theme.DeepNavySurface
import com.example.ui.theme.ElevatedNavyCard
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.MidnightBg
import com.example.utils.QrBeamCodec
import com.example.utils.QrMatrixData
import kotlin.math.ceil

/**
 * Offline Smart Card Beam QR Modal:
 * - Generates a structured `VOUCHER:...` QR code locally using ZXing + Compose Canvas
 * - Automatically boosts screen brightness to maximum (1.0f) while open and restores
 *   the previous brightness on close (both inside Activities/Dialogs and WindowManager Overlays)
 * - Offers Copy Code & Text Share (WhatsApp / system share sheet)
 */
@Composable
fun CardBeamQrModal(
    code: String,
    networkName: String = "",
    onCopyCode: (String) -> Unit,
    onShareText: (String, String) -> Unit,
    onDismiss: () -> Unit,
    onOverlayBrightnessChange: ((Boolean) -> Unit)? = null
) {
    val context = LocalContext.current
    val hostActivity = remember(context) { QrBeamCodec.findHostActivity(context) }

    if (hostActivity != null) {
        Dialog(
            onDismissRequest = onDismiss,
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            val view = LocalView.current
            DisposableEffect(hostActivity, view) {
                val activityWindow = hostActivity.window
                val prevActivityBrightness = activityWindow.attributes.screenBrightness
                val dialogWindow = (view.parent as? DialogWindowProvider)?.window

                runCatching {
                    activityWindow.attributes = activityWindow.attributes.apply {
                        screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
                    }
                }
                runCatching {
                    dialogWindow?.let { dw ->
                        dw.attributes = dw.attributes.apply {
                            screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
                        }
                    }
                }

                onDispose {
                    runCatching {
                        activityWindow.attributes = activityWindow.attributes.apply {
                            screenBrightness = prevActivityBrightness
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                contentAlignment = Alignment.Center
            ) {
                CardBeamQrCardContent(
                    code = code,
                    networkName = networkName,
                    onCopyCode = onCopyCode,
                    onShareText = onShareText,
                    onDismiss = onDismiss
                )
            }
        }
    } else {
        // Safe in-overlay full-screen modal for floating overlay Services (no BadTokenException)
        DisposableEffect(Unit) {
            onOverlayBrightnessChange?.invoke(true)
            onDispose {
                onOverlayBrightnessChange?.invoke(false)
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.80f))
                .padding(horizontal = 20.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center
        ) {
            CardBeamQrCardContent(
                code = code,
                networkName = networkName,
                onCopyCode = onCopyCode,
                onShareText = onShareText,
                onDismiss = onDismiss
            )
        }
    }
}

@Composable
private fun CardBeamQrCardContent(
    code: String,
    networkName: String,
    onCopyCode: (String) -> Unit,
    onShareText: (String, String) -> Unit,
    onDismiss: () -> Unit
) {
    val cleanCode = remember(code) { code.trim() }
    val cleanNetwork = remember(networkName) { networkName.trim() }
    val payload = remember(cleanCode, cleanNetwork) {
        QrBeamCodec.buildBeamPayload(cleanCode, cleanNetwork)
    }
    val qrMatrix = remember(payload) {
        QrBeamCodec.generateQrMatrix(payload)
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 420.dp)
            .border(1.5.dp, EmeraldPrimary.copy(alpha = 0.55f), RoundedCornerShape(26.dp))
            .testTag("beam_qr_modal"),
        shape = RoundedCornerShape(26.dp),
        color = DeepNavySurface,
        tonalElevation = 12.dp,
        shadowElevation = 16.dp
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(EmeraldPrimary.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.QrCode2,
                            contentDescription = null,
                            tint = EmeraldPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "شعاع الكرت السريع",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "امسح الرمز من الهاتف الآخر بدون إنترنت",
                            style = MaterialTheme.typography.labelSmall,
                            color = CyanSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("beam_qr_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "إغلاق نافذة الباركود",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Network Chip (when known)
            if (cleanNetwork.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = ElevatedNavyCard,
                    modifier = Modifier.border(
                        1.dp,
                        CyanSecondary.copy(alpha = 0.35f),
                        RoundedCornerShape(50)
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Wifi,
                            contentDescription = null,
                            tint = CyanSecondary,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "الشبكة: $cleanNetwork",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Crisp High-Contrast QR Frame
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = Color.White,
                shadowElevation = 6.dp,
                modifier = Modifier
                    .size(228.dp)
                    .border(2.dp, EmeraldPrimary.copy(alpha = 0.7f), RoundedCornerShape(22.dp))
                    .testTag("beam_qr_canvas_box")
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (qrMatrix != null) {
                        QrMatrixCanvas(
                            matrix = qrMatrix,
                            modifier = Modifier
                                .fillMaxSize()
                                .aspectRatio(1f)
                        )
                    } else {
                        Text(
                            text = "تعذر توليد الباركود",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MidnightBg
                        )
                    }
                }
            }

            // Auto Max Brightness Indicator
            Surface(
                shape = RoundedCornerShape(50),
                color = EmeraldPrimary.copy(alpha = 0.14f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.BrightnessHigh,
                        contentDescription = null,
                        tint = EmeraldPrimary,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = "تم رفع إضاءة الشاشة تلقائياً لسرعة المسح",
                        style = MaterialTheme.typography.labelSmall,
                        color = EmeraldPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            // Code Display Box
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(16.dp)),
                shape = RoundedCornerShape(16.dp),
                color = ElevatedNavyCard
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "رقم الكرت",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = cleanCode,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 24.sp,
                            letterSpacing = 2.sp,
                            color = Color.White,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.testTag("beam_qr_code_text")
                        )
                    }
                }
            }

            // Copy & Share Actions
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = { onCopyCode(cleanCode) },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("beam_qr_copy_button"),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EmeraldPrimary,
                        contentColor = MidnightBg
                    )
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("نسخ الكود", fontWeight = FontWeight.Bold)
                }

                FilledTonalButton(
                    onClick = { onShareText(cleanCode, cleanNetwork) },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("beam_qr_share_text_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = null,
                        tint = CyanSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("مشاركة كنص", fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun QrMatrixCanvas(
    matrix: QrMatrixData,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val count = matrix.size
        if (count <= 0) return@Canvas
        val cellW = size.width / count
        val cellH = size.height / count
        val drawW = ceil(cellW.toDouble()).toFloat()
        val drawH = ceil(cellH.toDouble()).toFloat()
        val moduleColor = Color(0xFF070B12)

        for (y in 0 until count) {
            for (x in 0 until count) {
                if (matrix[x, y]) {
                    drawRect(
                        color = moduleColor,
                        topLeft = Offset(x * cellW, y * cellH),
                        size = Size(drawW, drawH)
                    )
                }
            }
        }
    }
}
