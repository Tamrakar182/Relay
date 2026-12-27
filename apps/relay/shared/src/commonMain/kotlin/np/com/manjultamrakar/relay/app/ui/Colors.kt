package np.com.manjultamrakar.relay.app.ui

import androidx.compose.ui.graphics.Color
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

internal fun tone(hue: Float, chroma: Float, tone: Int): Color {
    val l = (tone + 16) / 116f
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
