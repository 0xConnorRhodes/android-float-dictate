package com.connor.keyboarddictate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ButtonPlacementTest {
    @Test
    fun noSavedSpotUsesTheDefaultAnchor() {
        val spot = ButtonPlacement.resolve(
            savedXFraction = null,
            savedYFraction = null,
            screenWidth = 1080,
            screenHeight = 2340,
            statusTop = 66,
            size = 154,
            margin = 28,
            defaultX = 800,
            defaultY = 1400,
        )
        assertFalse(spot.usedSaved)
        assertEquals(800, spot.x)
        assertEquals(1400, spot.y)
    }

    @Test
    fun savedFractionComesBackOnTheSameScreen() {
        val spot = ButtonPlacement.resolve(
            savedXFraction = 120f / 1080f,
            savedYFraction = 800f / 2340f,
            screenWidth = 1080,
            screenHeight = 2340,
            statusTop = 66,
            size = 154,
            margin = 28,
            defaultX = 899,
            defaultY = 1392,
        )
        assertTrue(spot.usedSaved)
        assertEquals(120, spot.x)
        assertEquals(800, spot.y)
    }

    @Test
    fun savedFractionScalesOntoADifferentDisplay() {
        val spot = ButtonPlacement.resolve(
            savedXFraction = 0.1f,
            savedYFraction = 0.4f,
            screenWidth = 2076,
            screenHeight = 2152,
            statusTop = 80,
            size = 168,
            margin = 30,
            defaultX = 1800,
            defaultY = 900,
        )
        assertTrue(spot.usedSaved)
        assertEquals((0.1f * 2076).toInt(), spot.x)
        assertEquals((0.4f * 2152).toInt(), spot.y)
    }

    @Test
    fun offScreenFractionFallsBackToTheDefault() {
        val spot = ButtonPlacement.resolve(
            savedXFraction = 1.4f,
            savedYFraction = -0.2f,
            screenWidth = 1080,
            screenHeight = 2340,
            statusTop = 66,
            size = 154,
            margin = 28,
            defaultX = 800,
            defaultY = 1400,
        )
        assertFalse(spot.usedSaved)
        assertEquals(800, spot.x)
        assertEquals(1400, spot.y)
    }

    @Test
    fun clampKeepsTheButtonFullyOnScreen() {
        val spot = ButtonPlacement.resolve(
            savedXFraction = 0.99f,
            savedYFraction = 0.01f,
            screenWidth = 1080,
            screenHeight = 2340,
            statusTop = 66,
            size = 154,
            margin = 28,
            defaultX = 100,
            defaultY = 100,
        )
        assertTrue(spot.usedSaved)
        assertTrue(spot.x + 154 + 28 <= 1080)
        assertTrue(spot.y >= 66 + 28)
    }

    @Test
    fun keepCenterHoldsTheVisualMiddle() {
        val kept = ButtonPlacement.keepCenter(
            oldX = 100,
            oldY = 200,
            oldSize = 154,
            newSize = 252,
            screenWidth = 1080,
            screenHeight = 2340,
            statusTop = 66,
            margin = 28,
        )
        assertEquals(100 + 154 / 2, kept.x + 252 / 2)
        assertEquals(200 + 154 / 2, kept.y + 252 / 2)
        assertTrue(kept.usedSaved)
    }

    @Test
    fun keepCenterClampsAGrownButtonOnTheRightEdge() {
        val kept = ButtonPlacement.keepCenter(
            oldX = 900,
            oldY = 200,
            oldSize = 154,
            newSize = 252,
            screenWidth = 1080,
            screenHeight = 2340,
            statusTop = 66,
            margin = 28,
        )
        assertTrue(kept.x + 252 + 28 <= 1080)
        assertTrue(kept.x >= 28)
        assertTrue(kept.y >= 66 + 28)
    }
}
