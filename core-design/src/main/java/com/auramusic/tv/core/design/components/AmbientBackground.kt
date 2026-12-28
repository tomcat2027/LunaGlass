package com.auramusic.tv.core.design.components

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.palette.graphics.Palette
import com.auramusic.tv.core.design.theme.AuraColors
import com.auramusic.tv.core.design.theme.LocalPerformanceMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.random.Random

@Immutable
data class AmbientPalette(
    val primary: Color = AuraColors.DefaultAmbientPrimary,
    val secondary: Color = AuraColors.DefaultAmbientSecondary,
    val accent: Color = AuraColors.DefaultAmbientAccent
)

suspend fun extractAmbientPalette(source: Bitmap): AmbientPalette = withContext(Dispatchers.Default) {
    val bitmap = if (source.config == Bitmap.Config.HARDWARE) {
        runCatching { source.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
            ?: return@withContext AmbientPalette()
    } else {
        source
    }
    val palette = Palette.from(bitmap).maximumColorCount(12).generate()
    val primaryInt = palette.getDarkVibrantColor(
        palette.getVibrantColor(
            palette.getDominantColor(AuraColors.DefaultAmbientPrimary.toArgb())
        )
    )
    val secondaryInt = palette.getDarkMutedColor(
        palette.getMutedColor(AuraColors.DefaultAmbientSecondary.toArgb())
    )
    val accentInt = palette.getLightVibrantColor(
        palette.getVibrantColor(AuraColors.DefaultAmbientAccent.toArgb())
    )
    AmbientPalette(
        primary = Color(primaryInt),
        secondary = Color(secondaryInt),
        accent = Color(accentInt)
    )
}

/**
 * Generates a lightweight 128x128 tileable film-grain noise texture (2.5% alpha)
 * to eliminate 8-bit dark-gradient color banding on 4K TV panels.
 */
private fun createTileableNoiseBitmap(size: Int = 128): ImageBitmap {
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val pixels = IntArray(size * size)
    val rng = Random(42_2026)
    for (i in pixels.indices) {
        val v = rng.nextInt(256)
        val alpha = 7
        pixels[i] = (alpha shl 24) or (v shl 16) or (v shl 8) or v
    }
    bmp.setPixels(pixels, 0, size, 0, 0, size, size)
    return bmp.asImageBitmap()
}

/**
 * 60fps GPU-accelerated dynamic ambient background:
 * - Zero per-frame Bitmap allocations or CPU texture uploads (pure GPU radial gradients)
 * - 750ms smooth color transitions + cinema edge vignette + 4K film-grain anti-banding
 */
@Composable
fun AmbientBackground(
    palette: AmbientPalette,
    modifier: Modifier = Modifier,
    dimAlpha: Float = 0.50f,
    content: @Composable BoxScope.() -> Unit
) {
    val performanceMode = LocalPerformanceMode.current
    val animSpec = tween<Color>(durationMillis = 750, easing = FastOutSlowInEasing)

    val animPrimary by animateColorAsState(palette.primary, animSpec, label = "ambientPrimary")
    val animSecondary by animateColorAsState(palette.secondary, animSpec, label = "ambientSecondary")
    val animAccent by animateColorAsState(palette.accent, animSpec, label = "ambientAccent")

    val noiseBrush = if (performanceMode) null else remember {
        ShaderBrush(
            ImageShader(
                image = createTileableNoiseBitmap(128),
                tileModeX = TileMode.Repeated,
                tileModeY = TileMode.Repeated
            )
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height

            // Base deep obsidian canvas
            drawRect(color = AuraColors.DeepBackdrop)

            // Blob 1: Primary upper-left diffuse glow (pure GPU shader)
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(
                        animPrimary.copy(alpha = 0.84f),
                        animPrimary.copy(alpha = 0.30f),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.22f, h * 0.28f),
                    radius = (w * 0.68f).coerceAtLeast(1f)
                )
            )

            // Blob 2: Secondary lower-right diffuse glow
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(
                        animSecondary.copy(alpha = 0.76f),
                        animSecondary.copy(alpha = 0.24f),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.80f, h * 0.76f),
                    radius = (w * 0.62f).coerceAtLeast(1f)
                )
            )

            if (!performanceMode) {
                // Blob 3: Accent subtle center-top highlight
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(animAccent.copy(alpha = 0.42f), Color.Transparent),
                        center = Offset(w * 0.58f, h * 0.16f),
                        radius = (w * 0.46f).coerceAtLeast(1f)
                    )
                )
            }

            // Contrast protection scrim
            drawRect(color = AuraColors.DeepBackdrop.copy(alpha = dimAlpha.coerceIn(0.42f, 0.60f)))

            // Cinema-grade edge vignette to focus attention on center content
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color.Transparent,
                        AuraColors.DeepBackdrop.copy(alpha = 0.44f)
                    ),
                    center = Offset(w * 0.5f, h * 0.46f),
                    radius = (w * 0.74f).coerceAtLeast(1f)
                )
            )

            // 4K anti-banding film-grain noise overlay
            if (noiseBrush != null) {
                drawRect(brush = noiseBrush)
            }
        }
        content()
    }
}
