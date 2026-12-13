package com.auramusic.tv.core.design.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.border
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
 * - Uses graphicsLayer scale (zero relayout) and pure GPU soft halo (zero CPU BlurMaskFilter)
 * - Crisp optional single border (zero double borders)
 */
fun Modifier.auraSpringFocus(
    glowColor: Color = AuraColors.DefaultAmbientPrimary,
    focusedScale: Float = 1.04f,
    cornerRadius: Dp = 16.dp,
    shape: Shape = RoundedCornerShape(cornerRadius),
    showBorder: Boolean = true,
    onFocused: (() -> Unit)? = null
): Modifier = composed {
    var isFocused by remember { mutableStateOf(false) }

    val scale by animateFloatAsState(
        targetValue = if (isFocused) focusedScale else 1f,
        animationSpec = spring(
            dampingRatio = 0.78f,
            stiffness = 520f
        ),
        label = "auraFocusScale"
    )

    val glowAlpha by animateFloatAsState(
        targetValue = if (isFocused) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 480f),
        label = "auraGlowAlpha"
    )

    this
        .onFocusChanged { state ->
            val nowFocused = state.isFocused
            if (nowFocused && !isFocused) {
                onFocused?.invoke()
            }
            isFocused = nowFocused
        }
        .zIndex(if (isFocused) 2f else 0f)
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .drawBehind {
            if (glowAlpha > 0.02f) {
                // Lightweight 2-step GPU halo (zero CPU BlurMaskFilter or Paint allocations)
                val outerPad = 8.dp.toPx()
                val innerPad = 4.dp.toPx()
                val baseCorner = cornerRadius.toPx()
                drawRoundRect(
                    color = glowColor.copy(alpha = 0.18f * glowAlpha),
                    topLeft = Offset(-outerPad, -outerPad),
                    size = Size(size.width + outerPad * 2f, size.height + outerPad * 2f),
                    cornerRadius = CornerRadius(baseCorner + outerPad)
                )
                drawRoundRect(
                    color = glowColor.copy(alpha = 0.30f * glowAlpha),
                    topLeft = Offset(-innerPad, -innerPad),
                    size = Size(size.width + innerPad * 2f, size.height + innerPad * 2f),
                    cornerRadius = CornerRadius(baseCorner + innerPad)
                )
            }
        }
        .border(
            width = if (isFocused && showBorder) 2.dp else 0.dp,
            color = if (isFocused && showBorder) Color.White.copy(alpha = 0.86f) else Color.Transparent,
            shape = shape
        )
}
