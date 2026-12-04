package com.rajma.agent.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkColors = darkColorScheme(
    primary = Iris,
    onPrimary = Color.White,
    primaryContainer = Iris.copy(alpha = 0.18f),
    onPrimaryContainer = IrisSoft,
    secondary = Heat,
    onSecondary = Color(0xFF2A1B00),
    tertiary = Mint,
    onTertiary = Color(0xFF04240F),
    background = Ink,
    onBackground = Color(0xFFE8EAEE),
    surface = InkElevated,
    onSurface = Color(0xFFE8EAEE),
    surfaceVariant = InkSurface,
    onSurfaceVariant = Mist,
    outline = InkOutline,
    outlineVariant = InkOutline,
    error = Chili,
    onError = Color.White,
)

private val LightColors = lightColorScheme(
    primary = Iris,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE7E1FF),
    onPrimaryContainer = Color(0xFF26155C),
    secondary = Heat,
    onSecondary = Color(0xFF2A1B00),
    tertiary = Color(0xFF1F9D55),
    background = Paper,
    onBackground = PaperInk,
    surface = PaperElevated,
    onSurface = PaperInk,
    surfaceVariant = Color(0xFFEFEEE9),
    onSurfaceVariant = Color(0xFF5A6068),
    outline = PaperOutline,
    outlineVariant = PaperOutline,
    error = Chili,
    onError = Color.White,
)

@Composable
fun RajmaTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = RajmaTypography,
        content = content,
    )
}