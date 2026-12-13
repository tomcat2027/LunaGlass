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
import androidx.tv.material3.darkColorScheme
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme

@Immutable
object AuraDimens {
    /** 5.5% overscan-safe margin for real Android TVs & projectors (1080p / 4K). */
    val SafeHorizontal = 52.dp
    val SafeVertical = 32.dp

    val DrawerWidth = 336.dp
    val DrawerHeight = 484.dp
    val DrawerCornerRadius = 24.dp

    val PlayerCoverDiameter = 240.dp
    val PlayerRingGap = 6.dp
    val PlayerRingDiameter = 252.dp
    val PlayerRingStroke = 3.5.dp

    val ControlPillHeight = 56.dp
    val ControlPillBottomMargin = 32.dp
}

@Immutable
object AuraColors {
    val DeepBackdrop = Color(0xFF0D0F14)
    val DimScrimDefault = Color(0x850D0F14) // ~52% alpha
    val DrawerLeftScrim = Color(0x40000000) // 25% alpha

    // Glassmorphism tokens
    val GlassPillFill = Color(0x1AFFFFFF) // rgba(255,255,255,0.10)
    val GlassPillBorder = Color(0x2EFFFFFF) // rgba(255,255,255,0.18)
    val GlassDrawerFill = Color(0xB812161E) // rgba(18,22,30,0.72)
    val GlassDrawerBorder = Color(0x24FFFFFF) // rgba(255,255,255,0.14)

    // Performance fallback (88% opaque dark base)
    val PerformanceFallbackFill = Color(0xE012161E)

    // Typography inks
    val TextPrimary = Color(0xF2FFFFFF) // 95%
    val TextListTitle = Color(0xE6FFFFFF) // 90%
    val TextSecondary = Color(0xA6FFFFFF) // 65%
    val TextBadge = Color(0x99FFFFFF) // 60%
    val LyricNear = Color(0x73FFFFFF) // 45%
    val LyricFar = Color(0x33FFFFFF) // 20%

    // Default ambient palette before first cover loads
    val DefaultAmbientPrimary = Color(0xFF2B4C7E)
    val DefaultAmbientSecondary = Color(0xFF4A2C5A)
    val DefaultAmbientAccent = Color(0xFF1F6E6C)

    val DangerAccent = Color(0xFFE05A5A)
}

@Immutable
data class AuraTypographySet(
    /** L1: Current active lyric line (26–28sp Bold). */
    val lyricFocus: TextStyle = TextStyle(
        fontSize = 27.sp,
        lineHeight = 40.sp,
        fontWeight = FontWeight.Bold,
        color = AuraColors.TextPrimary
    ),
    /** L2: Track title / page header (21sp SemiBold). */
    val titleLarge: TextStyle = TextStyle(
        fontSize = 21.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.SemiBold,
        color = AuraColors.TextPrimary
    ),
    /** L3: Adjacent lyric line (18sp Regular, 45% white). */
    val lyricNear: TextStyle = TextStyle(
        fontSize = 18.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.Normal,
        color = AuraColors.LyricNear
    ),
    /** L3-far: Distant lyric line (18sp Regular, 20% white). */
    val lyricFar: TextStyle = TextStyle(
        fontSize = 18.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.Normal,
        color = AuraColors.LyricFar
    ),
    /** L4: List title (15sp Medium, generous CJK lineHeight). */
    val listTitle: TextStyle = TextStyle(
        fontSize = 15.sp,
        lineHeight = 23.sp,
        fontWeight = FontWeight.Medium,
        color = AuraColors.TextListTitle
    ),
    /** L4-sub: Artist / subtitle (13.5sp Regular, 65% white). */
    val subtitle: TextStyle = TextStyle(
        fontSize = 13.5.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.Normal,
        color = AuraColors.TextSecondary
    ),
    /** L5: Audio quality badge / top-right clock (12sp Medium, generous CJK lineHeight). */
    val microBadge: TextStyle = TextStyle(
        fontSize = 12.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Medium,
        color = AuraColors.TextBadge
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
