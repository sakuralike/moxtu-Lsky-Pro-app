package sbs.moxtu.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

private val LightColors = lightColorScheme(
    primary = Color(0xFF246C5C), onPrimary = Color.White,
    primaryContainer = Color(0xFFC7EBDF), onPrimaryContainer = Color(0xFF0B352B),
    secondary = Color(0xFF8D5362), onSecondary = Color.White,
    secondaryContainer = Color(0xFFF3E0E5), onSecondaryContainer = Color(0xFF442830),
    background = Color(0xFFFBF8F6), onBackground = Color(0xFF201C1A),
    surface = Color(0xFFFFFBFA), onSurface = Color(0xFF201D1B),
    surfaceVariant = Color(0xFFEEE7E4), onSurfaceVariant = Color(0xFF544C49),
    surfaceContainerLowest = Color(0xFFFFFDFB),
    surfaceContainerLow = Color(0xFFFBF5F2),
    surfaceContainer = Color(0xFFF5EFEC),
    surfaceContainerHigh = Color(0xFFEFE8E5),
    surfaceContainerHighest = Color(0xFFE8E1DE),
    outline = Color(0xFF817672), outlineVariant = Color(0xFFD6CCC8),
)
private val DarkColors = darkColorScheme(
    primary = Color(0xFF96D3BC), onPrimary = Color(0xFF003829),
    primaryContainer = Color(0xFF0C5140), onPrimaryContainer = Color(0xFFB5EFD7),
    secondary = Color(0xFFE9B1BF), onSecondary = Color(0xFF4B202B),
    secondaryContainer = Color(0xFF55333C), onSecondaryContainer = Color(0xFFFFD9E2),
    background = Color(0xFF101512), onBackground = Color(0xFFE6E8E3),
    surface = Color(0xFF161B18), onSurface = Color(0xFFE2E5E0),
    surfaceVariant = Color(0xFF414943), onSurfaceVariant = Color(0xFFC2CAC4),
    surfaceContainerLowest = Color(0xFF0E130F),
    surfaceContainerLow = Color(0xFF181E19),
    surfaceContainer = Color(0xFF1D241F),
    surfaceContainerHigh = Color(0xFF28302A),
    surfaceContainerHighest = Color(0xFF333B35),
    outline = Color(0xFF89938B), outlineVariant = Color(0xFF414943),
)
private val MoxtuShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

@Composable
fun MoxtuTheme(theme: String, content: @Composable () -> Unit) {
    val dark = when (theme) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
    val view = LocalView.current
    if (!view.isInEditMode) SideEffect {
        (view.context as? android.app.Activity)?.window?.let {
            WindowCompat.getInsetsController(it, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    MaterialTheme(colorScheme = if (dark) DarkColors else LightColors, typography = Typography(), shapes = MoxtuShapes, content = content)
}
