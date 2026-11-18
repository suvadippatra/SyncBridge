package com.omni.syncbridge.ui.onboarding

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

/**
 * 5 Distinct Story Animations for the 5 Permission Onboarding Cards (fixes Screenshot 1):
 * 1. `bluetooth_wifi`: Expanding sonar discovery rings from Phone to Tablet + lock-on glow.
 * 2. `calls_contacts`: Vibrating SIM phone with ringing arcs -> sliding caller card -> live voice wave.
 * 3. `sms_otp`: Sequential chat bubbles + 6-digit OTP boxes filling one by one + checkmark pulse.
 * 4. `storage_files`: Host folder dispatching media/file tiles along a curved Bézier path into Tablet player.
 * 5. `notif_battery`: Swinging notification bell + stacked notification cards + charging battery shield.
 */
@Composable
fun OnboardingScene(
    stepId: String,
    isActive: Boolean = true,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    val tertiary = MaterialTheme.colorScheme.tertiary
    val secondary = MaterialTheme.colorScheme.secondary
    val outline = MaterialTheme.colorScheme.outline

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
            .fillMaxWidth()
            .height(126.dp)
            .clip(RoundedCornerShape(22.dp))
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            when (stepId) {
                "bluetooth_wifi" -> DiscoverySonarScene(primary, tertiary, outline, isActive)
                "calls_contacts" -> RingingCallHandoffScene(primary, tertiary, secondary, isActive)
                "sms_otp" -> SmsOtpAutoCopyScene(primary, tertiary, outline, isActive)
                "storage_files" -> CurvedFileStreamScene(primary, tertiary, secondary, isActive)
                else -> BellAndBatteryShieldScene(primary, tertiary, secondary, isActive)
            }
        }
    }
}

@Composable
private fun DiscoverySonarScene(
    primary: Color,
    tertiary: Color,
    outline: Color,
    isActive: Boolean
) {
    val transition = rememberInfiniteTransition(label = "sonar_scene")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = if (isActive) 1f else 0.5f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "sonar_phase"
    )

    Canvas(modifier = Modifier.fillMaxSize()) {
        val safePadX = 24.dp.toPx()
        val safePadY = 8.dp.toPx()
        val leftX = safePadX + (size.width - safePadX * 2f) * 0.12f
        val rightX = safePadX + (size.width - safePadX * 2f) * 0.88f
        val midX = (leftX + rightX) / 2f
        val cy = size.height / 2f
        val maxHalfHeight = (size.height / 2f - safePadY).coerceAtLeast(16.dp.toPx())

        val phoneHalfH = minOf(20.dp.toPx(), maxHalfHeight - 4.dp.toPx())
        val phoneHalfW = 12.dp.toPx()
        val tabletHalfH = minOf(23.dp.toPx(), maxHalfHeight - 2.dp.toPx())
        val tabletHalfW = 17.dp.toPx()

        // Bounded soft halo around Left Host Phone (never exceeds vertical canvas bounds)
        val haloPulse = 0.85f + 0.15f * sin(phase * 2 * Math.PI).toFloat()
        val maxHaloR = minOf(26.dp.toPx(), maxHalfHeight - 2.dp.toPx())
        drawCircle(
            color = primary.copy(alpha = 0.12f),
            radius = maxHaloR * haloPulse,
            center = Offset(leftX, cy)
        )

        // Left Host Phone silhouette
        drawRoundRect(
            color = primary.copy(alpha = 0.22f),
            topLeft = Offset(leftX - phoneHalfW, cy - phoneHalfH),
            size = Size(phoneHalfW * 2f, phoneHalfH * 2f),
            cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
        )
        drawRoundRect(
            color = primary,
            topLeft = Offset(leftX - phoneHalfW, cy - phoneHalfH),
            size = Size(phoneHalfW * 2f, phoneHalfH * 2f),
            cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
            style = Stroke(width = 2.2.dp.toPx())
        )
        drawCircle(
            color = primary,
            radius = 2.2.dp.toPx(),
            center = Offset(leftX, cy - phoneHalfH + 5.dp.toPx())
        )

        // 3 Directional Sonar Arcs radiating from Phone toward Tablet
        // Clamped so vertical height `arcRadius * sin(28 deg)` never exceeds `maxHalfHeight`
        val beamStartX = leftX + phoneHalfW + 4.dp.toPx()
        val beamEndX = rightX - tabletHalfW - 6.dp.toPx()
        val spanW = (beamEndX - beamStartX).coerceAtLeast(24.dp.toPx())
        val maxSafeArcRadius = minOf(spanW * 0.92f, (maxHalfHeight - 3.dp.toPx()) / 0.48f)

        for (i in 0..2) {
            val p = (phase + i * 0.33f) % 1f
            val r = (10.dp.toPx() + (maxSafeArcRadius - 10.dp.toPx()) * p).coerceAtLeast(8.dp.toPx())
            drawArc(
                color = primary.copy(alpha = (1f - p) * 0.72f),
                startAngle = -26f,
                sweepAngle = 52f,
                useCenter = false,
                topLeft = Offset(beamStartX - r * 0.35f, cy - r),
                size = Size(r * 2f, r * 2f),
                style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round)
            )
        }

        // Subtle guide line + traveling handshake packet between Phone and Tablet
        drawLine(
            color = outline.copy(alpha = 0.25f),
            start = Offset(beamStartX, cy),
            end = Offset(beamEndX, cy),
            strokeWidth = 1.6.dp.toPx(),
            cap = StrokeCap.Round
        )
        val packetX = beamStartX + spanW * phase
        drawCircle(
            color = Color(0xFF00E676).copy(alpha = 0.28f),
            radius = 8.dp.toPx(),
            center = Offset(packetX, cy)
        )
        drawCircle(
            color = Color(0xFF00E676),
            radius = 4.dp.toPx(),
            center = Offset(packetX, cy)
        )

        // Center Verified Link Pill Badge
        val pillW = 34.dp.toPx()
        val pillH = 16.dp.toPx()
        drawRoundRect(
            color = primary.copy(alpha = 0.16f),
            topLeft = Offset(midX - pillW / 2f, cy - pillH / 2f),
            size = Size(pillW, pillH),
            cornerRadius = CornerRadius(8.dp.toPx(), 8.dp.toPx())
        )

        // Right Receiver Tablet silhouette that glows when wave locks on
        val glow = (0.45f + 0.55f * sin(phase * 2 * Math.PI).toFloat()).coerceIn(0.35f, 1f)
        drawRoundRect(
            color = tertiary.copy(alpha = 0.20f * glow),
            topLeft = Offset(rightX - tabletHalfW, cy - tabletHalfH),
            size = Size(tabletHalfW * 2f, tabletHalfH * 2f),
            cornerRadius = CornerRadius(8.dp.toPx(), 8.dp.toPx())
        )
        drawRoundRect(
            color = tertiary.copy(alpha = glow),
            topLeft = Offset(rightX - tabletHalfW, cy - tabletHalfH),
            size = Size(tabletHalfW * 2f, tabletHalfH * 2f),
            cornerRadius = CornerRadius(8.dp.toPx(), 8.dp.toPx()),
            style = Stroke(width = 2.4.dp.toPx())
        )
        drawCircle(
            color = outline.copy(alpha = 0.45f),
            radius = 2.5.dp.toPx(),
            center = Offset(rightX, cy + tabletHalfH - 5.dp.toPx())
        )
    }
}

@Composable
private fun RingingCallHandoffScene(
    primary: Color,
    tertiary: Color,
    secondary: Color,
    isActive: Boolean
) {
    val transition = rememberInfiniteTransition(label = "call_scene")
    val shake by transition.animateFloat(
        initialValue = -9f,
        targetValue = if (isActive) 9f else 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 180, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "phone_shake"
    )
    val wavePhase by transition.animateFloat(
        initialValue = 0f,
        targetValue = if (isActive) 1f else 0.5f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "voice_wave"
    )

    Canvas(modifier = Modifier.fillMaxSize()) {
        val leftX = size.width * 0.16f
        val rightX = size.width * 0.82f
        val cy = size.height / 2f

        // Shaking SIM Phone on Left
        rotate(degrees = shake, pivot = Offset(leftX, cy)) {
            drawRoundRect(
                color = primary.copy(alpha = 0.2f),
                topLeft = Offset(leftX - 13.dp.toPx(), cy - 22.dp.toPx()),
                size = Size(26.dp.toPx(), 44.dp.toPx()),
                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
            )
            drawRoundRect(
                color = primary,
                topLeft = Offset(leftX - 13.dp.toPx(), cy - 22.dp.toPx()),
                size = Size(26.dp.toPx(), 44.dp.toPx()),
                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                style = Stroke(width = 2.dp.toPx())
            )
        }

        // Animated Live Voice Waveform across center bridge
        val startWaveX = size.width * 0.30f
        val endWaveX = size.width * 0.68f
        val barCount = 9
        val spacing = (endWaveX - startWaveX) / barCount
        for (i in 0 until barCount) {
            val angle = (wavePhase * 2 * Math.PI) + (i * 0.65)
            val amp = (6.dp.toPx() + 14.dp.toPx() * kotlin.math.abs(sin(angle)).toFloat())
            val bx = startWaveX + i * spacing
            drawLine(
                color = if (i % 2 == 0) primary else tertiary,
                start = Offset(bx, cy - amp),
                end = Offset(bx, cy + amp),
                strokeWidth = 3.5.dp.toPx(),
                cap = StrokeCap.Round
            )
        }

        // Answering Green Handset Badge on Right
        val pulseR = 18.dp.toPx() + 4.dp.toPx() * sin(wavePhase * 2 * Math.PI).toFloat()
        drawCircle(
            color = Color(0xFF22C55E).copy(alpha = 0.24f),
            radius = pulseR + 5.dp.toPx(),
            center = Offset(rightX, cy)
        )
        drawCircle(
            color = Color(0xFF22C55E),
            radius = 16.dp.toPx(),
            center = Offset(rightX, cy)
        )
        drawCircle(
            color = secondary,
            radius = 5.dp.toPx(),
            center = Offset(rightX, cy)
        )
    }
}

@Composable
private fun SmsOtpAutoCopyScene(
    primary: Color,
    tertiary: Color,
    outline: Color,
    isActive: Boolean
) {
    val transition = rememberInfiniteTransition(label = "otp_scene")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = if (isActive) 6.5f else 6f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "otp_digits"
    )

    Canvas(modifier = Modifier.fillMaxSize()) {
        val cy = size.height / 2f
        val boxWidth = 24.dp.toPx()
        val boxHeight = 32.dp.toPx()
        val gap = 7.dp.toPx()
        val totalW = 6 * boxWidth + 5 * gap
        val startX = (size.width - totalW) / 2f

        for (i in 0 until 6) {
            val x = startX + i * (boxWidth + gap)
            val filled = progress >= (i + 0.6f)
            drawRoundRect(
                color = if (filled) primary.copy(alpha = 0.22f) else outline.copy(alpha = 0.12f),
                topLeft = Offset(x, cy - boxHeight / 2f),
                size = Size(boxWidth, boxHeight),
                cornerRadius = CornerRadius(7.dp.toPx(), 7.dp.toPx())
            )
            drawRoundRect(
                color = if (filled) primary else outline.copy(alpha = 0.45f),
                topLeft = Offset(x, cy - boxHeight / 2f),
                size = Size(boxWidth, boxHeight),
                cornerRadius = CornerRadius(7.dp.toPx(), 7.dp.toPx()),
                style = Stroke(width = if (filled) 2.dp.toPx() else 1.2.dp.toPx())
            )
            if (filled) {
                drawCircle(
                    color = if (i >= 4) tertiary else primary,
                    radius = 4.5.dp.toPx(),
                    center = Offset(x + boxWidth / 2f, cy)
                )
            }
        }
    }
}

@Composable
private fun CurvedFileStreamScene(
    primary: Color,
    tertiary: Color,
    secondary: Color,
    isActive: Boolean
) {
    val transition = rememberInfiniteTransition(label = "file_scene")
    val flight by transition.animateFloat(
        initialValue = 0f,
        targetValue = if (isActive) 1f else 0.5f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "file_flight"
    )

    Canvas(modifier = Modifier.fillMaxSize()) {
        val startX = size.width * 0.16f
        val endX = size.width * 0.84f
        val cy = size.height * 0.62f
        val arcPeakY = (cy - 32.dp.toPx()).coerceAtLeast(14.dp.toPx())

        // Left Folder icon shape
        drawRoundRect(
            color = primary.copy(alpha = 0.25f),
            topLeft = Offset(startX - 18.dp.toPx(), cy - 16.dp.toPx()),
            size = Size(36.dp.toPx(), 28.dp.toPx()),
            cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
        )
        drawRoundRect(
            color = primary,
            topLeft = Offset(startX - 18.dp.toPx(), cy - 16.dp.toPx()),
            size = Size(36.dp.toPx(), 28.dp.toPx()),
            cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
            style = Stroke(width = 2.dp.toPx())
        )

        // Curved trajectory path
        val curve = Path().apply {
            moveTo(startX + 20.dp.toPx(), cy)
            quadraticTo(
                size.width * 0.5f,
                arcPeakY,
                endX - 22.dp.toPx(),
                cy
            )
        }
        drawPath(
            path = curve,
            color = primary.copy(alpha = 0.25f),
            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
        )

        // 3 Flying File Tiles along the parabolic arc
        for (idx in 0..2) {
            val t = (flight + idx * 0.33f) % 1f
            val oneMinusT = 1f - t
            val p0x = startX + 20.dp.toPx()
            val p1x = size.width * 0.5f
            val p2x = endX - 22.dp.toPx()
            val px = oneMinusT * oneMinusT * p0x + 2 * oneMinusT * t * p1x + t * t * p2x
            val py = oneMinusT * oneMinusT * cy + 2 * oneMinusT * t * arcPeakY + t * t * cy

            drawRoundRect(
                color = if (idx % 2 == 0) primary else tertiary,
                topLeft = Offset(px - 7.dp.toPx(), py - 9.dp.toPx()),
                size = Size(14.dp.toPx(), 18.dp.toPx()),
                cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
            )
        }

        // Right Media Player Screen
        drawRoundRect(
            color = secondary.copy(alpha = 0.22f),
            topLeft = Offset(endX - 20.dp.toPx(), cy - 18.dp.toPx()),
            size = Size(40.dp.toPx(), 32.dp.toPx()),
            cornerRadius = CornerRadius(7.dp.toPx(), 7.dp.toPx())
        )
        drawRoundRect(
            color = tertiary,
            topLeft = Offset(endX - 20.dp.toPx(), cy - 18.dp.toPx()),
            size = Size(40.dp.toPx(), 32.dp.toPx()),
            cornerRadius = CornerRadius(7.dp.toPx(), 7.dp.toPx()),
            style = Stroke(width = 2.2.dp.toPx())
        )
    }
}

@Composable
private fun BellAndBatteryShieldScene(
    primary: Color,
    tertiary: Color,
    secondary: Color,
    isActive: Boolean
) {
    val transition = rememberInfiniteTransition(label = "bell_battery_scene")
    val swing by transition.animateFloat(
        initialValue = -16f,
        targetValue = if (isActive) 16f else 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "bell_swing"
    )
    val charge by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = if (isActive) 1f else 0.8f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "battery_charge"
    )

    Canvas(modifier = Modifier.fillMaxSize()) {
        val leftX = size.width * 0.22f
        val midX = size.width * 0.50f
        val rightX = size.width * 0.80f
        val cy = size.height / 2f

        // Swinging Bell Circle on Left
        rotate(degrees = swing, pivot = Offset(leftX, cy - 10.dp.toPx())) {
            drawCircle(
                color = primary.copy(alpha = 0.22f),
                radius = 18.dp.toPx(),
                center = Offset(leftX, cy)
            )
            drawCircle(
                color = primary,
                radius = 10.dp.toPx(),
                center = Offset(leftX, cy)
            )
        }

        // Stacked Notification Cards in Center
        for (i in 0..1) {
            val yOff = (i - 0.5f) * 18.dp.toPx()
            drawRoundRect(
                color = secondary.copy(alpha = 0.35f),
                topLeft = Offset(midX - 28.dp.toPx(), cy + yOff - 6.dp.toPx()),
                size = Size(56.dp.toPx(), 12.dp.toPx()),
                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
            )
        }

        // Charging Battery Gauge on Right
        val batW = 36.dp.toPx()
        val batH = 20.dp.toPx()
        drawRoundRect(
            color = tertiary,
            topLeft = Offset(rightX - batW / 2f, cy - batH / 2f),
            size = Size(batW, batH),
            cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx()),
            style = Stroke(width = 2.dp.toPx())
        )
        drawRoundRect(
            color = Color(0xFF22C55E),
            topLeft = Offset(rightX - batW / 2f + 3.dp.toPx(), cy - batH / 2f + 3.dp.toPx()),
            size = Size((batW - 6.dp.toPx()) * charge, batH - 6.dp.toPx()),
            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
        )
    }
}
