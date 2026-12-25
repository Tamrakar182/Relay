package com.tamrakar.relay.app.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import com.tamrakar.relay.transfer.FileSource

/** Takes dropped files, with an outline while some are held over it. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun Modifier.takesFiles(shell: Shell, shape: Shape, color: Color, drop: (suspend () -> List<FileSource>) -> Unit): Modifier {
    val read = shell.dropped ?: return this
    var over by remember { mutableStateOf(false) }
    val act by rememberUpdatedState(drop)
    val target = remember(read) {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) { over = true }
            override fun onExited(event: DragAndDropEvent) { over = false }
            override fun onEnded(event: DragAndDropEvent) { over = false }
            override fun onDrop(event: DragAndDropEvent): Boolean {
                over = false
                act(read(event) ?: return false)
                return true
            }
        }
    }
    return dragAndDropTarget({ true }, target).then(if (over) Modifier.border(4.dp, color, shape) else Modifier)
}
