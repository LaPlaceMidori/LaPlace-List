package com.laplacelist.android.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.laplace.ui.theme.LaPlacePalettes
import com.laplace.ui.theme.LaPlaceThemeMode
import com.laplace.ui.theme.parseHexColor

/**
 * Slim domain color helper for LaPlace List backed by shared LDS 3.0 [LaPlacePalettes] tokens.
 */
object LPColors {
    val Indigo = Color(0xFF5B5BD6)
    val Emerald = Color(0xFF2E9E83)
    val Blue = Color(0xFF2563EB)
    val Amber = Color(0xFFD97706)
    val Violet = Color(0xFF8B5CF6)
    val Danger = Color(0xFFE5484D)
    val Teal = Color(0xFF0D9488)
    val Graphite = Color(0xFF475569)
    val Pink = Color(0xFFDB2777)

    fun accent(key: String?): Color {
        val hex = LaPlacePalettes.resolveAccentKeyOrHex(
            raw = key,
            defaultHex = LaPlacePalettes.LIST_DEFAULT_ACCENT_HEX
        )
        return parseHexColor(hex, fallback = Emerald)
    }

    fun parseHex(raw: String?, fallback: Color = Emerald): Color =
        parseHexColor(raw, fallback = fallback)

    fun priorityColor(priority: Int): Color = when (priority) {
        5 -> Danger
        3 -> Amber
        1 -> Blue
        else -> Color(0xFF8E95A4)
    }

    fun priorityLabel(priority: Int): String = when (priority) {
        5 -> "高优先级"
        3 -> "中优先级"
        1 -> "低优先级"
        else -> "无优先级"
    }

    fun countdownColor(gradient: String?): Color = when (gradient) {
        "amber" -> Amber
        "blue" -> Blue
        "pink" -> Pink
        "indigo" -> Indigo
        "violet" -> Violet
        else -> Emerald
    }

    fun stickyPaperColor(paper: String?): Color = when (paper) {
        "green" -> Color(0xFFDCFCE7)
        "blue" -> Color(0xFFDBEAFE)
        "purple" -> Color(0xFFF3E8FF)
        "pink" -> Color(0xFFFCE7F3)
        else -> Color(0xFFFEF9C3)
    }

    val paletteHex: List<String> = LaPlacePalettes.accentPresets.map { "#${it.hex}" }
}

/**
 * App-level theme wrapper delegating 100% of typography, shapes, palettes, OLED True Dark,
 * and Edge-to-Edge status/navigation bar contrast syncing to shared `:laplace-ui` LDS 3.0.
 */
@Composable
fun LaPlaceTheme(
    themeMode: String = "system",
    accentKey: String = LaPlacePalettes.LIST_DEFAULT_ACCENT_HEX,
    oledTrueDark: Boolean = false,
    content: @Composable () -> Unit
) {
    com.laplace.ui.theme.LaPlaceTheme(
        accentColorHex = accentKey,
        themeMode = LaPlaceThemeMode.fromRaw(themeMode),
        eInkMode = false,
        oledTrueDark = oledTrueDark,
        defaultAccentHex = LaPlacePalettes.LIST_DEFAULT_ACCENT_HEX,
        content = content
    )
}
