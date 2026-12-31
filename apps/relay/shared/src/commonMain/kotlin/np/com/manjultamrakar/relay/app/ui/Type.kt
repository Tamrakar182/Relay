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
private fun flex(weights: List<Int>, round: Float) = FontFamily(
    weights.map { w ->
        Font(
            Res.font.google_sans_flex, FontWeight(w),
            variationSettings = FontVariation.Settings(FontVariation.weight(w), FontVariation.Setting("ROND", round)),
        )
    },
)

@Composable
internal fun relayTypography(round: Boolean): Typography {
    val text = flex(listOf(400, 500, 600), 0f)
    val strong = flex(listOf(500, 600, 700), if (round) 100f else 0f)
    val b = Typography()
    fun TextStyle.of(family: FontFamily, weight: Int) = copy(fontFamily = family, fontWeight = FontWeight(weight), letterSpacing = 0.em)
    return Typography(
        displayLarge = b.displayLarge.of(strong, 600).copy(letterSpacing = (-.02).em),
        displayMedium = b.displayMedium.of(strong, 600).copy(letterSpacing = (-.02).em),
        displaySmall = b.displaySmall.of(strong, 600).copy(letterSpacing = (-.02).em),
        headlineLarge = b.headlineLarge.of(strong, 600).copy(letterSpacing = (-.015).em),
        headlineMedium = b.headlineMedium.of(strong, 700).copy(letterSpacing = (-.015).em),
        headlineSmall = b.headlineSmall.of(strong, 600).copy(letterSpacing = (-.01).em),
        titleLarge = b.titleLarge.of(strong, 600),
        titleMedium = b.titleMedium.of(strong, 500),
        titleSmall = b.titleSmall.of(strong, 600),
        bodyLarge = b.bodyLarge.of(text, 400),
        bodyMedium = b.bodyMedium.of(text, 400),
        bodySmall = b.bodySmall.of(text, 400),
        labelLarge = b.labelLarge.of(strong, 500),
        labelMedium = b.labelMedium.of(text, 500),
        labelSmall = b.labelSmall.of(text, 500),
    )
}
