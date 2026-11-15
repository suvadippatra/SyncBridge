package com.omni.syncbridge.ui.onboarding

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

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

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .testTag("permission_onboarding_screen"),
        color = MaterialTheme.colorScheme.surface
    ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 560.dp)
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("SyncBridge Setup", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Surface(shape = RoundedCornerShape(999.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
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
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("onboarding_horizontal_pager")
                ) { pageIndex ->
                    val step = steps[pageIndex]
                    val alreadyGranted = remember(pageIndex, refreshTick) {
                        PermissionRequirementChecker.isOnboardingStepSatisfied(context, step)
                    }
                    OnboardingStepCard(step = step, alreadyGranted = alreadyGranted)
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        repeat(steps.size) { idx ->
                            val selected = pagerState.currentPage == idx
                            val width by animateDpAsState(if (selected) 24.dp else 8.dp, label = "dot")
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
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .testTag("onboarding_grant_now_button"),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        val isLastReady = pagerState.currentPage == steps.lastIndex &&
                            PermissionRequirementChecker.isOnboardingStepSatisfied(context, activeStep)
                        Text(if (isLastReady) "Finish Setup" else "Grant Now", fontWeight = FontWeight.SemiBold)
                    }

                    TextButton(
                        onClick = { advanceOrFinish() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("onboarding_skip_button")
                    ) {
                        Text("Skip — Ask Later When Needed", maxLines = 1, overflow = TextOverflow.Ellipsis)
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
    alreadyGranted: Boolean
) {
    ElevatedCard(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 16.dp)
            .testTag("onboarding_step_${step.id}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = if (alreadyGranted) MaterialTheme.colorScheme.tertiaryContainer
                else MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(68.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (alreadyGranted) Icons.Default.CheckCircle else iconForStep(step.id),
                        contentDescription = step.title,
                        tint = if (alreadyGranted) MaterialTheme.colorScheme.onTertiaryContainer
                        else MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(34.dp)
                    )
                }
            }
            Text(step.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Text(
                text = step.explanation,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                step.badgeLabels.forEach { badge ->
                    AssistChip(onClick = {}, label = { Text(badge, style = MaterialTheme.typography.labelSmall) })
                }
            }
            if (alreadyGranted) {
                Text(
                    text = "Ready on this device",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.tertiary,
                    fontWeight = FontWeight.SemiBold
                )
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
                .fillMaxWidth()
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
                    shape = RoundedCornerShape(16.dp),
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
                            modifier = Modifier.testTag("enable_req_${item.id}")
                        ) { Text("Enable Now") }
                    }
                }
            }
            TextButton(
                onClick = onContinueAnyway,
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
