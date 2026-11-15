package com.omni.syncbridge.ui.onboarding

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BluetoothSearching
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FolderShared
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PermissionOnboardingScreen(
    onPermissionsUpdated: () -> Unit,
    onCompleteOnboarding: () -> Unit
) {
    val context = LocalContext.current
    val steps = remember { PermissionRequirementChecker.buildOnboardingSteps() }
    val pagerState = rememberPagerState(pageCount = { steps.size })
    val scope = rememberCoroutineScope()
    var refreshTick by remember { mutableIntStateOf(0) }

    fun advanceOrFinish() {
        val next = pagerState.currentPage + 1
        if (next < steps.size) scope.launch { pagerState.animateScrollToPage(next) }
        else onCompleteOnboarding()
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshTick++
        onPermissionsUpdated()
        advanceOrFinish()
    }
    val settingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        refreshTick++
        onPermissionsUpdated()
    }

    val infiniteTransition = rememberInfiniteTransition(label = "onboarding_shapes")
    val triangleRotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 18000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "triangle_rot"
    )
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 0.88f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_scale"
    )

    val primaryColor = MaterialTheme.colorScheme.primary
    val tertiaryColor = MaterialTheme.colorScheme.tertiary
    val secondaryColor = MaterialTheme.colorScheme.secondary

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .testTag("permission_onboarding_screen"),
        color = MaterialTheme.colorScheme.surface
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            val isWideTablet = maxWidth >= 680.dp

            // Animated Material UI Geometric Shapes Canvas Backdrop
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height

                // Top-left rotating Material triangle
                rotate(degrees = triangleRotation, pivot = Offset(w * 0.16f, h * 0.18f)) {
                    val r = size.minDimension * 0.16f * pulseScale
                    val cx = w * 0.16f
                    val cy = h * 0.18f
                    val triPath = Path().apply {
                        for (i in 0..2) {
                            val angle = Math.toRadians((i * 120.0) - 90.0)
                            val px = cx + (r * cos(angle)).toFloat()
                            val py = cy + (r * sin(angle)).toFloat()
                            if (i == 0) moveTo(px, py) else lineTo(px, py)
                        }
                        close()
                    }
                    drawPath(
                        path = triPath,
                        color = primaryColor.copy(alpha = 0.09f),
                        style = Stroke(width = 14.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }

                // Bottom-right counter-rotating Material triangle
                rotate(degrees = -triangleRotation * 0.8f, pivot = Offset(w * 0.85f, h * 0.78f)) {
                    val r = size.minDimension * 0.18f
                    val cx = w * 0.85f
                    val cy = h * 0.78f
                    val triPath = Path().apply {
                        for (i in 0..2) {
                            val angle = Math.toRadians((i * 120.0) + 30.0)
                            val px = cx + (r * cos(angle)).toFloat()
                            val py = cy + (r * sin(angle)).toFloat()
                            if (i == 0) moveTo(px, py) else lineTo(px, py)
                        }
                        close()
                    }
                    drawPath(
                        path = triPath,
                        color = tertiaryColor.copy(alpha = 0.10f),
                        style = Stroke(width = 16.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }

                // Top-right morphing squircle
                rotate(degrees = triangleRotation * 0.5f, pivot = Offset(w * 0.82f, h * 0.22f)) {
                    val sqSize = size.minDimension * 0.19f * pulseScale
                    drawRoundRect(
                        color = secondaryColor.copy(alpha = 0.08f),
                        topLeft = Offset(w * 0.82f - sqSize / 2f, h * 0.22f - sqSize / 2f),
                        size = Size(sqSize, sqSize),
                        cornerRadius = CornerRadius(sqSize * 0.34f, sqSize * 0.34f),
                        style = Stroke(width = 10.dp.toPx())
                    )
                }
            }

            // Constrained Centered Container (optimized for both phone & landscape tablet)
            Surface(
                shape = if (isWideTablet) RoundedCornerShape(32.dp) else RoundedCornerShape(0.dp),
                color = if (isWideTablet) {
                    MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.92f)
                } else {
                    MaterialTheme.colorScheme.surface.copy(alpha = 0f)
                },
                tonalElevation = if (isWideTablet) 4.dp else 0.dp,
                modifier = Modifier
                    .widthIn(max = 500.dp)
                    .fillMaxWidth()
                    .padding(horizontal = if (isWideTablet) 24.dp else 0.dp, vertical = if (isWideTablet) 20.dp else 0.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 22.dp, vertical = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "SyncBridge Setup",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer
                        ) {
                            Text(
                                text = "Step ${pagerState.currentPage + 1} of ${steps.size}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                            )
                        }
                    }

                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier
                            .weight(1f, fill = !isWideTablet)
                            .fillMaxWidth()
                            .testTag("onboarding_horizontal_pager")
                    ) { pageIndex ->
                        val step = steps[pageIndex]
                        val alreadyGranted = remember(pageIndex, refreshTick) {
                            PermissionRequirementChecker.isOnboardingStepSatisfied(context, step)
                        }
                        OnboardingStepCard(
                            step = step,
                            alreadyGranted = alreadyGranted,
                            rotationDegrees = triangleRotation,
                            pulseScale = pulseScale
                        )
                    }

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            repeat(steps.size) { idx ->
                                val selected = pagerState.currentPage == idx
                                val width by animateDpAsState(if (selected) 26.dp else 8.dp, label = "dot")
                                Box(
                                    modifier = Modifier
                                        .height(8.dp)
                                        .width(width)
                                        .clip(CircleShape)
                                        .background(
                                            if (selected) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.outlineVariant
                                        )
                                )
                            }
                        }

                        val activeStep = steps[pagerState.currentPage]
                        val missingRuntime = activeStep.runtimePermissions.filter {
                            !PermissionRequirementChecker.hasPerm(context, it)
                        }

                        // Pill-shaped Material 3 Primary Action Button (constrained width so never stretched)
                        Button(
                            onClick = {
                                val settingsIntent = PermissionRequirementChecker.resolveStepSettingsIntent(context, activeStep)
                                when {
                                    missingRuntime.isNotEmpty() -> permissionLauncher.launch(missingRuntime.toTypedArray())
                                    settingsIntent != null -> runCatching { settingsLauncher.launch(settingsIntent) }
                                        .onFailure { advanceOrFinish() }
                                    else -> advanceOrFinish()
                                }
                            },
                            modifier = Modifier
                                .widthIn(max = 380.dp)
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .testTag("onboarding_grant_now_button"),
                            shape = RoundedCornerShape(999.dp)
                        ) {
                            val isLastReady = pagerState.currentPage == steps.lastIndex &&
                                PermissionRequirementChecker.isOnboardingStepSatisfied(context, activeStep)
                            AnimatedContent(
                                targetState = if (isLastReady) "Finish Setup" else "Grant Now",
                                transitionSpec = { fadeIn() togetherWith fadeOut() },
                                label = "grant_label"
                            ) { label ->
                                Text(label, fontWeight = FontWeight.SemiBold)
                            }
                        }

                        TextButton(
                            onClick = { advanceOrFinish() },
                            modifier = Modifier
                                .widthIn(max = 380.dp)
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("onboarding_skip_button"),
                            shape = RoundedCornerShape(999.dp)
                        ) {
                            Text(
                                text = "Skip — Ask Later When Needed",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OnboardingStepCard(
    step: OnboardingStepSpec,
    alreadyGranted: Boolean,
    rotationDegrees: Float,
    pulseScale: Float
) {
    val primaryColor = MaterialTheme.colorScheme.primary
    val tertiaryColor = MaterialTheme.colorScheme.tertiary

    ElevatedCard(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.88f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .testTag("onboarding_step_${step.id}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Animated Material Shape Hero Emblem (Rotating Polygon + Squircle Halo)
            Box(
                modifier = Modifier.size(104.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val r = size.minDimension * 0.44f * pulseScale
                    rotate(degrees = rotationDegrees, pivot = Offset(cx, cy)) {
                        val tri = Path().apply {
                            for (i in 0..2) {
                                val a = Math.toRadians((i * 120.0) - 90.0)
                                val x = cx + (r * cos(a)).toFloat()
                                val y = cy + (r * sin(a)).toFloat()
                                if (i == 0) moveTo(x, y) else lineTo(x, y)
                            }
                            close()
                        }
                        drawPath(
                            path = tri,
                            color = (if (alreadyGranted) tertiaryColor else primaryColor).copy(alpha = 0.25f),
                            style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                        )
                    }
                    rotate(degrees = -rotationDegrees * 0.7f, pivot = Offset(cx, cy)) {
                        drawRoundRect(
                            color = primaryColor.copy(alpha = 0.16f),
                            topLeft = Offset(cx - r * 0.78f, cy - r * 0.78f),
                            size = Size(r * 1.56f, r * 1.56f),
                            cornerRadius = CornerRadius(20.dp.toPx(), 20.dp.toPx()),
                            style = Stroke(width = 2.5.dp.toPx())
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = if (alreadyGranted) MaterialTheme.colorScheme.tertiaryContainer
                    else MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(64.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (alreadyGranted) Icons.Default.CheckCircle else iconForStep(step.id),
                            contentDescription = step.title,
                            tint = if (alreadyGranted) MaterialTheme.colorScheme.onTertiaryContainer
                            else MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(32.dp)
                        )
                    }
                }
            }

            Text(
                text = step.title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )

            Text(
                text = step.explanation,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            // Interactive Animated Visual Flow Sketch for Calls / SMS / Discovery
            OnboardingVisualFlowSketch(
                stepId = step.id,
                pulseScale = pulseScale
            )

            // Material Shape Permission Badges (Cut/Pill geometric shapes instead of flat rectangles)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                step.badgeLabels.forEachIndexed { index, badge ->
                    val badgeShape = if (index % 2 == 0) {
                        RoundedCornerShape(999.dp)
                    } else {
                        CutCornerShape(topStart = 10.dp, bottomEnd = 10.dp, topEnd = 4.dp, bottomStart = 4.dp)
                    }
                    Surface(
                        shape = badgeShape,
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
                    ) {
                        Text(
                            text = badge,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            if (alreadyGranted) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer
                ) {
                    Text(
                        text = "Ready on this device",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun OnboardingVisualFlowSketch(
    stepId: String,
    pulseScale: Float
) {
    val primary = MaterialTheme.colorScheme.primary
    val tertiary = MaterialTheme.colorScheme.tertiary
    val outline = MaterialTheme.colorScheme.outline

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .height(68.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = when (stepId) {
                    "calls_contacts" -> "SIM Phone"
                    "sms_otp" -> "SIM SMS / OTP"
                    "storage_files" -> "Host Storage"
                    else -> "Host Device"
                },
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = primary
            )

            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp)
                    .padding(horizontal = 10.dp)
            ) {
                val midY = size.height / 2f
                drawLine(
                    color = outline.copy(alpha = 0.35f),
                    start = Offset(0f, midY),
                    end = Offset(size.width, midY),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round
                )
                // Animated signal nodes traveling across the bridge
                val dotPos = ((pulseScale - 0.88f) / 0.24f).coerceIn(0f, 1f)
                drawCircle(
                    color = primary,
                    radius = 5.dp.toPx(),
                    center = Offset(size.width * dotPos, midY)
                )
                drawCircle(
                    color = tertiary,
                    radius = 4.dp.toPx(),
                    center = Offset(size.width * (1f - dotPos), midY)
                )
            }

            Text(
                text = when (stepId) {
                    "calls_contacts" -> "Dial & Answer Here"
                    "sms_otp" -> "Instant Reply & Copy"
                    "storage_files" -> "HTTP 206 Stream"
                    else -> "Tablet / Companion"
                },
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = tertiary
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PreConnectPermissionSheet(
    scopeTitle: String,
    missingItems: List<MissingRequirementItem>,
    onRecheckRequirements: () -> Unit,
    onContinueAnyway: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val runtimeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { onRecheckRequirements() }
    val activityLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { onRecheckRequirements() }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 540.dp)
                .fillMaxWidth()
                .align(Alignment.CenterHorizontally)
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .testTag("preconnect_permission_sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Enable Required Access for $scopeTitle",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            missingItems.forEach { item ->
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(item.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = item.explanation,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        FilledTonalButton(
                            onClick = {
                                when {
                                    item.runtimePermissions.isNotEmpty() ->
                                        runtimeLauncher.launch(item.runtimePermissions.toTypedArray())
                                    item.intentAction != null -> {
                                        val intent = Intent(item.intentAction).apply {
                                            if (item.usesPackageUri) data = Uri.parse("package:${context.packageName}")
                                        }
                                        runCatching { activityLauncher.launch(intent) }
                                    }
                                }
                            },
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.testTag("enable_req_${item.id}")
                        ) { Text("Enable Now") }
                    }
                }
            }
            TextButton(
                onClick = onContinueAnyway,
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("preconnect_continue_anyway_button")
            ) { Text("Continue Anyway") }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

private fun iconForStep(id: String): ImageVector = when (id) {
    "bluetooth_wifi" -> Icons.Default.BluetoothSearching
    "calls_contacts" -> Icons.Default.Call
    "sms_otp" -> Icons.Default.Sms
    "storage_files" -> Icons.Default.FolderShared
    else -> Icons.Default.NotificationsActive
}
