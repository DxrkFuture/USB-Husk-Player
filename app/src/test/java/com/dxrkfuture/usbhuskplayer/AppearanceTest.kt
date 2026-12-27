package com.dxrkfuture.usbhuskplayer.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

class AppearanceTest {

    @Test
    fun `clamped bounds custom intensity and dim`() {
        val clamped = AppearanceSettings(customIntensity = 2.5f, customDim = -0.3f).clamped()
        assertEquals(1.0f, clamped.customIntensity, 0.0001f)
        assertEquals(0.0f, clamped.customDim, 0.0001f)

        val clampedHighDim = AppearanceSettings(customIntensity = 0.0f, customDim = 0.99f).clamped()
        assertEquals(0.1f, clampedHighDim.customIntensity, 0.0001f)
        assertEquals(0.85f, clampedHighDim.customDim, 0.0001f)
    }

    @Test
    fun `contrastingInk picks dark ink on light colors and soft white on dark colors`() {
        assertEquals(HuskDarkInk, contrastingInk(Color(0xFFEAECEF)))
        assertEquals(HuskSoftWhite, contrastingInk(Color(0xFF14161D)))
    }
}
