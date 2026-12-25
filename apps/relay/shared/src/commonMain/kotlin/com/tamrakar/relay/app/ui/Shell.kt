package com.tamrakar.relay.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tamrakar.relay.DeviceId
import com.tamrakar.relay.transfer.FileSource

/** Shows the camera and reports the text of QR codes it sees. */
typealias Scanner = @Composable (modifier: Modifier, found: (String) -> Unit) -> Unit

/** What the window around the app provides. */
class Shell(
    /** Lets the person choose files, then sends them to a device, or puts them on the shelf if it's null. */
    val pickFiles: (DeviceId?) -> Unit,
    val scanner: Scanner? = null,
    /** Lets the person choose a folder, then sends it to a device. */
    val pickFolder: ((DeviceId) -> Unit)? = null,
    /** Height of window buttons drawn over the top left. */
    val titleBar: Dp = 0.dp,
    /** True if the system offers its own colors. */
    val systemColors: Boolean = false,
    /** Handles the system's back gesture while enabled. */
    val back: @Composable (enabled: Boolean, action: () -> Unit) -> Unit = { _, _ -> },
    /** Files in something dropped on the window, or null if it has none. */
    val dropped: ((DragAndDropEvent) -> (suspend () -> List<FileSource>)?)? = null,
    /** What running in the background means here. */
    val background: String = "",
    /** The global shortcut for sending the clipboard, or null if there is none. */
    val shortcut: String? = null,
    /** What starting by itself means here, or null if it can't. */
    val autostart: String? = null,
)
