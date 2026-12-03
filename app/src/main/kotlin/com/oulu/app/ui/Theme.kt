package com.oulu.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Named palettes.
 *
 * Each entry only describes its accent hues; the neutral surfaces and all
 * on-colours are derived in [darkScheme] / [lightScheme] so every theme keeps
 * the same contrast structure. Adding a palette therefore cannot accidentally
 * produce unreadable text, which is what happened when the roles were written
 * out by hand one by one.
 */
enum class AccentPalette(
    val id: String,
    val label: String,
    val darkAccent: Long,
    val lightAccent: Long,
    /** Neutral window base for dark mode. */
    val darkBase: Long,
    /** Neutral window base for light mode. */
    val lightBase: Long,
    /** Container step above the base, same hue. */
    val darkSurface: Long,
    val lightSurface: Long,
) {
    /**
     * True neutral grey, no hue at all.
     *
     * This is the answer to "the light theme is yellow": the previous base was
     * a warm off-white and a tint over it stayed warm. Here the base is pure
     * grey, so it cannot pick up a cast.
     */
    MONO(
        "mono", "纯灰", 0xFFBFC4CB, 0xFF4A5058,
        darkBase = 0xFF141517, lightBase = 0xFFF5F6F7,
        darkSurface = 0xFF1D1E21, lightSurface = 0xFFFFFFFF,
    ),
    /** Warm sage green on a cool off-white. */
    GREEN(
        "green", "松绿", 0xFF7BA893, 0xFF3D6B5B,
        darkBase = 0xFF141A18, lightBase = 0xFFF4F7F4,
        darkSurface = 0xFF1C2422, lightSurface = 0xFFFFFFFF,
    ),
    /** Cool slate blue on a clean white-blue. */
    BLUE(
        "blue", "藏青", 0xFF8FB4E3, 0xFF2F5D8C,
        darkBase = 0xFF111823, lightBase = 0xFFF2F6FB,
        darkSurface = 0xFF1A2432, lightSurface = 0xFFFFFFFF,
    ),
    /** Violet on a lavender white. */
    PURPLE(
        "purple", "紫藤", 0xFFBFA6E0, 0xFF5B4287,
        darkBase = 0xFF16121F, lightBase = 0xFFF6F3FA,
        darkSurface = 0xFF221B2E, lightSurface = 0xFFFFFFFF,
    ),
    /** Warm amber on a cream base. */
    AMBER(
        "amber", "琥珀", 0xFFE0BE86, 0xFF8A6224,
        darkBase = 0xFF1A160F, lightBase = 0xFFFBF6EC,
        darkSurface = 0xFF262015, lightSurface = 0xFFFFFCF5,
    ),
    /** Rose on a pink-tinted white. */
    ROSE(
        "rose", "玫红", 0xFFE8A6B8, 0xFF9C3454,
        darkBase = 0xFF1B1216, lightBase = 0xFFFBF3F5,
        darkSurface = 0xFF271B20, lightSurface = 0xFFFFFCFD,
    ),
    ;

    companion object {
        // Neutral is the least surprising default for a new install: it cannot
        // read as "the wrong colour" the way a tinted palette can.
        fun fromId(id: String): AccentPalette = entries.firstOrNull { it.id == id } ?: MONO
    }
}

private fun darkScheme(palette: AccentPalette) = darkColorScheme(
    primary = Color(palette.darkAccent),
    // Very dark on-accent keeps the ratio high: the accents are pastel.
    onPrimary = Color(0xFF10161C),
    primaryContainer = Color(palette.darkSurface).lift(0.10f),
    onPrimaryContainer = Color(0xFFE9EFF5),
    secondary = Color(0xFFB8C4BC),
    onSecondary = Color(0xFF1A211D),
    secondaryContainer = Color(0xFF333D38),
    onSecondaryContainer = Color(0xFFDCE5DE),
    tertiary = Color(0xFFC9B98A),
    onTertiary = Color(0xFF241E08),
    background = Color(palette.darkBase),
    onBackground = Color(0xFFF2EFE9),
    surface = Color(palette.darkSurface),
    onSurface = Color(0xFFF2EFE9),
    surfaceVariant = Color(palette.darkSurface).lift(0.05f),
    onSurfaceVariant = Color(0xFFC6CCD6),
    surfaceContainer = Color(palette.darkBase).lift(0.03f),
    surfaceContainerHigh = Color(palette.darkBase).lift(0.06f),
    surfaceContainerHighest = Color(palette.darkBase).lift(0.10f),
    outline = Color(0xFF5C6470),
    outlineVariant = Color(0xFF3A4150),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF5C1A18),
    onErrorContainer = Color(0xFFFFDAD6),
)

private fun lightScheme(palette: AccentPalette) = lightColorScheme(
    primary = Color(palette.lightAccent),
    onPrimary = Color.White,
    primaryContainer = Color(palette.lightBase).darken(0.06f),
    onPrimaryContainer = Color(0xFF0C201A),
    secondary = Color(0xFF5A6B62),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCE5DE),
    onSecondaryContainer = Color(0xFF17201B),
    background = Color(palette.lightBase),
    onBackground = Color(0xFF1C2028),
    surface = Color(palette.lightSurface),
    onSurface = Color(0xFF1C2028),
    surfaceVariant = Color(palette.lightBase).darken(0.05f),
    onSurfaceVariant = Color(0xFF4A515C),
    surfaceContainer = Color(palette.lightBase).darken(0.02f),
    surfaceContainerHigh = Color(palette.lightBase).darken(0.045f),
    surfaceContainerHighest = Color(palette.lightBase).darken(0.07f),
    outline = Color(0xFF7A828D),
    outlineVariant = Color(palette.lightBase).darken(0.12f),
)

/** Lightens toward white by [amount] (0..1). */
private fun Color.lift(amount: Float): Color = compositeOver(Color.White, amount)

/** Darkens toward black by [amount] (0..1). */
private fun Color.darken(amount: Float): Color = compositeOver(Color.Black, amount)

/** Blends [this] over [under] using this colour's alpha. */
private fun Color.compositeOver(under: Color): Color {
    val a = alpha
    return Color(
        red = red * a + under.red * (1 - a),
        green = green * a + under.green * (1 - a),
        blue = blue * a + under.blue * (1 - a),
        alpha = 1f,
    )
}

/** Blends [over] over [this] at [amount]. */
private fun Color.compositeOver(over: Color, amount: Float): Color =
    over.copy(alpha = amount.coerceIn(0f, 1f)).compositeOver(this)

@Composable
fun OuluTheme(
    dark: Boolean = true,
    palette: AccentPalette = AccentPalette.GREEN,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (dark) darkScheme(palette) else lightScheme(palette),
        content = content,
    )
}
