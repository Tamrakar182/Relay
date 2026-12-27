package np.com.manjultamrakar.relay.app.ui

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import np.com.manjultamrakar.relay.app.resources.Res
import np.com.manjultamrakar.relay.app.resources.google_sans_flex
import org.jetbrains.compose.resources.Font

@OptIn(ExperimentalTextApi::class)
@Composable
private fun flex(weights: List<Int>, round: Float, width: Float = 100f) = FontFamily(
    weights.map { w ->
        Font(
            Res.font.google_sans_flex, FontWeight(w),
            variationSettings = FontVariation.Settings(FontVariation.weight(w), FontVariation.width(width), FontVariation.Setting("ROND", round)),
        )
    },
)

@Composable
internal fun relayTypography(round: Boolean): Typography {
    val full = if (round) 100f else 0f
    val text = flex(listOf(400, 500, 700), 0f)
    val strong = flex(listOf(650, 700, 750, 800), full)
    val wide = flex(listOf(800, 850), full, width = 125f)
    val narrow = flex(listOf(600), full / 2, width = 82f)
    val b = Typography()
    fun TextStyle.of(family: FontFamily, weight: Int) = copy(fontFamily = family, fontWeight = FontWeight(weight))
    return Typography(
        displayLarge = b.displayLarge.of(wide, 850).copy(letterSpacing = (-.03).em),
        displayMedium = b.displayMedium.of(wide, 850).copy(letterSpacing = (-.03).em),
        displaySmall = b.displaySmall.of(wide, 800).copy(letterSpacing = (-.02).em),
        headlineLarge = b.headlineLarge.of(strong, 800),
        headlineMedium = b.headlineMedium.of(strong, 750),
        headlineSmall = b.headlineSmall.of(strong, 750),
        titleLarge = b.titleLarge.of(strong, 700),
        titleMedium = b.titleMedium.of(strong, 700),
        titleSmall = b.titleSmall.of(strong, 700),
        bodyLarge = b.bodyLarge.of(text, 400),
        bodyMedium = b.bodyMedium.of(text, 400),
        bodySmall = b.bodySmall.of(text, 400),
        labelLarge = b.labelLarge.of(strong, 650),
        labelMedium = b.labelMedium.of(narrow, 600),
        labelSmall = b.labelSmall.of(narrow, 600),
    )
}
