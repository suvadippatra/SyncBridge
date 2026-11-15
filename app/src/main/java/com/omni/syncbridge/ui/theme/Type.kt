package com.omni.syncbridge.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.omni.syncbridge.R

enum class AppFontPreset(val label: String) {
    NORMAL("Normal"),
    BOLD("Bold"),
    PREMIUM("Premium")
}

val PlusJakartaSansFamily = FontFamily(
    Font(R.font.plus_jakarta_sans, FontWeight.Normal),
    Font(R.font.plus_jakarta_sans, FontWeight.Medium),
    Font(R.font.plus_jakarta_sans, FontWeight.SemiBold),
    Font(R.font.plus_jakarta_sans, FontWeight.Bold)
)

val SpaceGroteskFamily = FontFamily(
    Font(R.font.space_grotesk, FontWeight.Normal),
    Font(R.font.space_grotesk, FontWeight.Medium),
    Font(R.font.space_grotesk, FontWeight.SemiBold),
    Font(R.font.space_grotesk, FontWeight.Bold)
)

val JetBrainsMonoFamily = FontFamily(
    Font(R.font.jetbrains_mono, FontWeight.Normal),
    Font(R.font.jetbrains_mono, FontWeight.Medium)
)

fun typographyForPreset(preset: AppFontPreset): Typography {
    val bodyFamily: FontFamily
    val displayFamily: FontFamily
    val titleWeight: FontWeight
    val bodyWeight: FontWeight

    when (preset) {
        AppFontPreset.NORMAL -> {
            bodyFamily = FontFamily.SansSerif
            displayFamily = FontFamily.SansSerif
            titleWeight = FontWeight.Medium
            bodyWeight = FontWeight.Normal
        }
        AppFontPreset.BOLD -> {
            bodyFamily = PlusJakartaSansFamily
            displayFamily = PlusJakartaSansFamily
            titleWeight = FontWeight.Bold
            bodyWeight = FontWeight.Medium
        }
        AppFontPreset.PREMIUM -> {
            bodyFamily = PlusJakartaSansFamily
            displayFamily = SpaceGroteskFamily
            titleWeight = FontWeight.SemiBold
            bodyWeight = FontWeight.Normal
        }
    }

    return Typography(
        displaySmall = TextStyle(
            fontFamily = displayFamily,
            fontWeight = titleWeight,
            fontSize = 32.sp,
            lineHeight = 40.sp,
            letterSpacing = (-0.5).sp
        ),
        headlineMedium = TextStyle(
            fontFamily = displayFamily,
            fontWeight = titleWeight,
            fontSize = 24.sp,
            lineHeight = 32.sp,
            letterSpacing = (-0.25).sp
        ),
        titleLarge = TextStyle(
            fontFamily = displayFamily,
            fontWeight = titleWeight,
            fontSize = 20.sp,
            lineHeight = 26.sp
        ),
        titleMedium = TextStyle(
            fontFamily = displayFamily,
            fontWeight = titleWeight,
            fontSize = 15.sp,
            lineHeight = 21.sp,
            letterSpacing = 0.1.sp
        ),
        bodyLarge = TextStyle(
            fontFamily = bodyFamily,
            fontWeight = bodyWeight,
            fontSize = 15.sp,
            lineHeight = 22.sp,
            letterSpacing = 0.15.sp
        ),
        bodyMedium = TextStyle(
            fontFamily = bodyFamily,
            fontWeight = bodyWeight,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            letterSpacing = 0.2.sp
        ),
        bodySmall = TextStyle(
            fontFamily = bodyFamily,
            fontWeight = bodyWeight,
            fontSize = 12.sp,
            lineHeight = 16.sp
        ),
        labelLarge = TextStyle(
            fontFamily = bodyFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            letterSpacing = 0.1.sp
        ),
        labelSmall = TextStyle(
            fontFamily = if (preset == AppFontPreset.PREMIUM) JetBrainsMonoFamily else bodyFamily,
            fontWeight = FontWeight.Medium,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            letterSpacing = 0.35.sp
        )
    )
}

val SyncBridgeTypography = typographyForPreset(AppFontPreset.PREMIUM)
