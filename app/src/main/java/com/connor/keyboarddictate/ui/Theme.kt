package com.connor.keyboarddictate.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val blue = Color(0xFF1565C0)
private val blueLight = Color(0xFF90CAF9)

@Composable
fun KeyboardDictateTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val scheme = if (darkTheme) {
        darkColorScheme(
            primary = blueLight,
            onPrimary = Color(0xFF0D2137),
            background = Color(0xFF0E141B),
            onBackground = Color(0xFFE6EEF6),
            surface = Color(0xFF16202A),
            onSurface = Color(0xFFE6EEF6),
            surfaceVariant = Color(0xFF243240),
            onSurfaceVariant = Color(0xFFC5D4E0),
            outline = Color(0xFF8AA0B4),
        )
    } else {
        lightColorScheme(
            primary = blue,
            onPrimary = Color.White,
            background = Color(0xFFF6F8FB),
            onBackground = Color(0xFF14202B),
            surface = Color.White,
            onSurface = Color(0xFF14202B),
            surfaceVariant = Color(0xFFE4EAF0),
            onSurfaceVariant = Color(0xFF3E5160),
            outline = Color(0xFF6B8194),
        )
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
