package com.project.lol.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF1DB954),
    secondary = Color(0xFF191414),
    tertiary = Color(0xFF282828),
    background = Color.Black,
    surface = Color(0xFF191414),
    onBackground = Color.White,
    onSurface = Color.White,
)

@Composable
fun SpotiPlayTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = DarkColorScheme,
        content = content
    )
}
