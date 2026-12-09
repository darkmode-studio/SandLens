package com.darkmodestudio.sandlens.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

object SandTokens {
    val CanvasBg = Color(0xFFF2EDE4)
    val BaseLayer = Color(0xFFF4F0E8)
    val RaisedLayer = Color(0xFFF8F5EE)
    val InsetLayer = Color(0xFFE9E2D4)
    val PressedLayer = Color(0xFFDED6C6)
    val LightHighlight = Color(0xFFFFFFFF)
    val DarkShadow = Color(0xFFD5CCB9)

    val TealPrimary = Color(0xFF11545C)
    val TealPressed = Color(0xFF0C3E44)
    val TealGlow = Color(0x5511545C)

    val InkPrimary = Color(0xFF1E2424)
    val InkSecondary = Color(0xFF6E6B64)
    val TooltipDark = Color(0xFF2B2F2F)
    val DisabledBg = Color(0xFFC8C4BA)
    val ErrorTerracotta = Color(0xFFA8433A)
    val BorderHairline = Color(0xFFE0D8C8)

    val RadiusXs = 4.dp
    val RadiusSm = 8.dp
    val RadiusMd = 12.dp
    val RadiusLg = 16.dp
    val RadiusXl = 24.dp

    val BorderThin = 1.dp
    val BorderRegular = 2.dp
    val BorderThick = 4.dp
}

private val SandColorScheme = lightColorScheme(
    primary = SandTokens.TealPrimary,
    onPrimary = Color.White,
    background = SandTokens.CanvasBg,
    onBackground = SandTokens.InkPrimary,
    surface = SandTokens.BaseLayer,
    onSurface = SandTokens.InkPrimary,
    surfaceVariant = SandTokens.InsetLayer,
    onSurfaceVariant = SandTokens.InkSecondary,
    error = SandTokens.ErrorTerracotta,
    outline = SandTokens.BorderHairline,
)

@Composable
fun SandTactileTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SandColorScheme,
        content = content
    )
}
