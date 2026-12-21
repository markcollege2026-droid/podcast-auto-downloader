package com.example.podcastfetcher.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val Indigo = Color(0xFF3F51B5)
private val IndigoDark = Color(0xFF9FA8DA)
private val Teal = Color(0xFF00897B)

private val LightColors = lightColorScheme(
    primary = Indigo,
    secondary = Teal,
    tertiary = Color(0xFF7E57C2),
)

private val DarkColors = darkColorScheme(
    primary = IndigoDark,
    secondary = Color(0xFF80CBC4),
    tertiary = Color(0xFFB39DDB),
)

@Composable
fun PodcastFetcherTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colors = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        darkTheme -> DarkColors
        else -> LightColors
    }
    MaterialTheme(colorScheme = colors, content = content)
}
