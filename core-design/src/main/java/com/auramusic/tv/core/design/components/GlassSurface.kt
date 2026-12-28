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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.auramusic.tv.core.design.theme.AuraColors
import com.auramusic.tv.core.design.theme.LocalPerformanceMode

enum class GlassStyle {
    /** Floating top capsule / player control pill: luminous frosted pill with specular top rim */
    Pill,

    /** Side drawer / dialog / panel: deep obsidian glass with directional bevel rim */
    Drawer,

    /** Subtle translucent card for list items & quick tiles */
    Card
}

/**
 * Optical glassmorphism container with directional specular rim lighting and Performance Mode fallback.
 * Note: Avoids Compose `Modifier.blur()` on the surface's own background fill because on Android 12+
 * TV GPUs self-blur fades the fill inward away from the border without blurring underlying content.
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

    val borderBrush = when (style) {
        GlassStyle.Pill -> Brush.verticalGradient(
            listOf(
                AuraColors.GlassPillBorder,
                AuraColors.GlassPillBorderBottom
            )
        )
        GlassStyle.Drawer -> Brush.linearGradient(
            colors = listOf(
                AuraColors.GlassDrawerBorder,
                AuraColors.GlassDrawerBorderBottom
            )
        )
        GlassStyle.Card -> Brush.verticalGradient(
            listOf(
                AuraColors.GlassCardBorder,
                Color(0x08FFFFFF)
            )
        )
    }

    val backgroundBrush = when {
        performanceMode -> {
            Brush.verticalGradient(
                listOf(
                    AuraColors.PerformanceFallbackFill,
                    Color(0xF50B0E14)
                )
            )
        }
        style == GlassStyle.Pill -> {
            Brush.verticalGradient(
                listOf(
                    Color(0xBF1A202D),
                    Color(0xD410141D)
                )
            )
        }
        style == GlassStyle.Card -> {
            Brush.verticalGradient(
                listOf(
                    Color(0x1EFFFFFF),
                    Color(0x0DFFFFFF)
                )
            )
        }
        else -> {
            Brush.verticalGradient(
                listOf(
                    AuraColors.GlassDrawerFill,
                    AuraColors.GlassDrawerFillBottom
                )
            )
        }
    }

    val topSheenAlpha = when {
        performanceMode -> 0f
        style == GlassStyle.Pill -> 0.14f
        style == GlassStyle.Drawer -> 0.08f
        else -> 0.06f
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(backgroundBrush)
            .drawWithContent {
                drawContent()
                if (topSheenAlpha > 0f) {
                    // Subtle optical top specular highlight along the upper edge of the glass
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color.White.copy(alpha = topSheenAlpha),
                                Color.Transparent
                            ),
                            startY = 0f,
                            endY = (size.height * 0.22f).coerceAtMost(36.dp.toPx())
                        )
                    )
                }
            }
            .border(width = 1.dp, brush = borderBrush, shape = shape),
        contentAlignment = contentAlignment,
        content = content
    )
}
