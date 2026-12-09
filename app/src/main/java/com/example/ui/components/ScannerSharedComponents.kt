package com.example.ui.components

import android.annotation.SuppressLint
import android.util.Size
import android.view.MotionEvent
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.style.TextOverflow
import com.example.service.SilentLoginState
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CoralError
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.example.ocr.OcrAnalyzer
import com.example.ocr.OcrScanState
import com.example.service.CardDispatchCoordinator
import com.example.service.ViewfinderOverlay
import com.example.ui.theme.CyanSecondary
import com.example.ui.theme.DeepNavySurface
import com.example.ui.theme.ElevatedNavyCard
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.MidnightBg
import com.example.utils.QrBeamCodec
import kotlinx.coroutines.delay
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * High-resolution CameraX viewfinder with tap-to-focus, automatic center focus,
 * and quick zoom presets (1x, 1.5x, 2x, 3x) for crisp distant/small card OCR.
 */
@SuppressLint("ClickableViewAccessibility")
@Composable
fun CameraScannerViewfinderBox(
    lifecycleOwner: LifecycleOwner,
    cameraExecutor: ExecutorService,
    ocrAnalyzer: OcrAnalyzer,
    torchEnabled: Boolean,
    scanState: OcrScanState,
    onBoundCameraChanged: (Camera?) -> Unit,
    modifier: Modifier = Modifier
) {
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var selectedZoom by remember { mutableFloatStateOf(1f) }
    var maxZoom by remember { mutableFloatStateOf(3f) }
    var focusTapOffset by remember { mutableStateOf<Offset?>(null) }

    LaunchedEffect(focusTapOffset) {
        if (focusTapOffset != null) {
            delay(900L)
            focusTapOffset = null
        }
    }

    LaunchedEffect(selectedZoom, boundCamera) {
        val cam = boundCamera ?: return@LaunchedEffect
        val clamped = selectedZoom.coerceIn(1f, maxZoom)
        cam.cameraControl.setZoomRatio(clamped)
    }

    LaunchedEffect(torchEnabled, boundCamera) {
        boundCamera?.cameraControl?.enableTorch(torchEnabled)
    }

    Box(modifier = modifier.background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                val previewView = PreviewView(ctx).apply {
                    scaleType = PreviewView.ScaleType.FILL_CENTER
                }

                previewView.setOnTouchListener { view, event ->
                    if (event.action == MotionEvent.ACTION_UP) {
                        val cam = boundCamera
                        if (cam != null) {
                            val point = previewView.meteringPointFactory.createPoint(event.x, event.y)
                            val action = FocusMeteringAction.Builder(
                                point,
                                FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
                            )
                                .setAutoCancelDuration(4, TimeUnit.SECONDS)
                                .build()
                            cam.cameraControl.startFocusAndMetering(action)
                            focusTapOffset = Offset(event.x, event.y)
                        }
                        view.performClick()
                    }
                    true
                }

                val providerFuture = ProcessCameraProvider.getInstance(ctx)
                providerFuture.addListener({
                    val provider = providerFuture.get()
                    val previewResolutionSelector = ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                Size(1920, 1080),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                            )
                        )
                        .build()

                    val analysisResolutionSelector = ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                Size(1280, 720),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                            )
                        )
                        .build()

                    val preview = Preview.Builder()
                        .setResolutionSelector(previewResolutionSelector)
                        .build()
                        .also {
                            it.surfaceProvider = previewView.surfaceProvider
                        }

                    val analysis = ImageAnalysis.Builder()
                        .setResolutionSelector(analysisResolutionSelector)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                        .also {
                            it.setAnalyzer(cameraExecutor, ocrAnalyzer)
                        }

                    runCatching {
                        provider.unbindAll()
                        val camera = provider.bindToLifecycle(
                            lifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            preview,
                            analysis
                        )
                        boundCamera = camera
                        onBoundCameraChanged(camera)
                        maxZoom = camera.cameraInfo.zoomState.value?.maxZoomRatio?.coerceAtMost(4f) ?: 3f
                        camera.cameraControl.enableTorch(torchEnabled)

                        // Trigger initial center focus for crisp macro/card capture
                        previewView.post {
                            if (previewView.width > 0 && previewView.height > 0) {
                                val centerPoint = previewView.meteringPointFactory.createPoint(
                                    previewView.width / 2f,
                                    previewView.height / 2f
                                )
                                val action = FocusMeteringAction.Builder(
                                    centerPoint,
                                    FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
                                )
                                    .setAutoCancelDuration(3, TimeUnit.SECONDS)
                                    .build()
                                camera.cameraControl.startFocusAndMetering(action)
                            }
                        }
                    }
                }, ContextCompat.getMainExecutor(ctx))

                previewView
            },
            modifier = Modifier.fillMaxSize()
        )

        ViewfinderOverlay(
            isLocked = scanState is OcrScanState.Locked,
            isLowLight = (scanState as? OcrScanState.Scanning)?.isLowLight == true,
            modifier = Modifier.fillMaxSize()
        )

        // Tap-to-focus indicator ring
        focusTapOffset?.let { tap ->
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawCircle(
                    color = EmeraldPrimary.copy(alpha = 0.9f),
                    radius = 28.dp.toPx(),
                    center = tap,
                    style = Stroke(width = 2.5.dp.toPx())
                )
            }
        }

        // Quick zoom pills for distant / small cards
        val zoomOptions = remember(maxZoom) {
            listOf(1f, 1.5f, 2f, 3f).filter { it <= maxZoom + 0.05f }
        }
        if (zoomOptions.size > 1) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 10.dp)
                    .clip(RoundedCornerShape(50))
                    .background(MidnightBg.copy(alpha = 0.72f))
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                zoomOptions.forEach { zoom ->
                    val isSelected = kotlin.math.abs(selectedZoom - zoom) < 0.15f
                    val label = if (zoom == 1.5f) "1.5x" else "${zoom.toInt()}x"
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(if (isSelected) EmeraldPrimary else Color.Transparent)
                            .clickable { selectedZoom = zoom }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = if (isSelected) MidnightBg else Color.White
                        )
                    }
                }
            }
        }
    }
}

/**
 * Editable confirmation panel shown after OCR extracts a card code (camera or gallery),
 * letting the user verify/edit the code or connect directly.
 */
@Composable
fun ScannedCodeReviewPanel(
    initialCode: String,
    confidence: Float,
    alternatives: List<String>,
    sourceLabel: String,
    rescanLabel: String = "إعادة المسح",
    networkName: String = "",
    onShareBeam: ((String) -> Unit)? = null,
    onSilentLogin: ((String) -> Unit)? = null,
    onConnectDirect: (String) -> Unit,
    onCopyOnly: (String) -> Unit,
    onRescan: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var editedCode by rememberSaveable(initialCode) { mutableStateOf(initialCode) }
    var showLocalBeamModal by rememberSaveable { mutableStateOf(false) }
    val trimmedCode = editedCode.trim()
    val resolvedNetwork = remember(networkName) {
        networkName.trim().ifBlank { CardDispatchCoordinator.detectedNetworkName.value }
    }
    val confidencePct = (confidence.coerceIn(0f, 1f) * 100f).roundToInt()

    val codeFormatDescription = remember(trimmedCode) {
        when {
            trimmedCode.isEmpty() -> "أدخل رمز الكرت"
            trimmedCode.all { it.isDigit() } -> "${trimmedCode.length} أرقام"
            trimmedCode.any { it.isDigit() } && trimmedCode.any { it.isLetter() } ->
                "${trimmedCode.length} أحرف وأرقام"
            else -> "${trimmedCode.length} خانات"
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, EmeraldPrimary.copy(alpha = 0.55f), RoundedCornerShape(22.dp)),
        shape = RoundedCornerShape(22.dp),
        color = DeepNavySurface,
        tonalElevation = 8.dp
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = EmeraldPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                    Column {
                        Text(
                            text = "مراجعة رقم الكرت المستخرج",
                            style = MaterialTheme.typography.titleMedium,
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "المصدر: $sourceLabel • دقة التعرّف $confidencePct%",
                            style = MaterialTheme.typography.labelSmall,
                            color = CyanSecondary
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(50),
                    color = ElevatedNavyCard
                ) {
                    Text(
                        text = codeFormatDescription,
                        style = MaterialTheme.typography.labelSmall,
                        color = EmeraldPrimary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            // Editable Monospace Code Input
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                OutlinedTextField(
                    value = editedCode,
                    onValueChange = { next ->
                        editedCode = next.filter { !it.isWhitespace() }.take(24)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("review_code_input"),
                    singleLine = true,
                    textStyle = TextStyle(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 23.sp,
                        letterSpacing = 1.8.sp,
                        color = Color.White
                    ),
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = "تعديل الرقم",
                            tint = CyanSecondary
                        )
                    },
                    trailingIcon = {
                        if (editedCode.isNotEmpty()) {
                            IconButton(
                                onClick = { editedCode = "" },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Clear,
                                    contentDescription = "مسح النص",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (trimmedCode.length >= 4) {
                                onConnectDirect(trimmedCode)
                            }
                        }
                    ),
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = EmeraldPrimary,
                        unfocusedBorderColor = CyanSecondary.copy(alpha = 0.55f),
                        focusedContainerColor = ElevatedNavyCard,
                        unfocusedContainerColor = ElevatedNavyCard,
                        cursorColor = EmeraldPrimary
                    )
                )
            }

            Text(
                text = "يمكنك تعديل أي رقم أو حرف يدوياً قبل الاتصال المباشر.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Optional alternative candidates detected on the card
            AnimatedVisibility(
                visible = alternatives.isNotEmpty(),
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "خيارات أخرى رُصدت على البطاقة:",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        alternatives.forEach { alt ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (trimmedCode == alt) EmeraldPrimary.copy(alpha = 0.2f) else ElevatedNavyCard,
                                modifier = Modifier
                                    .border(
                                        1.dp,
                                        if (trimmedCode == alt) EmeraldPrimary else Color.White.copy(alpha = 0.12f),
                                        RoundedCornerShape(12.dp)
                                    )
                                    .clickable { editedCode = alt }
                            ) {
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    Text(
                                        text = alt,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (onSilentLogin != null) {
                // Option 1: Silent Login in background (Primary CTA)
                Button(
                    onClick = {
                        if (trimmedCode.length >= 4) {
                            onSilentLogin(trimmedCode)
                        }
                    },
                    enabled = trimmedCode.length >= 4,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("review_silent_login_button"),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EmeraldPrimary,
                        contentColor = MidnightBg
                    )
                ) {
                    Icon(
                        imageVector = Icons.Default.Bolt,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "دخول صامت ⚡",
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                }

                // Option 2 & 3: Login & Preview + Copy
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilledTonalButton(
                        onClick = {
                            if (trimmedCode.length >= 4) {
                                onConnectDirect(trimmedCode)
                            }
                        },
                        enabled = trimmedCode.length >= 4,
                        modifier = Modifier
                            .weight(1.2f)
                            .height(48.dp)
                            .testTag("review_connect_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Visibility,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = CyanSecondary
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "دخول ومعاينة 👁️",
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    FilledTonalButton(
                        onClick = {
                            if (trimmedCode.isNotEmpty()) {
                                onCopyOnly(trimmedCode)
                            }
                        },
                        enabled = trimmedCode.isNotEmpty(),
                        modifier = Modifier
                            .weight(0.8f)
                            .height(48.dp)
                            .testTag("review_copy_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "نسخ 📋",
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilledTonalButton(
                        onClick = {
                            if (trimmedCode.isNotEmpty()) {
                                if (onShareBeam != null) {
                                    onShareBeam(trimmedCode)
                                } else {
                                    showLocalBeamModal = true
                                }
                            }
                        },
                        enabled = trimmedCode.isNotEmpty(),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("review_share_beam_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.QrCode2,
                            contentDescription = null,
                            tint = CyanSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "مشاركة الكرت 🔗",
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    OutlinedButton(
                        onClick = onRescan,
                        modifier = Modifier
                            .weight(0.85f)
                            .height(48.dp)
                            .testTag("review_rescan_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = rescanLabel,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            } else {
                // Primary Direct Connect CTA
                Button(
                    onClick = {
                        if (trimmedCode.length >= 4) {
                            onConnectDirect(trimmedCode)
                        }
                    },
                    enabled = trimmedCode.length >= 4,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("review_connect_button"),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EmeraldPrimary,
                        contentColor = MidnightBg
                    )
                ) {
                    Icon(
                        imageVector = Icons.Default.Wifi,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "اتصال مباشر",
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                }

                // Secondary Row: Copy & Rescan
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilledTonalButton(
                        onClick = {
                            if (trimmedCode.isNotEmpty()) {
                                onCopyOnly(trimmedCode)
                            }
                        },
                        enabled = trimmedCode.isNotEmpty(),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("review_copy_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("نسخ فقط", fontWeight = FontWeight.SemiBold)
                    }

                    OutlinedButton(
                        onClick = onRescan,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("review_rescan_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(rescanLabel, fontWeight = FontWeight.SemiBold)
                    }
                }

                FilledTonalButton(
                    onClick = {
                        if (trimmedCode.isNotEmpty()) {
                            if (onShareBeam != null) {
                                onShareBeam(trimmedCode)
                            } else {
                                showLocalBeamModal = true
                            }
                        }
                    },
                    enabled = trimmedCode.isNotEmpty(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("review_share_beam_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.QrCode2,
                        contentDescription = null,
                        tint = CyanSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("مشاركة الكرت 🔗", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    if (showLocalBeamModal && onShareBeam == null && trimmedCode.isNotEmpty()) {
        CardBeamQrModal(
            code = trimmedCode,
            networkName = resolvedNetwork,
            onCopyCode = { onCopyOnly(it) },
            onShareText = { c, n -> QrBeamCodec.shareCardAsText(context, c, n) },
            onDismiss = { showLocalBeamModal = false }
        )
    }
}

/**
 * Animated floating Status Pill displaying live silent portal login progress,
 * internet connection confirmation, or exact portal error feedback.
 */
@Composable
fun SilentLoginStatusPill(
    state: SilentLoginState,
    onOpenPortal: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (state is SilentLoginState.Idle) return

    val borderColor by animateColorAsState(
        targetValue = when (state) {
            is SilentLoginState.Connecting -> CyanSecondary.copy(alpha = 0.75f)
            is SilentLoginState.Success -> EmeraldPrimary.copy(alpha = 0.90f)
            is SilentLoginState.Error -> CoralError.copy(alpha = 0.85f)
            is SilentLoginState.Idle -> Color.Transparent
        },
        label = "silentPillBorder"
    )

    val containerColor by animateColorAsState(
        targetValue = when (state) {
            is SilentLoginState.Connecting -> DeepNavySurface
            is SilentLoginState.Success -> DeepNavySurface
            is SilentLoginState.Error -> DeepNavySurface
            is SilentLoginState.Idle -> DeepNavySurface
        },
        label = "silentPillBg"
    )

    val cornerShape = if (state is SilentLoginState.Success) {
        RoundedCornerShape(22.dp)
    } else {
        RoundedCornerShape(28.dp)
    }

    Surface(
        modifier = modifier
            .widthIn(min = 240.dp, max = 380.dp)
            .clip(cornerShape)
            .border(1.5.dp, borderColor, cornerShape)
            .testTag("silent_login_status_pill"),
        shape = cornerShape,
        color = containerColor,
        shadowElevation = 12.dp,
        tonalElevation = 10.dp
    ) {
        AnimatedContent(
            targetState = state,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "silentPillContent"
        ) { current ->
            when (current) {
                is SilentLoginState.Connecting -> {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = CyanSecondary,
                            strokeWidth = 2.5.dp
                        )
                        Column(modifier = Modifier.weight(1f, fill = false)) {
                            Text(
                                text = current.phaseText,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = buildString {
                                    append(current.code)
                                    if (current.networkName.isNotBlank()) {
                                        append(" • ")
                                        append(current.networkName)
                                    }
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = CyanSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                is SilentLoginState.Success -> {
                    val hasBalanceInfo =
                        current.balanceText.isNotBlank() || current.timeLeftText.isNotBlank()
                    val autoCloseProgress = remember(current) { Animatable(1f) }
                    LaunchedEffect(current) {
                        autoCloseProgress.snapTo(1f)
                        autoCloseProgress.animateTo(
                            targetValue = 0f,
                            animationSpec = tween(durationMillis = 6000, easing = LinearEasing)
                        )
                    }

                    Column(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(EmeraldPrimary.copy(alpha = 0.16f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = EmeraldPrimary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = when {
                                            current.alreadyAuthenticated -> "✅ أنت مسجل دخول بالفعل على هذه الشبكة"
                                            hasBalanceInfo -> "✅ تم الاتصال بالشبكة"
                                            else -> "✅ تم الاتصال بالشبكة بنجاح"
                                        },
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = EmeraldPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = buildString {
                                            if (current.networkName.isNotBlank()) {
                                                append(current.networkName)
                                                append(" • ")
                                            }
                                            if (current.alreadyAuthenticated) {
                                                append("تم العثور على جلسة نشطة، لم يتم إدخال كرت جديد")
                                            } else {
                                                append("الكود: ")
                                                append(current.code)
                                            }
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White.copy(alpha = 0.78f),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                IconButton(
                                    onClick = onDismiss,
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("silent_pill_success_close")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "إغلاق الإشعار",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }

                            if (hasBalanceInfo) {
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(end = 8.dp)
                                        .border(
                                            1.dp,
                                            EmeraldPrimary.copy(alpha = 0.35f),
                                            RoundedCornerShape(14.dp)
                                        )
                                        .testTag("silent_pill_balance_capsule"),
                                    shape = RoundedCornerShape(14.dp),
                                    color = ElevatedNavyCard
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        if (current.balanceText.isNotBlank()) {
                                            Text(
                                                text = "📦 رصيدك الحالي: ${current.balanceText}",
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        if (current.timeLeftText.isNotBlank()) {
                                            Text(
                                                text = "⏳ الصلاحية المتبقية: ${current.timeLeftText}",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = CyanSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        LinearProgressIndicator(
                            progress = { autoCloseProgress.value },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .testTag("silent_pill_auto_dismiss_progress"),
                            color = EmeraldPrimary,
                            trackColor = EmeraldPrimary.copy(alpha = 0.16f)
                        )
                    }
                }

                is SilentLoginState.Error -> {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.WarningAmber,
                                contentDescription = "تنبيه خطأ البوابة",
                                tint = AmberWarning,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = current.message,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                modifier = Modifier.weight(1f),
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier
                                    .size(36.dp)
                                    .testTag("silent_pill_close")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "إغلاق",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                onClick = onOpenPortal,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                modifier = Modifier.testTag("silent_pill_open_portal")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Visibility,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = CyanSecondary
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "فتح البوابة للمعاينة",
                                    color = CyanSecondary,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                is SilentLoginState.Idle -> Unit
            }
        }
    }
}

