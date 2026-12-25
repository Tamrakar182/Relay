package com.tamrakar.relay.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.toPath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph

/** Line icons on a 24-unit grid. */
enum class Icon(private val path: String) {
    Devices("M4 5h12a1 1 0 0 1 1 1v3M3 16h9M4 16V6M15 11h5a1 1 0 0 1 1 1v7a1 1 0 0 1-1 1h-5a1 1 0 0 1-1-1v-7a1 1 0 0 1 1-1"),
    Transfers("M7 20V5M3 9l4-4 4 4M17 4v15M13 15l4 4 4-4"),
    Clipboard("M9 4h6v3H9zM9 5H6a1 1 0 0 0-1 1v14a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1V6a1 1 0 0 0-1-1h-3M9 12h6M9 16h4"),
    Shelf("M3 10h18M3 19h18M6 10V5h5v5M14 10V7h4v3M8 19v-5h8v5"),
    Settings("M4 7h9M19 7h1M4 17h1M11 17h9M16 4.5a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5M8 14.5a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5"),
    Phone("M8 3h8a1 1 0 0 1 1 1v16a1 1 0 0 1-1 1H8a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1M11 18h2"),
    Laptop("M5 5h14v10H5zM2 19h20"),
    Add("M12 5v14M5 12h14"),
    More("M12 5.5v.01M12 12v.01M12 18.5v.01"),
    Pin("M9 4h6l-1 6 3 3H7l3-3zM12 13v7"),
    Back("M20 12H5M11 6l-6 6 6 6"),
    Close("M6 6l12 12M18 6L6 18"),
    ;

    val vector: ImageVector by lazy {
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(
            addPathNodes(path), stroke = SolidColor(androidx.compose.ui.graphics.Color.Black),
            strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
        ).build()
    }
}

@Composable
internal fun Glyph(icon: Icon, label: String? = null, modifier: Modifier = Modifier) = Icon(icon.vector, label, modifier)

/** An icon whose outline blooms when [active]. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Badge(icon: Icon, active: Boolean, size: Dp = 64.dp) {
    val bloom by animateFloatAsState(if (active) 1f else 0f, MaterialTheme.motionScheme.slowSpatialSpec())
    val morph = remember { Morph(MaterialShapes.Circle, MaterialShapes.Cookie9Sided) }
    val shape = GenericShape { s, _ ->
        addPath(morph.toPath(bloom.coerceIn(0f, 1f)).apply { transform(Matrix().apply { scale(s.width, s.height) }) })
    }
    val c = MaterialTheme.colorScheme
    Box(Modifier.size(size).background(if (active) c.primary else c.surfaceContainerHighest, shape), contentAlignment = Alignment.Center) {
        Icon(icon.vector, null, Modifier.size(size * 0.45f), tint = if (active) c.onPrimary else c.onSurfaceVariant)
    }
}
