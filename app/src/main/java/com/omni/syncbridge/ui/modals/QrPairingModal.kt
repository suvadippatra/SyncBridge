package com.omni.syncbridge.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.omni.syncbridge.ControlPacket
import com.omni.syncbridge.PacketCodec
import com.omni.syncbridge.WifiDirectQrPairingManager

/**
 * Dedicated Wi-Fi Direct P2P QR Pairing Modal with Live Camera2 TextureView Viewfinder:
 * - Tab 0 (`Show My QR`): Automatically spins up the local Wi-Fi Direct autonomous group via
 *   `onPrepareWifiDirectQrGroup` and encodes `wifiDirectSsid`, `wifiDirectPassphrase`,
 *   Group Owner IP (`192.168.49.1:45455`), and the 16-char `sessionAuthToken` into a ZXing QR code.
 *   Bluetooth MAC is completely excluded (Bluetooth is Tap-to-Connect only).
 * - Tab 1 (`Scan Peer QR`): Renders a live camera viewfinder via `AndroidView(factory = { TextureView(it) })`
 *   bound to `CameraDevice.createCaptureSession(listOf(previewSurface, imageReader.surface), ...)`
 *   with a clean corner-bracket scanning reticle frame.
 */
@Composable
fun QrPairingModal(
    localPayload: ControlPacket.QrPairingPayload,
    isScanningCamera: Boolean,
    scanStatus: String,
    onStartCameraScan: () -> Unit,
    onStopCameraScan: () -> Unit,
    onConnectFromQrPayload: (ControlPacket.QrPairingPayload) -> Unit,
    onDismiss: () -> Unit,
    onPrepareWifiDirectQrGroup: () -> Unit = {},
    onBindPreviewTextureView: (TextureView) -> Unit = {}
) {
    val context = LocalContext.current
    var selectedTab by remember { mutableIntStateOf(0) }
    var manualJsonInput by remember { mutableStateOf("") }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }

    val qrBitmap = remember(localPayload) {
        WifiDirectQrPairingManager.generateQrImageBitmap(localPayload.copy(btMac = ""), sizePx = 512)
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            onStartCameraScan()
        } else {
            feedbackMessage = "Camera permission declined — paste QR token below if needed."
        }
    }

    LaunchedEffect(selectedTab) {
        if (selectedTab == 0) {
            onPrepareWifiDirectQrGroup()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            onStopCameraScan()
        }
    }

    Dialog(
        onDismissRequest = {
            onStopCameraScan()
            onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 20.dp)
                .widthIn(max = 460.dp)
                .testTag("qr_pairing_modal"),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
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
                            imageVector = Icons.Default.WifiTethering,
                            contentDescription = "Wi-Fi Direct QR Pairing",
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Wi-Fi Direct QR Link",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    IconButton(
                        onClick = {
                            onStopCameraScan()
                            onDismiss()
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("qr_modal_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close Wi-Fi Direct QR Modal"
                        )
                    }
                }

                TabRow(selectedTabIndex = selectedTab) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = {
                            onStopCameraScan()
                            selectedTab = 0
                        },
                        modifier = Modifier.testTag("qr_tab_show_my_code"),
                        text = { Text("Show My QR") },
                        icon = { Icon(Icons.Default.QrCode2, contentDescription = null) }
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        modifier = Modifier.testTag("qr_tab_scan_peer"),
                        text = { Text("Scan Peer QR") },
                        icon = { Icon(Icons.Default.QrCodeScanner, contentDescription = null) }
                    )
                }

                if (selectedTab == 0) {
                    ShowWifiDirectQrTabContent(
                        context = context,
                        localPayload = localPayload,
                        qrBitmap = qrBitmap,
                        onCopyFeedback = { feedbackMessage = it }
                    )
                } else {
                    ScanWifiDirectQrTabContent(
                        context = context,
                        isScanningCamera = isScanningCamera,
                        scanStatus = scanStatus,
                        manualJsonInput = manualJsonInput,
                        onManualJsonChange = { manualJsonInput = it },
                        onRequestCameraScan = {
                            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                        },
                        onStopCameraScan = onStopCameraScan,
                        onBindPreviewTextureView = onBindPreviewTextureView,
                        onConnectFromQrPayload = onConnectFromQrPayload,
                        onFeedback = { feedbackMessage = it }
                    )
                }

                feedbackMessage?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

@Composable
private fun ShowWifiDirectQrTabContent(
    context: Context,
    localPayload: ControlPacket.QrPairingPayload,
    qrBitmap: androidx.compose.ui.graphics.ImageBitmap,
    onCopyFeedback: (String) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(228.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color.White)
                .border(
                    width = 2.dp,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
                    shape = RoundedCornerShape(16.dp)
                )
                .padding(10.dp)
                .testTag("qr_code_bitmap_box"),
            contentAlignment = Alignment.Center
        ) {
            Image(
                bitmap = qrBitmap,
                contentDescription = "Wi-Fi Direct QR code for ${localPayload.deviceName}",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }

        ElevatedCard(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.elevatedCardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "${localPayload.deviceName} • ${localPayload.topologyMode.label}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val ssidLabel = localPayload.wifiDirectSsid.ifBlank { "Starting Wi-Fi Direct group..." }
                Text(
                    text = "P2P SSID: $ssidLabel",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Owner IP: ${localPayload.groupOwnerIp.ifBlank { "192.168.49.1" }}:${localPayload.controlPort} • Token: ${localPayload.sessionAuthToken.take(8)}…",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        OutlinedButton(
            onClick = {
                val raw = PacketCodec.encodePacket(localPayload.copy(btMac = ""))
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("SyncBridgeWifiDirectQr", raw))
                onCopyFeedback("Wi-Fi Direct QR token copied to clipboard")
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("qr_copy_payload_button")
        ) {
            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("Copy Wi-Fi Direct Pairing Token")
        }
    }
}

@Composable
private fun ScanWifiDirectQrTabContent(
    context: Context,
    isScanningCamera: Boolean,
    scanStatus: String,
    manualJsonInput: String,
    onManualJsonChange: (String) -> Unit,
    onRequestCameraScan: () -> Unit,
    onStopCameraScan: () -> Unit,
    onBindPreviewTextureView: (TextureView) -> Unit,
    onConnectFromQrPayload: (ControlPacket.QrPairingPayload) -> Unit,
    onFeedback: (String) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Real Live Camera2 Viewfinder (TextureView) with scanning reticle frame
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(210.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF10141C))
                .border(
                    width = 1.5.dp,
                    color = if (isScanningCamera) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    shape = RoundedCornerShape(16.dp)
                )
                .testTag("qr_camera_preview_box"),
            contentAlignment = Alignment.Center
        ) {
            if (isScanningCamera) {
                AndroidView(
                    factory = { ctx ->
                        TextureView(ctx).also { tv ->
                            onBindPreviewTextureView(tv)
                        }
                    },
                    update = { tv ->
                        onBindPreviewTextureView(tv)
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("qr_live_texture_view")
                )
            }
            QrReticleOverlay(isActive = isScanningCamera)
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = scanStatus,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!isScanningCamera) {
                Button(
                    onClick = onRequestCameraScan,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("qr_start_camera_button")
                ) {
                    Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Start Camera Scan")
                }
            } else {
                FilledTonalButton(
                    onClick = onStopCameraScan,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("qr_stop_camera_button")
                ) {
                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Stop Camera")
                }
            }
        }

        OutlinedTextField(
            value = manualJsonInput,
            onValueChange = onManualJsonChange,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("qr_manual_token_input"),
            label = { Text("Or Paste Wi-Fi Direct QR Token") },
            singleLine = true,
            trailingIcon = {
                IconButton(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val clipText = clipboard?.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                        if (clipText.isNotBlank()) {
                            onManualJsonChange(clipText)
                        }
                    },
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(Icons.Default.ContentPaste, contentDescription = "Paste QR token")
                }
            }
        )

        Button(
            onClick = {
                val parsed = WifiDirectQrPairingManager.parseDecodedQrString(manualJsonInput)
                if (parsed != null) {
                    onConnectFromQrPayload(parsed)
                } else {
                    onFeedback("Invalid Wi-Fi Direct QR token")
                }
            },
            enabled = manualJsonInput.isNotBlank(),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("qr_pair_token_connect_button")
        ) {
            Text("Join Wi-Fi Direct Group & Pair")
        }
    }
}

@Composable
private fun QrReticleOverlay(isActive: Boolean) {
    val frameColor = if (isActive) Color(0xFF4ADE80) else Color.White.copy(alpha = 0.45f)
    Canvas(modifier = Modifier.size(148.dp)) {
        drawRoundRect(
            color = frameColor,
            topLeft = Offset.Zero,
            size = Size(size.width, size.height),
            cornerRadius = CornerRadius(18.dp.toPx(), 18.dp.toPx()),
            style = Stroke(width = 3.dp.toPx())
        )
    }
}
