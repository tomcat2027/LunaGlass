package com.auramusic.tv.core.design.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.auramusic.tv.core.design.theme.AuraColors

/**
 * 60fps GPU-friendly D-pad spring focus modifier for Android TV:
 * - Fixed modifier chain order (onFocusChanged stays at top, never recreates focus node)
 * - Uses graphicsLayer scale (zero relayout) and pure GPU feathered halo (zero CPU BlurMaskFilter)
 * - Directional luminous specular rim border that adapts cleanly to CircleShape and RoundedCornerShape
 */
fun Modifier.auraSpringFocus(
    glowColor: Color = AuraColors.DefaultAmbientPrimary,
    focusedScale: Float = 1.045f,
    cornerRadius: Dp = 16.dp,
    shape: Shape = RoundedCornerShape(cornerRadius),
    showBorder: Boolean = true,
    onFocused: (() -> Unit)? = null
): Modifier = composed {
    var isFocused by remember { mutableStateOf(false) }

    val scale by animateFloatAsState(
        targetValue = if (isFocused) focusedScale else 1f,
        animationSpec = spring(
            dampingRatio = 0.72f,
            stiffness = 460f
        ),
        label = "auraFocusScale"
    )

    val glowAlpha by animateFloatAsState(
        targetValue = if (isFocused) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.82f, stiffness = 440f),
        label = "auraGlowAlpha"
    )

    val rimBrush = remember(glowColor) {
        Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.94f),
                glowColor.copy(alpha = 0.75f),
                Color.White.copy(alpha = 0.52f)
            )
        )
    }

    val isCircle = shape == CircleShape

    this
        .onFocusChanged { state ->
            val nowFocused = state.isFocused
            if (nowFocused && !isFocused) {
                onFocused?.invoke()
            }
            isFocused = nowFocused
        }
        .zIndex(if (isFocused) 3f else 0f)
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .drawBehind {
            if (glowAlpha > 0.02f) {
                if (isCircle) {
                    val radius = (size.minDimension / 2f)
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                glowColor.copy(alpha = 0.42f * glowAlpha),
                                glowColor.copy(alpha = 0.16f * glowAlpha),
                                Color.Transparent
                            ),
                            center = center,
                            radius = (radius + 14.dp.toPx()).coerceAtLeast(1f)
                        ),
                        radius = radius + 14.dp.toPx(),
                        center = center
                    )
                } else {
                    // Single ultra-soft feathered outer micro-halo (zero stepped concentric boxes on 4K TVs)
                    val haloPad = 3.5.dp.toPx()
                    val baseCorner = cornerRadius.toPx().coerceAtMost(size.minDimension / 2f)
                    drawRoundRect(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                glowColor.copy(alpha = 0.22f * glowAlpha),
                                glowColor.copy(alpha = 0.08f * glowAlpha),
                                Color.Transparent
                            ),
                            center = center,
                            radius = (size.maxDimension * 0.62f + haloPad * 2f).coerceAtLeast(1f)
                        ),
                        topLeft = Offset(-haloPad, -haloPad),
                        size = Size(size.width + haloPad * 2f, size.height + haloPad * 2f),
                        cornerRadius = CornerRadius(baseCorner + haloPad)
                    )
                    drawRoundRect(
                        color = glowColor.copy(alpha = 0.14f * glowAlpha),
                        topLeft = Offset(-1.dp.toPx(), -1.dp.toPx()),
                        size = Size(size.width + 2.dp.toPx(), size.height + 2.dp.toPx()),
                        cornerRadius = CornerRadius(baseCorner + 1.dp.toPx())
                    )
                }
            }
        }
        .then(
            if (isFocused && showBorder) {
                Modifier.border(
                    width = 1.75.dp,
                    brush = rimBrush,
                    shape = shape
                )
            } else {
                Modifier
            }
        )
}
