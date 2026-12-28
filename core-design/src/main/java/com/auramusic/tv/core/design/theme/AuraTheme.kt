package com.auramusic.tv.core.design.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme

@Immutable
object AuraDimens {
    /** 5.5% overscan-safe margin for real Android TVs & projectors (1080p / 4K). */
    val SafeHorizontal = 52.dp
    val SafeVertical = 32.dp

    val DrawerWidth = 356.dp
    val DrawerHeight = 484.dp
    val DrawerCornerRadius = 24.dp

    val PlayerCoverDiameter = 236.dp
    val PlayerRingGap = 7.dp
    val PlayerRingDiameter = 250.dp
    val PlayerRingStroke = 3.5.dp

    val ControlPillHeight = 60.dp
    val ControlPillBottomMargin = 32.dp
}

@Immutable
object AuraColors {
    val DeepBackdrop = Color(0xFF090B10)
    val DimScrimDefault = Color(0x8A090B10) // ~54% alpha
    val DrawerLeftScrim = Color(0xB306080D) // 70% alpha so lyrics never bleed through drawer

    // Optical glassmorphism tokens
    val GlassPillFill = Color(0x1CFFFFFF) // rgba(255,255,255,0.11)
    val GlassPillFillTop = Color(0x26FFFFFF)
    val GlassPillBorder = Color(0x36FFFFFF) // crisp top-left specular rim
    val GlassPillBorderBottom = Color(0x10FFFFFF)

    val GlassDrawerFill = Color(0xF210141E) // rich obsidian glass (95% alpha, zero lyric bleed)
    val GlassDrawerFillBottom = Color(0xF70A0D14) // 97% alpha
    val GlassDrawerBorder = Color(0x2EFFFFFF)
    val GlassDrawerBorderBottom = Color(0x0EFFFFFF)

    val GlassCardFill = Color(0x14FFFFFF)
    val GlassCardFillFocused = Color(0x24FFFFFF)
    val GlassCardBorder = Color(0x22FFFFFF)

    // Performance fallback (92% opaque dark base)
    val PerformanceFallbackFill = Color(0xEB10141D)

    // Typography inks
    val TextPrimary = Color(0xFAFFFFFF) // 98%
    val TextListTitle = Color(0xEBFFFFFF) // 92%
    val TextSecondary = Color(0xADFFFFFF) // 68%
    val TextBadge = Color(0xA6FFFFFF) // 65%
    val LyricNear = Color(0x78FFFFFF) // 47%
    val LyricFar = Color(0x30FFFFFF) // 19%

    // Warm champagne gold for Hi-Res / Lossless badges
    val HiResGold = Color(0xFFE6C88C)
    val HiResGoldBg = Color(0x24E6C88C)

    // Default ambient palette before first cover loads
    val DefaultAmbientPrimary = Color(0xFF234678)
    val DefaultAmbientSecondary = Color(0xFF47255B)
    val DefaultAmbientAccent = Color(0xFF247A78)

    val DangerAccent = Color(0xFFE55C5C)
}

@Immutable
data class AuraTypographySet(
    /** L1: Current active lyric line (27sp Bold, tight tracking). */
    val lyricFocus: TextStyle = TextStyle(
        fontSize = 27.sp,
        lineHeight = 39.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.3).sp,
        color = AuraColors.TextPrimary
    ),
    /** L2: Track title / page header (21sp SemiBold). */
    val titleLarge: TextStyle = TextStyle(
        fontSize = 21.sp,
        lineHeight = 29.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp,
        color = AuraColors.TextPrimary
    ),
    /** L3: Adjacent lyric line (18sp Regular, 47% white). */
    val lyricNear: TextStyle = TextStyle(
        fontSize = 18.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.Normal,
        color = AuraColors.LyricNear
    ),
    /** L3-far: Distant lyric line (18sp Regular, 19% white). */
    val lyricFar: TextStyle = TextStyle(
        fontSize = 17.5.sp,
        lineHeight = 27.sp,
        fontWeight = FontWeight.Normal,
        color = AuraColors.LyricFar
    ),
    /** L4: List title (15sp Medium, generous CJK lineHeight). */
    val listTitle: TextStyle = TextStyle(
        fontSize = 15.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Medium,
        color = AuraColors.TextListTitle
    ),
    /** L4-sub: Artist / subtitle (13sp Regular, 68% white). */
    val subtitle: TextStyle = TextStyle(
        fontSize = 13.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
        color = AuraColors.TextSecondary
    ),
    /** L5: Audio quality badge / top-right clock (11.5sp Medium, tabular numerals). */
    val microBadge: TextStyle = TextStyle(
        fontSize = 11.5.sp,
        lineHeight = 17.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.25.sp,
        fontFeatureSettings = "tnum",
        color = AuraColors.TextBadge
    ),
    /** L6: Editorial eyebrow label (10.5sp SemiBold, wide tracking). */
    val eyebrow: TextStyle = TextStyle(
        fontSize = 10.5.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.1.sp,
        color = AuraColors.TextSecondary
    )
)

val LocalAuraTypography = staticCompositionLocalOf { AuraTypographySet() }
val LocalPerformanceMode = staticCompositionLocalOf { false }

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun AuraMusicTheme(
    performanceMode: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = darkColorScheme(
        primary = AuraColors.TextPrimary,
        onPrimary = AuraColors.DeepBackdrop,
        surface = AuraColors.DeepBackdrop,
        onSurface = AuraColors.TextPrimary,
        background = AuraColors.DeepBackdrop,
        onBackground = AuraColors.TextPrimary
    )

    CompositionLocalProvider(
        LocalAuraTypography provides AuraTypographySet(),
        LocalPerformanceMode provides performanceMode
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content
        )
    }
}
