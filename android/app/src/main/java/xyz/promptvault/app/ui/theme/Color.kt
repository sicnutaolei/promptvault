package xyz.promptvault.app.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// 取自站点的镭射蓝 + 冷灰底，保持品牌一致。
val BrandBlue = Color(0xFF4F86D6)
val BrandBlueDark = Color(0xFF9FC2F2)
val BrandInk = Color(0xFF2F3A4A)
val BrandMist = Color(0xFFF6F8FB)

val LightColors = lightColorScheme(
    primary = BrandBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE3EEFC),
    onPrimaryContainer = Color(0xFF17365F),
    secondary = Color(0xFF6C7A90),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE8EDF4),
    onSecondaryContainer = Color(0xFF2B3547),
    tertiary = Color(0xFF8E6FB8),
    onTertiary = Color.White,
    background = BrandMist,
    onBackground = BrandInk,
    surface = Color.White,
    onSurface = BrandInk,
    surfaceVariant = Color(0xFFEEF2F7),
    onSurfaceVariant = Color(0xFF5F6B7C),
    outline = Color(0xFFCBD4E0),
    outlineVariant = Color(0xFFE4EAF2),
    error = Color(0xFFB3261E),
)

val DarkColors = darkColorScheme(
    primary = BrandBlueDark,
    onPrimary = Color(0xFF0B2747),
    primaryContainer = Color(0xFF264A78),
    onPrimaryContainer = Color(0xFFD8E7FF),
    secondary = Color(0xFFB4C2D6),
    onSecondary = Color(0xFF1E2A3B),
    secondaryContainer = Color(0xFF2A3546),
    onSecondaryContainer = Color(0xFFDBE4F2),
    tertiary = Color(0xFFD6BCF5),
    onTertiary = Color(0xFF33194F),
    background = Color(0xFF101418),
    onBackground = Color(0xFFE4E9F0),
    surface = Color(0xFF161C22),
    onSurface = Color(0xFFE4E9F0),
    surfaceVariant = Color(0xFF232B34),
    onSurfaceVariant = Color(0xFFAEBBCC),
    outline = Color(0xFF46525F),
    outlineVariant = Color(0xFF2C3540),
    error = Color(0xFFF2B8B5),
)
