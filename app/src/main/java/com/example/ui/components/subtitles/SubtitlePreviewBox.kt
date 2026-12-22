package com.example.ui.components.subtitles

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun SubtitlePreviewBox(
    settings: SubtitleAppearanceSettings,
    modifier: Modifier = Modifier,
    sampleText: String = "AniCore: Japanese audio with English subtitles."
) {
    // A stylized preview viewport representing video playback
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(170.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF14141E))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
            .testTag("subtitle_preview_box")
    ) {
        // Decorative video scene backdrop representation
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(10.dp)
                .background(Color(0x33FFFFFF), RoundedCornerShape(4.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp)
        ) {
            Text(
                text = "Preview Video",
                fontSize = 10.sp,
                color = Color(0xBBFFFFFF)
            )
        }

        // Subtitle container vertically positioned based on settings.verticalPositionFraction
        val bottomBias = 1f - (settings.verticalPositionFraction * 1.5f).coerceIn(0f, 1.6f)
        val alignment = androidx.compose.ui.BiasAlignment(0f, bottomBias)

        Box(
            modifier = Modifier
                .align(alignment)
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(Color.Black.copy(alpha = settings.backgroundOpacity))
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            val textShadow = if (settings.shadowEnabled) {
                Shadow(
                    color = Color.Black.copy(alpha = 0.9f),
                    offset = Offset(2f, 2f),
                    blurRadius = 3f
                )
            } else {
                null
            }

            // Outline stroke layer (if outline enabled)
            if (settings.outlineEnabled) {
                Text(
                    text = sampleText,
                    fontSize = settings.fontSizeSp.sp,
                    fontWeight = settings.fontWeight.composeWeight,
                    fontFamily = settings.fontFamily.composeFamily,
                    textAlign = TextAlign.Center,
                    style = TextStyle(
                        drawStyle = Stroke(width = 3.5f),
                        color = Color.Black
                    ),
                    modifier = Modifier.testTag("subtitle_preview_outline")
                )
            }

            // Main text fill
            Text(
                text = sampleText,
                color = settings.textColor.composeColor,
                fontSize = settings.fontSizeSp.sp,
                fontWeight = settings.fontWeight.composeWeight,
                fontFamily = settings.fontFamily.composeFamily,
                textAlign = TextAlign.Center,
                style = TextStyle(
                    shadow = textShadow
                ),
                modifier = Modifier.testTag("subtitle_preview_text")
            )
        }
    }
}
