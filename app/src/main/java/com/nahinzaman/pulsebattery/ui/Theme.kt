package com.nahinzaman.pulsebattery.ui

import android.content.Context
import android.os.Build
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.nahinzaman.pulsebattery.data.AppColorPalette
import com.nahinzaman.pulsebattery.data.ThemeMode

@Immutable
data class PulsePalette(
    val isDark: Boolean,
    val background: Color,
    val surfaceCard: Color,
    val surfaceElevated: Color,
    val borderSubtle: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val accentEmerald: Color,
    val accentCyan: Color,
    val accentAmber: Color,
    val accentCoral: Color,
    val pillBackground: Color
)

private data class PalettePair(
    val light: PulsePalette,
    val dark: PulsePalette
)

val LocalPulsePalette = staticCompositionLocalOf {
    buildStaticPalettePair(AppColorPalette.EMERALD_OCEAN).dark
}

fun palettePreviewSwatches(palette: AppColorPalette, context: Context? = null): List<Color> {
    if (palette == AppColorPalette.SYSTEM_WALLPAPER && context != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val dyn = dynamicLightColorScheme(context)
        return listOf(dyn.primary, dyn.tertiary, dyn.primaryContainer)
    }
    val pair = buildStaticPalettePair(palette)
    return listOf(pair.dark.accentEmerald, pair.dark.accentCyan, pair.light.surfaceCard)
}

private fun buildDynamicPalettePair(context: Context): PalettePair {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        return buildStaticPalettePair(AppColorPalette.EMERALD_OCEAN)
    }
    val dynLight = dynamicLightColorScheme(context)
    val dynDark = dynamicDarkColorScheme(context)

    val light = PulsePalette(
        isDark = false,
        background = dynLight.background,
        surfaceCard = lerp(Color.White, dynLight.primaryContainer, 0.08f),
        surfaceElevated = lerp(dynLight.surfaceVariant, Color.White, 0.35f),
        borderSubtle = dynLight.outlineVariant,
        textPrimary = dynLight.onBackground,
        textSecondary = dynLight.onSurfaceVariant,
        textMuted = lerp(dynLight.onSurfaceVariant, dynLight.background, 0.32f),
        accentEmerald = dynLight.primary,
        accentCyan = dynLight.tertiary,
        accentAmber = Color(0xFFD97706),
        accentCoral = dynLight.error,
        pillBackground = lerp(dynLight.secondaryContainer, Color.White, 0.25f)
    )

    val dark = PulsePalette(
        isDark = true,
        background = lerp(Color(0xFF090B0F), dynDark.background, 0.65f),
        surfaceCard = lerp(Color(0xFF12161E), dynDark.surfaceVariant, 0.28f),
        surfaceElevated = lerp(Color(0xFF1A202B), dynDark.surfaceVariant, 0.48f),
        borderSubtle = lerp(Color(0xFF28303E), dynDark.outlineVariant, 0.55f),
        textPrimary = dynDark.onBackground,
        textSecondary = dynDark.onSurfaceVariant,
        textMuted = lerp(dynDark.onSurfaceVariant, dynDark.background, 0.35f),
        accentEmerald = lerp(dynDark.primary, dynLight.primary, 0.32f),
        accentCyan = dynDark.tertiary,
        accentAmber = Color(0xFFFBBF24),
        accentCoral = Color(0xFFFB7185),
        pillBackground = lerp(Color(0xFF1B222E), dynDark.secondaryContainer, 0.45f)
    )
    return PalettePair(light = light, dark = dark)
}

private fun buildStaticPalettePair(palette: AppColorPalette): PalettePair = when (palette) {
    AppColorPalette.SYSTEM_WALLPAPER,
    AppColorPalette.EMERALD_OCEAN -> PalettePair(
        light = PulsePalette(
            isDark = false,
            background = Color(0xFFF5F7FB),
            surfaceCard = Color(0xFFFFFFFF),
            surfaceElevated = Color(0xFFF0F4FA),
            borderSubtle = Color(0xFFE2E8F2),
            textPrimary = Color(0xFF0F172A),
            textSecondary = Color(0xFF475569),
            textMuted = Color(0xFF8392A7),
            accentEmerald = Color(0xFF059669),
            accentCyan = Color(0xFF0284C7),
            accentAmber = Color(0xFFD97706),
            accentCoral = Color(0xFFE11D48),
            pillBackground = Color(0xFFEAF0F8)
        ),
        dark = PulsePalette(
            isDark = true,
            background = Color(0xFF090C12),
            surfaceCard = Color(0xFF111621),
            surfaceElevated = Color(0xFF171E2C),
            borderSubtle = Color(0xFF20293B),
            textPrimary = Color(0xFFF4F7FC),
            textSecondary = Color(0xFF9AA7BD),
            textMuted = Color(0xFF65738B),
            accentEmerald = Color(0xFF10B981),
            accentCyan = Color(0xFF38BDF8),
            accentAmber = Color(0xFFFBBF24),
            accentCoral = Color(0xFFFB7185),
            pillBackground = Color(0xFF182030)
        )
    )

    AppColorPalette.CRIMSON_PEARL -> PalettePair(
        light = PulsePalette(
            isDark = false,
            background = Color(0xFFFBF8F8),
            surfaceCard = Color(0xFFFFFFFF),
            surfaceElevated = Color(0xFFF7EFEF),
            borderSubtle = Color(0xFFEDDEDE),
            textPrimary = Color(0xFF181011),
            textSecondary = Color(0xFF5C4749),
            textMuted = Color(0xFF8F7679),
            accentEmerald = Color(0xFFDC2626),
            accentCyan = Color(0xFF475569),
            accentAmber = Color(0xFFD97706),
            accentCoral = Color(0xFFB91C1C),
            pillBackground = Color(0xFFF5E9E9)
        ),
        dark = PulsePalette(
            isDark = true,
            background = Color(0xFF0C090A),
            surfaceCard = Color(0xFF161113),
            surfaceElevated = Color(0xFF20181B),
            borderSubtle = Color(0xFF32252A),
            textPrimary = Color(0xFFFCF7F7),
            textSecondary = Color(0xFFBBA8AC),
            textMuted = Color(0xFF847075),
            accentEmerald = Color(0xFFEF4444),
            accentCyan = Color(0xFFE2E8F0),
            accentAmber = Color(0xFFF59E0B),
            accentCoral = Color(0xFFFB7185),
            pillBackground = Color(0xFF241B1F)
        )
    )

    AppColorPalette.ROYAL_GOLD -> PalettePair(
        light = PulsePalette(
            isDark = false,
            background = Color(0xFFFAF8F3),
            surfaceCard = Color(0xFFFFFFFF),
            surfaceElevated = Color(0xFFF4EFE4),
            borderSubtle = Color(0xFFE8DFCD),
            textPrimary = Color(0xFF19150E),
            textSecondary = Color(0xFF5C5242),
            textMuted = Color(0xFF8F8470),
            accentEmerald = Color(0xFFB4831D),
            accentCyan = Color(0xFF3F3A32),
            accentAmber = Color(0xFFD97706),
            accentCoral = Color(0xFFDC2626),
            pillBackground = Color(0xFFF2EBDC)
        ),
        dark = PulsePalette(
            isDark = true,
            background = Color(0xFF080807),
            surfaceCard = Color(0xFF13120F),
            surfaceElevated = Color(0xFF1D1B16),
            borderSubtle = Color(0xFF302B22),
            textPrimary = Color(0xFFFAF7F0),
            textSecondary = Color(0xFFB8B0A0),
            textMuted = Color(0xFF7D7567),
            accentEmerald = Color(0xFFD4A73A),
            accentCyan = Color(0xFFE7D3A3),
            accentAmber = Color(0xFFF59E0B),
            accentCoral = Color(0xFFFB7185),
            pillBackground = Color(0xFF211E18)
        )
    )

    AppColorPalette.COBALT_ICE -> PalettePair(
        light = PulsePalette(
            isDark = false,
            background = Color(0xFFF4F7FC),
            surfaceCard = Color(0xFFFFFFFF),
            surfaceElevated = Color(0xFFEDF2FA),
            borderSubtle = Color(0xFFDCE5F4),
            textPrimary = Color(0xFF0D1629),
            textSecondary = Color(0xFF475874),
            textMuted = Color(0xFF7D8EA8),
            accentEmerald = Color(0xFF2563EB),
            accentCyan = Color(0xFF64748B),
            accentAmber = Color(0xFFD97706),
            accentCoral = Color(0xFFE11D48),
            pillBackground = Color(0xFFE6EEF9)
        ),
        dark = PulsePalette(
            isDark = true,
            background = Color(0xFF070B14),
            surfaceCard = Color(0xFF101726),
            surfaceElevated = Color(0xFF172136),
            borderSubtle = Color(0xFF233252),
            textPrimary = Color(0xFFF3F7FF),
            textSecondary = Color(0xFF9EB0CE),
            textMuted = Color(0xFF667999),
            accentEmerald = Color(0xFF3B82F6),
            accentCyan = Color(0xFFCBD5E1),
            accentAmber = Color(0xFFFBBF24),
            accentCoral = Color(0xFFFB7185),
            pillBackground = Color(0xFF19243A)
        )
    )

    AppColorPalette.AMETHYST_MIST -> PalettePair(
        light = PulsePalette(
            isDark = false,
            background = Color(0xFFF8F6FC),
            surfaceCard = Color(0xFFFFFFFF),
            surfaceElevated = Color(0xFFF2EEFA),
            borderSubtle = Color(0xFFE5DCF5),
            textPrimary = Color(0xFF171126),
            textSecondary = Color(0xFF564B70),
            textMuted = Color(0xFF8A7FA3),
            accentEmerald = Color(0xFF7C3AED),
            accentCyan = Color(0xFFA855F7),
            accentAmber = Color(0xFFD97706),
            accentCoral = Color(0xFFE11D48),
            pillBackground = Color(0xFFEDE7F8)
        ),
        dark = PulsePalette(
            isDark = true,
            background = Color(0xFF0A0812),
            surfaceCard = Color(0xFF141022),
            surfaceElevated = Color(0xFF1D1730),
            borderSubtle = Color(0xFF2E254A),
            textPrimary = Color(0xFFF7F4FF),
            textSecondary = Color(0xFFAEA3C9),
            textMuted = Color(0xFF776C94),
            accentEmerald = Color(0xFF8B5CF6),
            accentCyan = Color(0xFFC084FC),
            accentAmber = Color(0xFFFBBF24),
            accentCoral = Color(0xFFFB7185),
            pillBackground = Color(0xFF211A36)
        )
    )

    AppColorPalette.SUNSET_CORAL -> PalettePair(
        light = PulsePalette(
            isDark = false,
            background = Color(0xFFFDF8F5),
            surfaceCard = Color(0xFFFFFFFF),
            surfaceElevated = Color(0xFFFAF0EA),
            borderSubtle = Color(0xFFF0DFD5),
            textPrimary = Color(0xFF1F140E),
            textSecondary = Color(0xFF664E40),
            textMuted = Color(0xFF997E6E),
            accentEmerald = Color(0xFFEA580C),
            accentCyan = Color(0xFFE11D48),
            accentAmber = Color(0xFFD97706),
            accentCoral = Color(0xFFDC2626),
            pillBackground = Color(0xFFF7EAE2)
        ),
        dark = PulsePalette(
            isDark = true,
            background = Color(0xFF0F0A08),
            surfaceCard = Color(0xFF1A120E),
            surfaceElevated = Color(0xFF241914),
            borderSubtle = Color(0xFF38271F),
            textPrimary = Color(0xFFFFF7F2),
            textSecondary = Color(0xFFC4ABA0),
            textMuted = Color(0xFF8C7368),
            accentEmerald = Color(0xFFF97316),
            accentCyan = Color(0xFFFB7185),
            accentAmber = Color(0xFFFBBF24),
            accentCoral = Color(0xFFEF4444),
            pillBackground = Color(0xFF291D17)
        )
    )

    AppColorPalette.FOREST_SAGE -> PalettePair(
        light = PulsePalette(
            isDark = false,
            background = Color(0xFFF4F9F5),
            surfaceCard = Color(0xFFFFFFFF),
            surfaceElevated = Color(0xFFECF4EE),
            borderSubtle = Color(0xFFD9E8DD),
            textPrimary = Color(0xFF0F1D14),
            textSecondary = Color(0xFF445D4C),
            textMuted = Color(0xFF799281),
            accentEmerald = Color(0xFF15803D),
            accentCyan = Color(0xFF0D9488),
            accentAmber = Color(0xFFD97706),
            accentCoral = Color(0xFFE11D48),
            pillBackground = Color(0xFFE6F1E9)
        ),
        dark = PulsePalette(
            isDark = true,
            background = Color(0xFF070D09),
            surfaceCard = Color(0xFF101A13),
            surfaceElevated = Color(0xFF17251C),
            borderSubtle = Color(0xFF24392B),
            textPrimary = Color(0xFFF2FAF4),
            textSecondary = Color(0xFF9AB5A2),
            textMuted = Color(0xFF66806E),
            accentEmerald = Color(0xFF22C55E),
            accentCyan = Color(0xFF5EEAD4),
            accentAmber = Color(0xFFFBBF24),
            accentCoral = Color(0xFFFB7185),
            pillBackground = Color(0xFF19291F)
        )
    )

    AppColorPalette.ROSE_BLUSH -> PalettePair(
        light = PulsePalette(
            isDark = false,
            background = Color(0xFFFDF6F9),
            surfaceCard = Color(0xFFFFFFFF),
            surfaceElevated = Color(0xFFFAEDF3),
            borderSubtle = Color(0xFFF1DCE6),
            textPrimary = Color(0xFF201018),
            textSecondary = Color(0xFF694858),
            textMuted = Color(0xFF9B7989),
            accentEmerald = Color(0xFFDB2777),
            accentCyan = Color(0xFF9333EA),
            accentAmber = Color(0xFFD97706),
            accentCoral = Color(0xFFE11D48),
            pillBackground = Color(0xFFF7E6EE)
        ),
        dark = PulsePalette(
            isDark = true,
            background = Color(0xFF10080D),
            surfaceCard = Color(0xFF1A1016),
            surfaceElevated = Color(0xFF251720),
            borderSubtle = Color(0xFF3A2432),
            textPrimary = Color(0xFFFFF5FA),
            textSecondary = Color(0xFFC7A4B6),
            textMuted = Color(0xFF8F6E7F),
            accentEmerald = Color(0xFFEC4899),
            accentCyan = Color(0xFFF472B6),
            accentAmber = Color(0xFFFBBF24),
            accentCoral = Color(0xFFFB7185),
            pillBackground = Color(0xFF291923)
        )
    )

    AppColorPalette.TEAL_SLATE -> PalettePair(
        light = PulsePalette(
            isDark = false,
            background = Color(0xFFF3F8F9),
            surfaceCard = Color(0xFFFFFFFF),
            surfaceElevated = Color(0xFFEAF3F5),
            borderSubtle = Color(0xFFD7E6EA),
            textPrimary = Color(0xFF0D1B1E),
            textSecondary = Color(0xFF425B61),
            textMuted = Color(0xFF769096),
            accentEmerald = Color(0xFF0F766E),
            accentCyan = Color(0xFF0369A1),
            accentAmber = Color(0xFFD97706),
            accentCoral = Color(0xFFE11D48),
            pillBackground = Color(0xFFE3EFF2)
        ),
        dark = PulsePalette(
            isDark = true,
            background = Color(0xFF070D0F),
            surfaceCard = Color(0xFF0F181C),
            surfaceElevated = Color(0xFF162329),
            borderSubtle = Color(0xFF23363F),
            textPrimary = Color(0xFFF1F9FA),
            textSecondary = Color(0xFF97B2B8),
            textMuted = Color(0xFF637E85),
            accentEmerald = Color(0xFF14B8A6),
            accentCyan = Color(0xFF38BDF8),
            accentAmber = Color(0xFFFBBF24),
            accentCoral = Color(0xFFFB7185),
            pillBackground = Color(0xFF18272E)
        )
    )

    AppColorPalette.MONOCHROME_CLASSIC -> PalettePair(
        light = PulsePalette(
            isDark = false,
            background = Color(0xFFF4F4F5),
            surfaceCard = Color(0xFFFFFFFF),
            surfaceElevated = Color(0xFFECECEF),
            borderSubtle = Color(0xFFDCDCE0),
            textPrimary = Color(0xFF09090B),
            textSecondary = Color(0xFF4A4A52),
            textMuted = Color(0xFF7E7E88),
            accentEmerald = Color(0xFF18181B),
            accentCyan = Color(0xFF52525B),
            accentAmber = Color(0xFFD97706),
            accentCoral = Color(0xFFDC2626),
            pillBackground = Color(0xFFE6E6EA)
        ),
        dark = PulsePalette(
            isDark = true,
            background = Color(0xFF050506),
            surfaceCard = Color(0xFF111113),
            surfaceElevated = Color(0xFF1B1B1F),
            borderSubtle = Color(0xFF2C2C32),
            textPrimary = Color(0xFFFAFAFA),
            textSecondary = Color(0xFFA8A8B3),
            textMuted = Color(0xFF71717A),
            accentEmerald = Color(0xFF52525B),
            accentCyan = Color(0xFFD4D4D8),
            accentAmber = Color(0xFFFBBF24),
            accentCoral = Color(0xFFFB7185),
            pillBackground = Color(0xFF202025)
        )
    )
}

private val PulseTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 44.sp,
        lineHeight = 50.sp,
        letterSpacing = (-1.2).sp,
        fontFeatureSettings = "tnum"
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.5).sp,
        fontFeatureSettings = "tnum"
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontFeatureSettings = "tnum"
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp,
        fontFeatureSettings = "tnum"
    )
)

@Composable
fun PulseBatteryTheme(
    themeMode: ThemeMode,
    colorPalette: AppColorPalette = AppColorPalette.EMERALD_OCEAN,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val systemDark = isSystemInDarkTheme()
    val useDark = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> systemDark
    }

    val pair = remember(colorPalette, context) {
        if (colorPalette == AppColorPalette.SYSTEM_WALLPAPER) {
            buildDynamicPalettePair(context)
        } else {
            buildStaticPalettePair(colorPalette)
        }
    }

    // Single synchronized 120Hz theme interpolation clock instead of 12 independent color animations
    val darkFraction by animateFloatAsState(
        targetValue = if (useDark) 1f else 0f,
        animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing),
        label = "themeFraction"
    )

    val l = pair.light
    val d = pair.dark

    val background = lerp(l.background, d.background, darkFraction)
    val surfaceCard = lerp(l.surfaceCard, d.surfaceCard, darkFraction)
    val surfaceElevated = lerp(l.surfaceElevated, d.surfaceElevated, darkFraction)
    val borderSubtle = lerp(l.borderSubtle, d.borderSubtle, darkFraction)
    val textPrimary = lerp(l.textPrimary, d.textPrimary, darkFraction)
    val textSecondary = lerp(l.textSecondary, d.textSecondary, darkFraction)
    val textMuted = lerp(l.textMuted, d.textMuted, darkFraction)
    val accentEmerald = lerp(l.accentEmerald, d.accentEmerald, darkFraction)
    val accentCyan = lerp(l.accentCyan, d.accentCyan, darkFraction)
    val accentAmber = lerp(l.accentAmber, d.accentAmber, darkFraction)
    val accentCoral = lerp(l.accentCoral, d.accentCoral, darkFraction)
    val pillBg = lerp(l.pillBackground, d.pillBackground, darkFraction)

    val palette = PulsePalette(
        isDark = useDark,
        background = background,
        surfaceCard = surfaceCard,
        surfaceElevated = surfaceElevated,
        borderSubtle = borderSubtle,
        textPrimary = textPrimary,
        textSecondary = textSecondary,
        textMuted = textMuted,
        accentEmerald = accentEmerald,
        accentCyan = accentCyan,
        accentAmber = accentAmber,
        accentCoral = accentCoral,
        pillBackground = pillBg
    )

    val colorScheme = if (useDark) {
        darkColorScheme(
            primary = accentEmerald,
            secondary = accentCyan,
            background = background,
            surface = surfaceCard,
            surfaceVariant = surfaceElevated,
            onBackground = textPrimary,
            onSurface = textPrimary,
            outline = borderSubtle
        )
    } else {
        lightColorScheme(
            primary = accentEmerald,
            secondary = accentCyan,
            background = background,
            surface = surfaceCard,
            surfaceVariant = surfaceElevated,
            onBackground = textPrimary,
            onSurface = textPrimary,
            outline = borderSubtle
        )
    }

    CompositionLocalProvider(LocalPulsePalette provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = PulseTypography,
            content = content
        )
    }
}
