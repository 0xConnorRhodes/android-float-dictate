package com.connor.keyboarddictate

/**
 * Where the mic sits. A saved spot is a fraction of the screen it was
 * dragged on, so a later fold, unfold, or rotation lands in the same
 * relative place. Anything that would leave the button off-screen or
 * under the status bar is clamped back on, and a saved spot that cannot
 * be mapped (missing or outside 0..1) falls back to the default anchor.
 */
object ButtonPlacement {
    data class Spot(val x: Int, val y: Int, val usedSaved: Boolean)

    fun resolve(
        savedXFraction: Float?,
        savedYFraction: Float?,
        screenWidth: Int,
        screenHeight: Int,
        statusTop: Int,
        size: Int,
        margin: Int,
        defaultX: Int,
        defaultY: Int,
    ): Spot {
        val fallback = Spot(
            x = clamp(defaultX, screenWidth, size, margin),
            y = clamp(defaultY, screenHeight, size, statusTop + margin),
            usedSaved = false,
        )
        if (screenWidth <= 0 || screenHeight <= 0 || size <= 0) return fallback
        val fx = savedXFraction
        val fy = savedYFraction
        if (fx == null || fy == null || !fx.isFinite() || !fy.isFinite()) return fallback
        if (fx !in 0f..1f || fy !in 0f..1f) return fallback
        val rawX = (fx * screenWidth).toInt()
        val rawY = (fy * screenHeight).toInt()
        // A fraction in range always maps onto this screen. If the button
        // itself cannot fit (taller than the display), use the default.
        if (size > screenWidth || size > screenHeight) return fallback
        return Spot(
            x = clamp(rawX, screenWidth, size, margin),
            y = clamp(rawY, screenHeight, size, statusTop + margin),
            usedSaved = true,
        )
    }

    /**
     * New top-left for a size change that keeps the button's center where it
     * was, then clamps so the larger (or smaller) box stays fully on-screen.
     */
    fun keepCenter(
        oldX: Int,
        oldY: Int,
        oldSize: Int,
        newSize: Int,
        screenWidth: Int,
        screenHeight: Int,
        statusTop: Int,
        margin: Int,
    ): Spot {
        if (newSize <= 0) {
            return Spot(x = oldX, y = oldY, usedSaved = true)
        }
        val cx = oldX + oldSize.coerceAtLeast(0) / 2
        val cy = oldY + oldSize.coerceAtLeast(0) / 2
        return Spot(
            x = clamp(cx - newSize / 2, screenWidth, newSize, margin),
            y = clamp(cy - newSize / 2, screenHeight, newSize, statusTop + margin),
            usedSaved = true,
        )
    }

    /** Pull [value] so a [size] box sits fully inside 0..[extent], inset by [min]. */
    fun clamp(value: Int, extent: Int, size: Int, min: Int): Int {
        if (extent <= 0) return 0
        val lower = min.coerceIn(0, (extent - size).coerceAtLeast(0))
        val upper = (extent - size - min).coerceAtLeast(lower).coerceAtMost((extent - size).coerceAtLeast(0))
        return value.coerceIn(lower, upper)
    }
}
