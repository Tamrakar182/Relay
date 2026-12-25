package com.tamrakar.relay.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.tamrakar.relay.app.Settings
import com.tamrakar.relay.app.Theme
import com.tamrakar.relay.app.resources.Res
import com.tamrakar.relay.app.resources.google_sans_flex
import org.jetbrains.compose.resources.Font

// Signal orange on warm paper, or on deep plum: a relay baton passed by hand.
private val light = lightColorScheme(
    primary = Color(0xFFB3380A), onPrimary = Color.White, primaryContainer = Color(0xFFFFD9C9), onPrimaryContainer = Color(0xFF3B0D00),
    secondary = Color(0xFF6B4E8E), onSecondary = Color.White, secondaryContainer = Color(0xFFEBDCFF), onSecondaryContainer = Color(0xFF26103F),
    tertiary = Color(0xFF1D6B57), onTertiary = Color.White, tertiaryContainer = Color(0xFFB4F0D9), onTertiaryContainer = Color(0xFF002019),
    background = Color(0xFFFFF8F4), onBackground = Color(0xFF231915), surface = Color(0xFFFFF8F4), onSurface = Color(0xFF231915),
    onSurfaceVariant = Color(0xFF594239), surfaceContainer = Color(0xFFFBEBE3), surfaceContainerHigh = Color(0xFFF5E3DA),
    surfaceContainerLow = Color(0xFFFFF1EA), surfaceContainerHighest = Color(0xFFEFDDD4), outlineVariant = Color(0xFFE0C5BA),
)
private val dark = darkColorScheme(
    primary = Color(0xFFFFB598), onPrimary = Color(0xFF5E1800), primaryContainer = Color(0xFF8A2A05), onPrimaryContainer = Color(0xFFFFDBCE),
    secondary = Color(0xFFD7BAFA), onSecondary = Color(0xFF3B255A), secondaryContainer = Color(0xFF523B73), onSecondaryContainer = Color(0xFFEBDCFF),
    tertiary = Color(0xFF8FD8BE), onTertiary = Color(0xFF00382B), tertiaryContainer = Color(0xFF005140), onTertiaryContainer = Color(0xFFB4F0D9),
    background = Color(0xFF1B1218), onBackground = Color(0xFFF1DFE6), surface = Color(0xFF1B1218), onSurface = Color(0xFFF1DFE6),
    onSurfaceVariant = Color(0xFFD8C1C9), surfaceContainer = Color(0xFF281D24), surfaceContainerHigh = Color(0xFF33272F),
    surfaceContainerLow = Color(0xFF231920), surfaceContainerHighest = Color(0xFF3E323A), outlineVariant = Color(0xFF53424A),
)

@OptIn(ExperimentalTextApi::class)
@Composable
private fun type(round: Boolean): Typography {
    val f = FontFamily(
        listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold, FontWeight.ExtraBold).map {
            Font(Res.font.google_sans_flex, it, variationSettings = FontVariation.Settings(FontVariation.weight(it.weight), FontVariation.Setting("ROND", if (round) 100f else 0f)))
        },
    )
    return Typography(fontFamily = f).run { copy(
        displaySmall = displaySmall.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-1).sp),
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.Bold),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.Bold),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold),
    ) }
}

/** [system] gives the system's own colors, where it has them. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RelayTheme(settings: Settings, system: (@Composable (dark: Boolean) -> ColorScheme)? = null, content: @Composable () -> Unit) {
    val isDark = when (settings.theme) {
        Theme.System -> isSystemInDarkTheme()
        Theme.Light -> false
        Theme.Dark, Theme.Black -> true
    }
    val colors = if (settings.systemColors && system != null) system(isDark)
    else remember(settings.hue, settings.vivid, isDark) { settings.hue?.let { palette(it, settings.vivid, isDark) } ?: if (isDark) dark else light }
    MaterialExpressiveTheme(
        colorScheme = if (settings.theme != Theme.Black) colors else colors.copy(
            background = Color.Black, surface = Color.Black, surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF0B0B0B),
        ),
        motionScheme = MotionScheme.expressive(),
        typography = type(settings.roundLetters),
        content = content,
    )
}
