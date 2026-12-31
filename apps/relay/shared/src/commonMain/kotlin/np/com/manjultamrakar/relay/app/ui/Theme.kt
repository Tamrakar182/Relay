package np.com.manjultamrakar.relay.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.ui.graphics.lerp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamicColorScheme
import com.materialkolor.dynamiccolor.ColorSpec
import np.com.manjultamrakar.relay.app.Settings
import np.com.manjultamrakar.relay.app.Theme

internal class Seed(val color: Color, val style: PaletteStyle) {
    fun scheme(dark: Boolean, black: Boolean): ColorScheme {
        val strong = palette(dark, style)
        val soft = palette(dark, if (style == PaletteStyle.Monochrome) style else PaletteStyle.TonalSpot)
        val calm = strong.withNeutralSurfaces(dark)
        val container = if (dark) lerp(calm.surfaceBright, soft.primary, 0.28f) else lerp(calm.surfaceBright, soft.primary, 0.2f)
        return calm.copy(primaryContainer = container, onPrimaryContainer = calm.onSurface).let { if (black) it.onBlack() else it }
    }

    private fun palette(dark: Boolean, style: PaletteStyle) = dynamicColorScheme(color, isDark = dark, style = style, specVersion = ColorSpec.SpecVersion.SPEC_2025)
}

internal class NamedSeed(val id: String, val label: String, val seed: Seed)

internal val namedSeeds = listOf(
    NamedSeed("tangerine", "Tangerine", Seed(Color(0xFFFF5C35), PaletteStyle.Vibrant)),
    NamedSeed("lime", "Electric Lime", Seed(Color(0xFFC6E900), PaletteStyle.Vibrant)),
    NamedSeed("blueberry", "Blueberry", Seed(Color(0xFF635BFF), PaletteStyle.Vibrant)),
    NamedSeed("bubblegum", "Bubblegum", Seed(Color(0xFFFF5C9D), PaletteStyle.Vibrant)),
    NamedSeed("matcha", "Matcha", Seed(Color(0xFF7DAD68), PaletteStyle.TonalSpot)),
    NamedSeed("butter", "Butter", Seed(Color(0xFFFFCA42), PaletteStyle.Vibrant)),
    NamedSeed("mono", "Monochrome", Seed(Color(0xFF777777), PaletteStyle.Monochrome)),
)

internal fun customSeed(hue: Int, vivid: Boolean) =
    Seed(tone(hue.toFloat(), 0.2f, 60), if (vivid) PaletteStyle.Vibrant else PaletteStyle.TonalSpot)

internal fun Settings.seed(): Seed =
    hue?.let { customSeed(it, vivid) } ?: (namedSeeds.firstOrNull { it.id == color } ?: namedSeeds.first()).seed

@Composable
internal fun isDark(theme: Theme): Boolean = when (theme) {
    Theme.System -> isSystemInDarkTheme()
    Theme.Light -> false
    Theme.Dark, Theme.Black -> true
}

private fun neutral(tone: Int) = tone(255f, 0.002f, tone)

private fun ColorScheme.withNeutralSurfaces(dark: Boolean): ColorScheme {
    fun pick(light: Int, night: Int) = neutral(if (dark) night else light)
    return copy(
        secondary = pick(25, 88), onSecondary = pick(100, 12), secondaryContainer = pick(87, 27), onSecondaryContainer = pick(12, 93),
        background = pick(99, 7), onBackground = pick(10, 93), surface = pick(99, 7), onSurface = pick(10, 93),
        surfaceVariant = pick(91, 24), onSurfaceVariant = pick(38, 72), surfaceTint = pick(38, 72),
        surfaceDim = pick(88, 5), surfaceBright = pick(100, 14), surfaceContainerLowest = pick(100, 4), surfaceContainerLow = pick(97, 10),
        surfaceContainer = pick(94, 6), surfaceContainerHigh = pick(97, 19), surfaceContainerHighest = pick(90, 25),
        outline = pick(52, 58), outlineVariant = pick(87, 25), inverseSurface = pick(18, 92), inverseOnSurface = pick(96, 12),
    )
}

private fun ColorScheme.onBlack() =
    copy(background = Color.Black, surface = Color.Black, surfaceContainerLowest = Color.Black, surfaceContainerLow = neutral(4), surfaceContainer = Color.Black, surfaceContainerHigh = neutral(15), surfaceBright = neutral(10))

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RelayTheme(settings: Settings, system: (@Composable (dark: Boolean) -> ColorScheme)? = null, content: @Composable () -> Unit) {
    val dark = isDark(settings.theme)
    val black = settings.theme == Theme.Black
    val colors = if (settings.systemColors && system != null) system(dark).let { if (black) it.onBlack() else it }
    else remember(settings.color, settings.hue, settings.vivid, dark, black) { settings.seed().scheme(dark, black) }
    MaterialExpressiveTheme(
        colorScheme = colors,
        motionScheme = MotionScheme.expressive(),
        typography = relayTypography(settings.roundLetters),
        content = content,
    )
}
