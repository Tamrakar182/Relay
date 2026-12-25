package com.tamrakar.relay.app.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * A color with Material's [tone] (0 black to 100 white), which fixes its contrast
 * with other tones whatever the [hue]. As colorful as the screen allows up to
 * [chroma].
 */
internal fun tone(hue: Float, chroma: Float, tone: Int): Color {
    val l = (tone + 16) / 116f // lightness in Oklab of a gray with this tone
    val a = cos(hue / 180 * PI).toFloat()
    val b = sin(hue / 180 * PI).toFloat()
    if (tone >= 100) return Color.White
    if (tone <= 0) return Color.Black
    var c = chroma
    while (true) {
        val rgb = linear(l, a * c, b * c)
        if (c <= 0f || rgb.all { it in -0.0005f..1.0005f }) return Color(encode(rgb[0]), encode(rgb[1]), encode(rgb[2]))
        c = (c - 0.004f).coerceAtLeast(0f)
    }
}

/** Oklab to linear sRGB. */
private fun linear(l: Float, a: Float, b: Float): FloatArray {
    fun cube(v: Float) = v * v * v
    val x = cube(l + 0.3963378f * a + 0.2158038f * b)
    val y = cube(l - 0.1055613f * a - 0.0638542f * b)
    val z = cube(l - 0.0894842f * a - 1.2914855f * b)
    return floatArrayOf(
        4.0767417f * x - 3.3077116f * y + 0.2309699f * z,
        -1.2684380f * x + 2.6097574f * y - 0.3413194f * z,
        -0.0041961f * x - 0.7034186f * y + 1.7076147f * z,
    )
}

private fun encode(v: Float): Float {
    val c = v.coerceIn(0f, 1f)
    return if (c <= 0.0031308f) 12.92f * c else 1.055f * c.pow(1 / 2.4f) - 0.055f
}

/** Colors built around one [hue] in degrees. */
internal fun palette(hue: Int, vivid: Boolean, dark: Boolean): ColorScheme {
    val h = hue.toFloat()
    val strong = if (vivid) 0.21f else 0.11f
    val tint = if (vivid) 0.022f else 0.012f
    fun p(t: Int) = tone(h, strong, t)
    fun s(t: Int) = tone(h + 35, strong * 0.45f, t)
    fun x(t: Int) = tone(h + 120, strong * 0.6f, t)
    fun n(t: Int) = tone(h, tint, t)
    fun v(t: Int) = tone(h, tint * 1.6f, t)
    return if (dark) darkColorScheme(
        primary = p(80), onPrimary = p(20), primaryContainer = p(30), onPrimaryContainer = p(90), inversePrimary = p(40),
        secondary = s(80), onSecondary = s(20), secondaryContainer = s(30), onSecondaryContainer = s(90),
        tertiary = x(80), onTertiary = x(20), tertiaryContainer = x(30), onTertiaryContainer = x(90),
        background = n(6), onBackground = n(90), surface = n(6), onSurface = n(90), surfaceVariant = v(30), onSurfaceVariant = v(80),
        surfaceContainerLowest = n(4), surfaceContainerLow = n(10), surfaceContainer = n(12), surfaceContainerHigh = n(17), surfaceContainerHighest = n(22),
        inverseSurface = n(90), inverseOnSurface = n(20), outline = v(60), outlineVariant = v(30), surfaceTint = p(80),
    ) else lightColorScheme(
        primary = p(40), onPrimary = p(100), primaryContainer = p(90), onPrimaryContainer = p(10), inversePrimary = p(80),
        secondary = s(40), onSecondary = s(100), secondaryContainer = s(90), onSecondaryContainer = s(10),
        tertiary = x(40), onTertiary = x(100), tertiaryContainer = x(90), onTertiaryContainer = x(10),
        background = n(98), onBackground = n(10), surface = n(98), onSurface = n(10), surfaceVariant = v(90), onSurfaceVariant = v(30),
        surfaceContainerLowest = n(100), surfaceContainerLow = n(96), surfaceContainer = n(94), surfaceContainerHigh = n(92), surfaceContainerHighest = n(90),
        inverseSurface = n(20), inverseOnSurface = n(95), outline = v(50), outlineVariant = v(80), surfaceTint = p(40),
    )
}
