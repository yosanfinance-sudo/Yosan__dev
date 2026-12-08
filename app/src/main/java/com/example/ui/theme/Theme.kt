package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

private val DarkColorScheme = darkColorScheme(
    primary = CobaltBlue,
    onPrimary = Color.White,
    primaryContainer = CobaltContainerDark,
    onPrimaryContainer = Color(0xFFD6E4FF),
    secondary = Color(0xFF9B9BA3),
    onSecondary = Color(0xFF000000),
    secondaryContainer = Color(0xFF1C1C20),
    onSecondaryContainer = Color(0xFFE5E5EA),
    tertiary = CobaltBlue,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFF1C1C20),
    onTertiaryContainer = Color(0xFFE5E5EA),
    background = DarkBackground,
    onBackground = DarkTextPrimary,
    surface = DarkSurface,
    onSurface = DarkTextPrimary,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkTextSecondary,
    outline = DarkBorder,
    outlineVariant = Color(0x14FFFFFF),
    error = ExpenseRed,
    onError = Color.White
)

private val LightColorScheme = lightColorScheme(
    primary = CobaltBluePrimary,
    onPrimary = Color.White,
    primaryContainer = CobaltContainerLight,
    onPrimaryContainer = Color(0xFF003A8C),
    secondary = Color(0xFF6E6E73),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF2F2F7),
    onSecondaryContainer = Color(0xFF1C1C1E),
    tertiary = CobaltBluePrimary,
    onTertiary = Color.White,
    tertiaryContainer = CobaltContainerLight,
    onTertiaryContainer = Color(0xFF003A8C),
    background = LightBackground,
    onBackground = LightTextPrimary,
    surface = LightSurface,
    onSurface = LightTextPrimary,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightTextSecondary,
    outline = LightBorder,
    outlineVariant = Color(0x0F000000),
    error = ExpenseRed,
    onError = Color.White
)

/**
 * Shared corner tokens. Cards, list rows, dialogs and fields use [AppShapes.Card] so the app
 * stays boxy; change the radius here to restyle every screen at once.
 */
object AppShapes {
    val Small = RoundedCornerShape(6.dp)
    val Card = RoundedCornerShape(8.dp)
}

private val YosanShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = AppShapes.Small,
    medium = AppShapes.Card,
    large = AppShapes.Card,
    extraLarge = AppShapes.Card
)

@Composable
fun FinanceManagerTheme(
    themeMode: String? = null,
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val isDark = when (themeMode?.uppercase()) {
        "LIGHT" -> false
        "DARK" -> true
        "SYSTEM" -> darkTheme
        else -> darkTheme
    }
    val colorScheme = if (isDark) DarkColorScheme else LightColorScheme

    val view = androidx.compose.ui.platform.LocalView.current
    if (!view.isInEditMode) {
        androidx.compose.runtime.SideEffect {
            val window = (view.context as? android.app.Activity)?.window
            if (window != null) {
                val insetsController = androidx.core.view.WindowCompat.getInsetsController(window, view)
                insetsController.isAppearanceLightStatusBars = !isDark
                insetsController.isAppearanceLightNavigationBars = !isDark
            }
        }
    }

    val context = androidx.compose.ui.platform.LocalContext.current
    val typography = androidx.compose.runtime.remember(context) { Typography.withFontFamily(appFontFamily(context)) }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = typography,
        shapes = YosanShapes,
        content = content
    )
}
