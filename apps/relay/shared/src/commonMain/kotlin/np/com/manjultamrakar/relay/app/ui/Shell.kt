package np.com.manjultamrakar.relay.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import np.com.manjultamrakar.relay.transfer.FileSource

typealias Scanner = @Composable (modifier: Modifier, found: (String) -> Unit) -> Unit

class Shell(
    val pickFiles: (target: String) -> Unit,
    val scanner: Scanner? = null,
    val pickFolder: ((target: String) -> Unit)? = null,
    val pickPhotos: ((target: String) -> Unit)? = null,
    val pickSaveFolder: (() -> Unit)? = null,
    val titleBar: Dp = 0.dp,
    val systemColors: Boolean = false,
    val back: @Composable (enabled: Boolean, action: () -> Unit) -> Unit = { _, _ -> },
    val dropped: ((DragAndDropEvent) -> (suspend () -> List<FileSource>)?)? = null,
    val background: String = "",
    val shortcut: String? = null,
    val autostart: String? = null,
    val quit: (() -> Unit)? = null,
)
