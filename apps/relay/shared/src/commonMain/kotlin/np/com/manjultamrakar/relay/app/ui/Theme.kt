package np.com.manjultamrakar.relay.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamicColorScheme
import com.materialkolor.dynamiccolor.ColorSpec
import np.com.manjultamrakar.relay.app.Settings
import np.com.manjultamrakar.relay.app.Theme

internal class Seed(val color: Color, val style: PaletteStyle) {
    fun scheme(dark: Boolean, black: Boolean): ColorScheme =
        dynamicColorScheme(color, isDark = dark, isAmoled = black, style = style, specVersion = ColorSpec.SpecVersion.SPEC_2025)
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

private fun ColorScheme.onBlack() =
    copy(background = Color.Black, surface = Color.Black, surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF0B0B0B))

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
