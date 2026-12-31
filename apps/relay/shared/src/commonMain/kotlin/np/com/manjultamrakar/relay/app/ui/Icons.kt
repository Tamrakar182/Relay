package np.com.manjultamrakar.relay.app.ui

import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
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
    Settings("M4 7h9M19 7h1M4 17h1M11 17h9M16 4.5a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5M8 14.5a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5"),
    Phone("M8 3h8a1 1 0 0 1 1 1v16a1 1 0 0 1-1 1H8a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1M11 18h2"),
    Laptop("M5 5h14v10H5zM2 19h20"),
    Add("M12 5v14M5 12h14"),
    More("M12 5a.5 .5 0 1 0 0 1 .5 .5 0 0 0 0-1M12 11.500a.5 .5 0 1 0 0 1 .5 .5 0 0 0 0-1M12 18a.5 .5 0 1 0 0 1 .5 .5 0 0 0 0-1"),
    Pin("M9 4h6l-1 6 3 3H7l3-3zM12 13v7"),
    Back("M20 12H5M11 6l-6 6 6 6"),
    Forward("M9 6l6 6-6 6"),
    Check("M5 12.5l4.5 4.5L19 7.5"),
    Close("M6 6l12 12M18 6L6 18"),
    Edit("M4 20l1-4.5L16.5 4a1.8 1.8 0 0 1 2.6 0l.9.9a1.8 1.8 0 0 1 0 2.6L8.500 19zM14 6.500l3.500 3.500"),
    Pause("M8.500 5v14M15.500 5v14"),
    Play("M7 4.500l12 7.500-12 7.500z"),
    Video("M4 6h10a1 1 0 0 1 1 1v10a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V7a1 1 0 0 1 1-1M15 10.500l6-3.500v10l-6-3.500"),
    Music("M9 18V5l11-2v13M6.500 15.500a2.500 2.500 0 1 0 0 5 2.500 2.500 0 0 0 0-5M17.500 13.500a2.500 2.500 0 1 0 0 5 2.500 2.500 0 0 0 0-5"),
    Search("M10.500 4a6.500 6.500 0 1 0 0 13 6.500 6.500 0 0 0 0-13M15.500 15.500L20 20"),
    History("M4.500 4.500v4.500h4.500M4.900 9a8 8 0 1 1-.7 4.500M12 8v4.500l3 2"),
    Trash("M5 7h14M10 4h4M7 7l1 13h8l1-13M10.500 11v5M13.500 11v5"),
    Info("M12 3.500a8.500 8.500 0 1 0 0 17 8.500 8.500 0 0 0 0-17M12 11v5M12 8v.01"),
    Link("M10 14a4 4 0 0 0 5.700 0l3-3a4 4 0 0 0-5.700-5.700l-1 1M14 10a4 4 0 0 0-5.700 0l-3 3a4 4 0 0 0 5.700 5.700l1-1"),
    Palette("M12 3.500a8.500 8.500 0 1 0 0 17c1.500 0 2-1 1.500-2.200-.6-1.500 .3-2.800 2-2.800h2a3 3 0 0 0 3-3c0-5-3.800-9-8.500-9M8 11v.01M11 7.500v.01M15.500 8.500v.01"),
    Nearby("M12 11.500v.01M8.500 15a5 5 0 0 1 0-7M15.500 8a5 5 0 0 1 0 7M5.700 17.800a9 9 0 0 1 0-12.600M18.300 5.200a9 9 0 0 1 0 12.600"),
    Globe("M12 3.500a8.500 8.500 0 1 0 0 17 8.500 8.500 0 0 0 0-17M3.500 12h17M12 3.500c5 5 5 12 0 17M12 3.500c-5 5-5 12 0 17"),
    Moon("M19.500 14.500A8 8 0 1 1 9.500 4.500a6.500 6.500 0 0 0 10 10"),
    Archive("M4 4h16v5H4zM5 9v10a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1V9M10 13h4"),
    ;

    val vector: ImageVector by lazy { draw(0f) }
    val filled: ImageVector by lazy { draw(0.35f) }

    private fun draw(inside: Float): ImageVector {
        val ink = SolidColor(androidx.compose.ui.graphics.Color.Black)
        return ImageVector.Builder("$name$inside", 24.dp, 24.dp, 24f, 24f).addPath(
            addPathNodes(path), fill = ink, fillAlpha = inside, stroke = ink,
            strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
        ).build()
    }
}

@Composable
internal fun Glyph(icon: Icon, label: String? = null, modifier: Modifier = Modifier) = Icon(icon.vector, label, modifier)

private val kinds = mapOf(
    Icon.Photo to setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "avif", "svg", "bmp", "tiff"),
    Icon.Video to setOf("mp4", "mov", "mkv", "webm", "avi", "m4v", "3gp"),
    Icon.Music to setOf("mp3", "m4a", "wav", "flac", "aac", "ogg", "opus"),
    Icon.Archive to setOf("zip", "rar", "7z", "tar", "gz", "xz", "bz2"),
    Icon.Text to setOf("txt", "md", "rtf"),
)

internal fun hasPreview(path: String) = iconFor(path).let { it == Icon.Photo || it == Icon.Video }

internal fun iconFor(path: String): Icon {
    val type = path.substringAfterLast('.', "").lowercase()
    return kinds.entries.firstOrNull { type in it.value }?.key ?: Icon.File
}
