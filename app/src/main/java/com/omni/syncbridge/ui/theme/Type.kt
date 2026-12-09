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

val OutfitFamily = FontFamily(
    Font(R.font.outfit, FontWeight.Normal),
    Font(R.font.outfit, FontWeight.Medium),
    Font(R.font.outfit, FontWeight.SemiBold),
    Font(R.font.outfit, FontWeight.Bold)
)

val PlusJakartaSansFamily = OutfitFamily
val SpaceGroteskFamily = OutfitFamily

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
            bodyFamily = OutfitFamily
            displayFamily = OutfitFamily
            titleWeight = FontWeight.Medium
            bodyWeight = FontWeight.Normal
        }
        AppFontPreset.BOLD -> {
            bodyFamily = OutfitFamily
            displayFamily = OutfitFamily
            titleWeight = FontWeight.Bold
            bodyWeight = FontWeight.Medium
        }
        AppFontPreset.PREMIUM -> {
            bodyFamily = OutfitFamily
            displayFamily = OutfitFamily
            titleWeight = FontWeight.SemiBold
            bodyWeight = FontWeight.Normal
        }
    }

    return Typography(
        displaySmall = TextStyle(
            fontFamily = displayFamily,
            fontWeight = titleWeight,
            fontSize = 31.sp,
            lineHeight = 38.sp,
            letterSpacing = (-0.4).sp
        ),
        headlineMedium = TextStyle(
            fontFamily = displayFamily,
            fontWeight = titleWeight,
            fontSize = 24.sp,
            lineHeight = 31.sp,
            letterSpacing = (-0.25).sp
        ),
        titleLarge = TextStyle(
            fontFamily = displayFamily,
            fontWeight = titleWeight,
            fontSize = 19.sp,
            lineHeight = 25.sp,
            letterSpacing = (-0.1).sp
        ),
        titleMedium = TextStyle(
            fontFamily = displayFamily,
            fontWeight = titleWeight,
            fontSize = 15.sp,
            lineHeight = 21.sp,
            letterSpacing = 0.05.sp
        ),
        bodyLarge = TextStyle(
            fontFamily = bodyFamily,
            fontWeight = bodyWeight,
            fontSize = 15.sp,
            lineHeight = 22.sp,
            letterSpacing = 0.1.sp
        ),
        bodyMedium = TextStyle(
            fontFamily = bodyFamily,
            fontWeight = bodyWeight,
            fontSize = 13.5.sp,
            lineHeight = 19.sp,
            letterSpacing = 0.12.sp
        ),
        bodySmall = TextStyle(
            fontFamily = bodyFamily,
            fontWeight = bodyWeight,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            letterSpacing = 0.15.sp
        ),
        labelLarge = TextStyle(
            fontFamily = bodyFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            letterSpacing = 0.1.sp
        ),
        labelSmall = TextStyle(
            fontFamily = if (preset == AppFontPreset.PREMIUM) OutfitFamily else bodyFamily,
            fontWeight = FontWeight.Medium,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            letterSpacing = 0.25.sp
        )
    )
}

val SyncBridgeTypography = typographyForPreset(AppFontPreset.PREMIUM)
