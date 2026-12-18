package com.vixion.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Scheme = darkColorScheme(
    primary = Color(0xFF4FD1C5),
    onPrimary = Color(0xFF00201D),
    background = Color(0xFF0B1F3A),
    onBackground = Color(0xFFE8EEF7),
    surface = Color(0xFF12294A),
    onSurface = Color(0xFFE8EEF7),
    error = Color(0xFFFF8A80),
)

@Composable
fun VixionTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = Scheme, content = content)
