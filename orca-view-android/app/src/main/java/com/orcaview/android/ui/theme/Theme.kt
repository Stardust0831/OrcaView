package com.orcaview.android.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * OrcaView 瑞士实验室浅色科研风配色体系（与桌面版 ui_tokens 统一语义）。
 */
object OrcaColors {
    val CanvasBg = Color(0xFFF4F6F9)
    val CardSurface = Color(0xFFFFFFFF)
    val SubtleSurface = Color(0xFFF8FAFC)
    val Border = Color(0xFFE2E8F0)
    val BorderStrong = Color(0xFFCBD5E1)

    val TextPrimary = Color(0xFF0F172A)
    val TextSecondary = Color(0xFF475569)
    val TextMuted = Color(0xFF94A3B8)

    val Cobalt = Color(0xFF2563EB)
    val CobaltSoft = Color(0xFFEFF6FF)
    val Emerald = Color(0xFF059669)
    val EmeraldSoft = Color(0xFFECFDF5)
    val Crimson = Color(0xFFDC2626)
    val CrimsonSoft = Color(0xFFFEF2F2)
    val Amber = Color(0xFFD97706)
    val AmberSoft = Color(0xFFFFFBEB)
    val SlatePlot = Color(0xFF334155)
}

private val OrcaLightColorScheme = lightColorScheme(
    primary = OrcaColors.Cobalt,
    onPrimary = Color.White,
    primaryContainer = OrcaColors.CobaltSoft,
    onPrimaryContainer = OrcaColors.TextPrimary,
    secondary = OrcaColors.SlatePlot,
    onSecondary = Color.White,
    background = OrcaColors.CanvasBg,
    onBackground = OrcaColors.TextPrimary,
    surface = OrcaColors.CardSurface,
    onSurface = OrcaColors.TextPrimary,
    surfaceVariant = OrcaColors.SubtleSurface,
    onSurfaceVariant = OrcaColors.TextSecondary,
    outline = OrcaColors.Border,
    error = OrcaColors.Crimson,
    errorContainer = OrcaColors.CrimsonSoft,
)

@Composable
fun OrcaViewTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = OrcaLightColorScheme,
        content = content,
    )
}
