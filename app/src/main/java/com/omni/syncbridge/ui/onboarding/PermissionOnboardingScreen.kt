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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.BluetoothSearching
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
import androidx.compose.material3.FilledTonalIconButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs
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

    fun goPrevious() {
        val prev = pagerState.currentPage - 1
        if (prev >= 0) scope.launch { pagerState.animateScrollToPage(prev) }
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

    // Animated Material 3 Circular Background Shapes (Zero Triangles)
    val infiniteTransition = rememberInfiniteTransition(label = "onboarding_circles")
    val orbitAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 20000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "circle_orbit"
    )
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 0.86f,
        targetValue = 1.14f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "circle_pulse"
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

            // Pure Material UI Circular Shapes Background Animation
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val minDim = size.minDimension
                val rad = Math.toRadians(orbitAngle.toDouble())

                // Top-left pulsing concentric circular rings
                val c1 = Offset(
                    x = w * 0.20f + (cos(rad) * 14.dp.toPx()).toFloat(),
                    y = h * 0.20f + (sin(rad) * 14.dp.toPx()).toFloat()
                )
                val r1 = minDim * 0.14f * pulseScale
                drawCircle(
                    color = primaryColor.copy(alpha = 0.08f),
                    radius = r1,
                    center = c1
                )
                drawCircle(
                    color = primaryColor.copy(alpha = 0.13f),
                    radius = r1 * 1.24f,
                    center = c1,
                    style = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round)
                )

                // Top-right orbiting circular tonal ring
                val c2 = Offset(
                    x = w * 0.80f - (sin(rad) * 16.dp.toPx()).toFloat(),
                    y = h * 0.24f + (cos(rad) * 12.dp.toPx()).toFloat()
                )
                val r2 = minDim * 0.11f * (2f - pulseScale)
                drawCircle(
                    color = secondaryColor.copy(alpha = 0.10f),
                    radius = r2,
                    center = c2,
                    style = Stroke(width = 8.dp.toPx(), cap = StrokeCap.Round)
                )
                drawCircle(
                    color = secondaryColor.copy(alpha = 0.06f),
                    radius = r2 * 0.65f,
                    center = c2
                )

                // Bottom-right soft circular aura & ring
                val c3 = Offset(
                    x = w * 0.78f + (cos(rad * 0.8) * 18.dp.toPx()).toFloat(),
                    y = h * 0.78f - (sin(rad * 0.8) * 18.dp.toPx()).toFloat()
                )
                val r3 = minDim * 0.15f * pulseScale
                drawCircle(
                    color = tertiaryColor.copy(alpha = 0.08f),
                    radius = r3,
                    center = c3
                )
                drawCircle(
                    color = tertiaryColor.copy(alpha = 0.14f),
                    radius = r3 * 0.78f,
                    center = c3,
                    style = Stroke(width = 7.dp.toPx(), cap = StrokeCap.Round)
                )

                // Bottom-left subtle circular accent orb
                val c4 = Offset(
                    x = w * 0.18f - (sin(rad) * 12.dp.toPx()).toFloat(),
                    y = h * 0.76f + (cos(rad) * 12.dp.toPx()).toFloat()
                )
                drawCircle(
                    color = primaryColor.copy(alpha = 0.09f),
                    radius = minDim * 0.09f,
                    center = c4,
                    style = Stroke(width = 5.dp.toPx())
                )
            }

            Surface(
                shape = if (isWideTablet) RoundedCornerShape(32.dp) else RoundedCornerShape(0.dp),
                color = if (isWideTablet) {
                    MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.94f)
                } else {
                    MaterialTheme.colorScheme.surface.copy(alpha = 0f)
                },
                tonalElevation = if (isWideTablet) 4.dp else 0.dp,
                modifier = Modifier
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
                    .padding(horizontal = if (isWideTablet) 24.dp else 0.dp, vertical = if (isWideTablet) 20.dp else 0.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 16.dp),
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
                        contentPadding = PaddingValues(horizontal = 4.dp),
                        pageSpacing = 14.dp,
                        modifier = Modifier
                            .weight(1f, fill = !isWideTablet)
                            .fillMaxWidth()
                            .testTag("onboarding_horizontal_pager")
                    ) { pageIndex ->
                        val step = steps[pageIndex]
                        val alreadyGranted = remember(pageIndex, refreshTick) {
                            PermissionRequirementChecker.isOnboardingStepSatisfied(context, step)
                        }
                        // Cubic Scale & 3D Depth Transition Effect
                        val pageOffset = (pagerState.currentPage - pageIndex) + pagerState.currentPageOffsetFraction
                        val absOffset = abs(pageOffset).coerceIn(0f, 1f)
                        val cubicProgress = 1f - (absOffset * absOffset * (3f - 2f * absOffset))
                        val scaleFactor = 0.88f + (0.12f * cubicProgress)
                        val alphaFactor = 0.45f + (0.55f * cubicProgress)

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .graphicsLayer {
                                    scaleX = scaleFactor
                                    scaleY = scaleFactor
                                    alpha = alphaFactor
                                    rotationY = pageOffset * -12f
                                    cameraDistance = 14f * density
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            OnboardingStepCard(
                                step = step,
                                alreadyGranted = alreadyGranted,
                                isActivePage = pagerState.currentPage == pageIndex
                            )
                        }
                    }

                    // Bottom Navigation Controls: Previous / Dots / Next + Grant Now
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .widthIn(max = 380.dp)
                                .fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilledTonalIconButton(
                                onClick = { goPrevious() },
                                enabled = pagerState.currentPage > 0,
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("onboarding_prev_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Previous Step"
                                )
                            }

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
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
                                            .clickable {
                                                scope.launch { pagerState.animateScrollToPage(idx) }
                                            }
                                    )
                                }
                            }

                            FilledTonalIconButton(
                                onClick = { advanceOrFinish() },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("onboarding_next_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                    contentDescription = if (pagerState.currentPage == steps.lastIndex) "Finish" else "Next Step"
                                )
                            }
                        }

                        val activeStep = steps[pagerState.currentPage]
                        val missingRuntime = activeStep.runtimePermissions.filter {
                            !PermissionRequirementChecker.hasPerm(context, it)
                        }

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
                            val isStepReady = PermissionRequirementChecker.isOnboardingStepSatisfied(context, activeStep)
                            val buttonLabel = when {
                                pagerState.currentPage == steps.lastIndex && isStepReady -> "Finish Setup"
                                isStepReady -> "Continue"
                                else -> "Grant Now"
                            }
                            AnimatedContent(
                                targetState = buttonLabel,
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
    isActivePage: Boolean
) {
    ElevatedCard(
        shape = RoundedCornerShape(30.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f)
        ),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 4.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .testTag("onboarding_step_${step.id}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Circular Material 3 Icon Badge
            Surface(
                shape = CircleShape,
                color = if (alreadyGranted) MaterialTheme.colorScheme.tertiaryContainer
                else MaterialTheme.colorScheme.primaryContainer,
                border = BorderStroke(
                    width = 1.5.dp,
                    color = if (alreadyGranted) MaterialTheme.colorScheme.tertiary.copy(alpha = 0.35f)
                    else MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                ),
                modifier = Modifier.size(64.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (alreadyGranted) Icons.Default.CheckCircle else iconForStep(step.id),
                        contentDescription = step.title,
                        tint = if (alreadyGranted) MaterialTheme.colorScheme.onTertiaryContainer
                        else MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(30.dp)
                    )
                }
            }

            // Single Crisp Title (No redundant sub-heading text above the scene)
            Text(
                text = step.title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )

            // Tile-Textured Step Animation Scene (Zero black box)
            OnboardingScene(
                stepId = step.id,
                isActive = isActivePage
            )

            // Always-Visible Inline Permission Pills (Dropdown removed as requested)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("onboarding_inline_badges_${step.id}")
            ) {
                step.badgeLabels.forEach { badge ->
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.78f),
                        border = BorderStroke(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                        )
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
    "bluetooth_wifi" -> Icons.AutoMirrored.Filled.BluetoothSearching
    "calls_contacts" -> Icons.Default.Call
    "sms_otp" -> Icons.Default.Sms
    "storage_files" -> Icons.Default.FolderShared
    else -> Icons.Default.NotificationsActive
}
