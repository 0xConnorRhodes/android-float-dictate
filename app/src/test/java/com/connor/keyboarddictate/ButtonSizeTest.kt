package com.connor.keyboarddictate

import org.junit.Assert.assertEquals
import org.junit.Test

class ButtonSizeTest {
    @Test
    fun defaultAndRangeSnap() {
        assertEquals(56, SettingsStore.snapButtonDp(56))
        assertEquals(40, SettingsStore.snapButtonDp(40))
        assertEquals(96, SettingsStore.snapButtonDp(96))
        assertEquals(40, SettingsStore.snapButtonDp(39))
        assertEquals(96, SettingsStore.snapButtonDp(97))
        assertEquals(40, SettingsStore.snapButtonDp(41))
        assertEquals(44, SettingsStore.snapButtonDp(42))
        assertEquals(44, SettingsStore.snapButtonDp(43))
    }

    @Test
    fun paddingScalesWithSize() {
        assertEquals(14, SettingsStore.paddingDp(56))
        assertEquals(10, SettingsStore.paddingDp(40))
        assertEquals(24, SettingsStore.paddingDp(96))
    }
}
