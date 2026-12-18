package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private val DarkColorScheme = darkColorScheme(
    primary = DocBluePrimaryDark,
    onPrimary = DocOnPrimaryDark,
    primaryContainer = DocPrimaryContainerDark,
    onPrimaryContainer = DocOnPrimaryContainerDark,
    secondary = DocTealSecondaryDark,
    onSecondary = DocOnSecondaryDark,
    secondaryContainer = DocSecondaryContainerDark,
    onSecondaryContainer = DocOnSecondaryContainerDark,
    tertiary = DocAmberTertiaryDark,
    onTertiary = DocOnTertiaryDark,
    tertiaryContainer = DocTertiaryContainerDark,
    onTertiaryContainer = DocOnTertiaryContainerDark,
    background = DocDarkBackground,
    onBackground = DocDarkOnBackground,
    surface = DocDarkSurface,
    onSurface = DocDarkOnSurface,
    surfaceVariant = DocDarkSurfaceVariant,
    onSurfaceVariant = DocDarkOnSurfaceVariant,
    outline = DocDarkOutline
)

private val LightColorScheme = lightColorScheme(
    primary = DocBluePrimary,
    onPrimary = DocOnPrimary,
    primaryContainer = DocPrimaryContainer,
    onPrimaryContainer = DocOnPrimaryContainer,
    secondary = DocTealSecondary,
    onSecondary = DocOnSecondary,
    secondaryContainer = DocSecondaryContainer,
    onSecondaryContainer = DocOnSecondaryContainer,
    tertiary = DocAmberTertiary,
    onTertiary = DocOnTertiary,
    tertiaryContainer = DocTertiaryContainer,
    onTertiaryContainer = DocOnTertiaryContainer,
    background = DocLightBackground,
    onBackground = DocLightOnBackground,
    surface = DocLightSurface,
    onSurface = DocLightOnSurface,
    surfaceVariant = DocLightSurfaceVariant,
    onSurfaceVariant = DocLightOnSurfaceVariant,
    outline = DocLightOutline
)

val DocBoxShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun DocBoxTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = DocBoxShapes,
        content = content
    )
}
