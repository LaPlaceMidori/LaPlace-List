package com.laplacelist.android

import androidx.compose.ui.graphics.Color
import com.laplace.ui.theme.LaPlacePalettes
import com.laplace.ui.theme.buildLaPlaceTokens
import com.laplacelist.android.ui.theme.LPColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DesignSystemIntegrationTest {

    @Test
    fun testUnifiedAccentPaletteAndLegacyKeyResolution() {
        assertEquals("2E9E83", LaPlacePalettes.LIST_DEFAULT_ACCENT_HEX)
        assertEquals(8, LaPlacePalettes.accentPresets.size)
        assertEquals(8, LPColors.paletteHex.size)

        assertEquals("2E9E83", LaPlacePalettes.resolveAccentKeyOrHex("emerald", LaPlacePalettes.LIST_DEFAULT_ACCENT_HEX))
        assertEquals("5B5BD6", LaPlacePalettes.resolveAccentKeyOrHex("indigo", LaPlacePalettes.LIST_DEFAULT_ACCENT_HEX))
        assertEquals("2563EB", LaPlacePalettes.resolveAccentKeyOrHex("blue", LaPlacePalettes.LIST_DEFAULT_ACCENT_HEX))
        assertEquals("D97706", LaPlacePalettes.resolveAccentKeyOrHex("amber", LaPlacePalettes.LIST_DEFAULT_ACCENT_HEX))
        assertEquals("8B5CF6", LaPlacePalettes.resolveAccentKeyOrHex("violet", LaPlacePalettes.LIST_DEFAULT_ACCENT_HEX))
        assertEquals("E5484D", LaPlacePalettes.resolveAccentKeyOrHex("crimson", LaPlacePalettes.LIST_DEFAULT_ACCENT_HEX))
        assertEquals("0D9488", LaPlacePalettes.resolveAccentKeyOrHex("teal", LaPlacePalettes.LIST_DEFAULT_ACCENT_HEX))
        assertEquals("475569", LaPlacePalettes.resolveAccentKeyOrHex("graphite", LaPlacePalettes.LIST_DEFAULT_ACCENT_HEX))
        assertEquals("5B5BD6", LaPlacePalettes.resolveAccentKeyOrHex("#5B5BD6", LaPlacePalettes.LIST_DEFAULT_ACCENT_HEX))
        assertEquals("2E9E83", LaPlacePalettes.resolveAccentKeyOrHex("", LaPlacePalettes.LIST_DEFAULT_ACCENT_HEX))

        assertEquals(LPColors.Emerald, LPColors.accent("emerald"))
        assertEquals(LPColors.Indigo, LPColors.accent("#5B5BD6"))
        assertEquals(LPColors.Emerald, LPColors.parseHex("#2E9E83"))
    }

    @Test
    fun testLds3SurfaceTokensForLightDarkAndOled() {
        val light = buildLaPlaceTokens(
            accentColorHex = "emerald",
            isDark = false,
            eInkMode = false,
            oledTrueDark = false,
            defaultAccentHex = LaPlacePalettes.LIST_DEFAULT_ACCENT_HEX
        )
        assertFalse(light.isDark)
        assertFalse(light.isOled)
        assertEquals(Color(0xFFF6F7F9), light.surfaceCanvas)
        assertEquals(Color(0xFFFFFFFF), light.surfaceCard)

        val dark = buildLaPlaceTokens(
            accentColorHex = "emerald",
            isDark = true,
            eInkMode = false,
            oledTrueDark = false,
            defaultAccentHex = LaPlacePalettes.LIST_DEFAULT_ACCENT_HEX
        )
        assertTrue(dark.isDark)
        assertFalse(dark.isOled)
        assertEquals(Color(0xFF111318), dark.surfaceCanvas)
        assertEquals(Color(0xFF181B22), dark.surfaceCard)

        val oled = buildLaPlaceTokens(
            accentColorHex = "emerald",
            isDark = true,
            eInkMode = false,
            oledTrueDark = true,
            defaultAccentHex = LaPlacePalettes.LIST_DEFAULT_ACCENT_HEX
        )
        assertTrue(oled.isDark)
        assertTrue(oled.isOled)
        assertEquals(Color(0xFF000000), oled.surfaceCanvas)
        assertEquals(Color(0xFF101216), oled.surfaceCard)
    }
}
