package com.connor.keyboarddictate

import org.junit.Assert.assertEquals
import org.junit.Test

class ButtonAppearanceTest {
    @Test
    fun defaultsMatchTheShippedLook() {
        assertEquals(0xFF1565C0.toInt(), SettingsStore.DEFAULT_BUTTON_BG)
        assertEquals(0xFFFFFFFF.toInt(), SettingsStore.DEFAULT_BUTTON_FG)
        assertEquals(100, SettingsStore.DEFAULT_BUTTON_OPACITY)
        assertEquals(24, SettingsStore.MIN_BUTTON_DP)
        assertEquals(96, SettingsStore.MAX_BUTTON_DP)
    }

    @Test
    fun opacitySnapsToFivePercentSteps() {
        assertEquals(100, SettingsStore.snapOpacityPercent(100))
        assertEquals(20, SettingsStore.snapOpacityPercent(20))
        assertEquals(20, SettingsStore.snapOpacityPercent(0))
        assertEquals(100, SettingsStore.snapOpacityPercent(130))
        assertEquals(20, SettingsStore.snapOpacityPercent(22))
        assertEquals(25, SettingsStore.snapOpacityPercent(23))
        assertEquals(60, SettingsStore.snapOpacityPercent(62))
        assertEquals(65, SettingsStore.snapOpacityPercent(63))
        assertEquals(50, SettingsStore.snapOpacityPercent(50))
    }

    @Test
    fun opacityFractionIsTheSnappedPercent() {
        assertEquals(1.0f, SettingsStore.opacityFraction(100), 0.0001f)
        assertEquals(0.2f, SettingsStore.opacityFraction(20), 0.0001f)
        assertEquals(0.5f, SettingsStore.opacityFraction(52), 0.0001f)
    }
}
