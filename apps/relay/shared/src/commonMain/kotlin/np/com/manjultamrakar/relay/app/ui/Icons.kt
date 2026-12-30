package np.com.manjultamrakar.relay.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

enum class Icon(private val path: String) {
    Devices("M4 5h12a1 1 0 0 1 1 1v3M3 16h9M4 16V6M15 11h5a1 1 0 0 1 1 1v7a1 1 0 0 1-1 1h-5a1 1 0 0 1-1-1v-7a1 1 0 0 1 1-1"),
    Receive("M12 3v11M7.5 9.5L12 14l4.5-4.5M4 15v4a1 1 0 0 0 1 1h14a1 1 0 0 0 1-1v-4"),
    Send("M21 3L10 14M21 3l-7 18-4-7-7-4z"),
    File("M14 3H7a1 1 0 0 0-1 1v16a1 1 0 0 0 1 1h10a1 1 0 0 0 1-1V7zM14 3v4h4"),
    Folder("M3 7a1 1 0 0 1 1-1h5l2 2h9a1 1 0 0 1 1 1v9a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1z"),
    Photo("M4 5h16a1 1 0 0 1 1 1v12a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1M3 16l5-5 5 5M12 15l3-3 6 6M15.5 8.5v.01"),
    Text("M5 7V5h14v2M12 5v14M9 19h6"),
    Star("M12 3.5l2.6 5.4 5.9.8-4.3 4.1 1 5.9-5.2-2.8-5.2 2.8 1-5.9L3.5 9.7l5.9-.8z"),
    Clipboard("M9 4h6v3H9zM9 5H6a1 1 0 0 0-1 1v14a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1V6a1 1 0 0 0-1-1h-3M9 12h6M9 16h4"),
    Shelf("M3 10h18M3 19h18M6 10V5h5v5M14 10V7h4v3M8 19v-5h8v5"),
    Settings("M4 7h9M19 7h1M4 17h1M11 17h9M16 4.5a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5M8 14.5a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5"),
    Phone("M8 3h8a1 1 0 0 1 1 1v16a1 1 0 0 1-1 1H8a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1M11 18h2"),
    Laptop("M5 5h14v10H5zM2 19h20"),
    Add("M12 5v14M5 12h14"),
    More("M12 5.5v.01M12 12v.01M12 18.5v.01"),
    Pin("M9 4h6l-1 6 3 3H7l3-3zM12 13v7"),
    Back("M20 12H5M11 6l-6 6 6 6"),
    Forward("M9 6l6 6-6 6"),
    Check("M5 12.5l4.5 4.5L19 7.5"),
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

@Composable
internal fun Badge(icon: Icon, active: Boolean, size: Dp = 64.dp) {
    val c = MaterialTheme.colorScheme
    Box(Modifier.size(size).background(if (active) c.primary else c.surfaceContainerHighest, cookieShape(active)), contentAlignment = Alignment.Center) {
        Icon(icon.vector, null, Modifier.size(size * 0.45f), tint = if (active) c.onPrimary else c.onSurfaceVariant)
    }
}
