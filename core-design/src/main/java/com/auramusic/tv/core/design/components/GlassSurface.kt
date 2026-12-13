package com.auramusic.tv.core.design.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.auramusic.tv.core.design.theme.AuraColors
import com.auramusic.tv.core.design.theme.LocalPerformanceMode

enum class GlassStyle {
    /** Floating top capsule / player control pill: rgba(255,255,255,0.10) + 1dp 0.18 border */
    Pill,

    /** Side drawer / dialog: dark translucent glass surface + 1dp 0.14 border */
    Drawer
}

/**
 * Translucent glassmorphism container with crisp edge alignment and Performance Mode fallback.
 * Note: Avoids Compose `Modifier.blur()` on the surface's own background fill because on Android 12+
 * TV GPUs self-blur fades the fill inward away from the 1dp border without blurring underlying content.
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    style: GlassStyle = GlassStyle.Pill,
    shape: Shape = RoundedCornerShape(28.dp),
    blurRadius: Dp = 20.dp,
    contentAlignment: Alignment = Alignment.TopStart,
    content: @Composable BoxScope.() -> Unit
) {
    val performanceMode = LocalPerformanceMode.current

    val borderColor = when (style) {
        GlassStyle.Pill -> AuraColors.GlassPillBorder
        GlassStyle.Drawer -> AuraColors.GlassDrawerBorder
    }

    val backgroundBrush = when {
        performanceMode -> {
            Brush.verticalGradient(
                listOf(
                    AuraColors.PerformanceFallbackFill.copy(alpha = 0.92f),
                    AuraColors.PerformanceFallbackFill
                )
            )
        }
        style == GlassStyle.Pill -> {
            Brush.verticalGradient(
                listOf(
                    AuraColors.GlassPillFill.copy(alpha = 0.16f),
                    AuraColors.GlassPillFill
                )
            )
        }
        else -> {
            Brush.verticalGradient(
                listOf(
                    Color(0xCC181E2A),
                    Color(0xD60F131C)
                )
            )
        }
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(backgroundBrush)
            .border(width = 1.dp, color = borderColor, shape = shape),
        contentAlignment = contentAlignment,
        content = content
    )
}
