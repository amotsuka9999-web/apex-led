package apexled.app.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.core.view.WindowCompat
import apexled.app.data.ThemeMode

/** Escuro "neon": fundo quase preto azulado, ciano elétrico como destaque e roxo como secundária. */
private val Dark = darkColorScheme(
    primary = Color(0xFF22E5FF),
    onPrimary = Color(0xFF001F26),
    primaryContainer = Color(0xFF06343D),
    onPrimaryContainer = Color(0xFFB8F6FF),
    secondary = Color(0xFFA78BFF),
    onSecondary = Color(0xFF1A0B40),
    secondaryContainer = Color(0xFF2A1C55),
    onSecondaryContainer = Color(0xFFE3DAFF),
    tertiary = Color(0xFFFF4FD8),
    background = Color(0xFF070A0F),
    onBackground = Color(0xFFE8F1F8),
    surface = Color(0xFF0C1118),
    onSurface = Color(0xFFE8F1F8),
    surfaceVariant = Color(0xFF151C26),
    onSurfaceVariant = Color(0xFF93A4B8),
    surfaceContainer = Color(0xFF0F151E),
    surfaceContainerHigh = Color(0xFF141C27),
    surfaceContainerHighest = Color(0xFF1A2431),
    outline = Color(0xFF2A3747),
    outlineVariant = Color(0xFF1C2633),
    error = Color(0xFFFF5A6E),
)

private val Light = lightColorScheme(
    primary = Color(0xFF00695C),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFB6F2E6),
    onPrimaryContainer = Color(0xFF00201B),
    background = Color(0xFFF6F8FA),
    surface = Color.White,
    surfaceVariant = Color(0xFFE6ECF1),
    surfaceContainer = Color(0xFFEDF1F4),
    surfaceContainerHigh = Color(0xFFE6ECF1),
)

private val AppTypography = Typography(
    headlineMedium = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold, lineHeight = 34.sp),
    titleLarge = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 17.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 15.sp, lineHeight = 21.sp),
    labelLarge = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium),
)

private val AppShapes = Shapes(
    small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(24.dp),
)

@Composable
fun ApexTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) { ThemeMode.DARK -> true; ThemeMode.LIGHT -> false; ThemeMode.SYSTEM -> isSystemInDarkTheme() }
    val scheme = if (dark) Dark else Light
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
            window.statusBarColor = scheme.background.toArgb()
        }
    }
    MaterialTheme(colorScheme = scheme, typography = AppTypography, shapes = AppShapes, content = content)
}
