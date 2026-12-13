package app.metanotes.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

// Colours from the approved mockups (light and dark).
private val Light = lightColorScheme(
    primary = Color(0xFF2F5BEA),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE7EDFD),
    onPrimaryContainer = Color(0xFF2F5BEA),
    secondaryContainer = Color(0xFFE7EDFD),
    onSecondaryContainer = Color(0xFF2F5BEA),
    tertiary = Color(0xFFC2410C),
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF1C1B1F),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1C1B1F),
    surfaceVariant = Color(0xFFF4F2EE),
    onSurfaceVariant = Color(0xFF5E5C66),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF9F8F5),
    surfaceContainer = Color(0xFFF4F2EE),
    surfaceContainerHigh = Color(0xFFE9E6E0),
    surfaceContainerHighest = Color(0xFFE2DFD8),
    outline = Color(0xFF8E8C95),
    outlineVariant = Color(0xFFE2DFD8),
    // Snackbars ("Note deleted · Undo") use the inverse colours.
    inverseSurface = Color(0xFF2A2A30),
    inverseOnSurface = Color(0xFFECEBEF),
    inversePrimary = Color(0xFF8EA8FF),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFBE4E2),
    onErrorContainer = Color(0xFF1C1B1F),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF8EA8FF),
    onPrimary = Color(0xFF0F1A3D),
    primaryContainer = Color(0xFF26304F),
    onPrimaryContainer = Color(0xFF8EA8FF),
    secondaryContainer = Color(0xFF26304F),
    onSecondaryContainer = Color(0xFF8EA8FF),
    tertiary = Color(0xFFFB923C),
    onTertiary = Color(0xFF131316),
    background = Color(0xFF131316),
    onBackground = Color(0xFFECEBEF),
    surface = Color(0xFF131316),
    onSurface = Color(0xFFECEBEF),
    surfaceVariant = Color(0xFF1F1F23),
    onSurfaceVariant = Color(0xFFA8A6B0),
    surfaceContainerLowest = Color(0xFF0E0E10),
    surfaceContainerLow = Color(0xFF19191C),
    surfaceContainer = Color(0xFF1F1F23),
    surfaceContainerHigh = Color(0xFF2A2A30),
    surfaceContainerHighest = Color(0xFF303036),
    outline = Color(0xFF6E6C76),
    outlineVariant = Color(0xFF303036),
    inverseSurface = Color(0xFFECEBEF),
    inverseOnSurface = Color(0xFF1C1B1F),
    inversePrimary = Color(0xFF2F5BEA),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF131316),
    errorContainer = Color(0xFF4A1D1A),
    onErrorContainer = Color(0xFFECEBEF),
)

/** Colours the mockups use that Material's scheme has no slot for. */
@Immutable
data class ExtraColors(
    val synced: Color,
    val attention: Color,
    val attentionSoft: Color,
    /** Behind the matched words in search results. */
    val searchMark: Color,
)

private val LightExtra = ExtraColors(synced = Color(0xFF2E7D32), attention = Color(0xFFC2410C), attentionSoft = Color(0xFFFDEBDD), searchMark = Color(0xFFFFE58A))
private val DarkExtra = ExtraColors(synced = Color(0xFF81C784), attention = Color(0xFFFB923C), attentionSoft = Color(0xFF3D2716), searchMark = Color(0xFF6B5A12))

val LocalExtraColors = staticCompositionLocalOf { LightExtra }

/**
 * The app's theme. [dynamicColor] takes the colours from the wallpaper (Android 12 and later; Settings,
 * "Colours from wallpaper"); otherwise the mockups' colours are used.
 */
@Composable
fun MetanotesTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val scheme: ColorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= 31 ->
            if (darkTheme) dynamicDarkColorScheme(LocalContext.current) else dynamicLightColorScheme(LocalContext.current)
        darkTheme -> Dark
        else -> Light
    }
    CompositionLocalProvider(LocalExtraColors provides if (darkTheme) DarkExtra else LightExtra) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
