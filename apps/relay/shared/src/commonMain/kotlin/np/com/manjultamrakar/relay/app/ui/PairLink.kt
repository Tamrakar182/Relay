package np.com.manjultamrakar.relay.app.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import np.com.manjultamrakar.relay.app.AppModel

@Composable
fun PairLink(model: AppModel, link: String, close: () -> Unit) {
    val ready by model.ready.collectAsState()
    if (ready) AlertDialog(
        close, { MainButton({ close(); model.accept(link) }) { Text("Pair") } },
        dismissButton = { QuietButton(close) { Text("Cancel") } },
        title = { Text("Add this device to your favorites?") },
        text = { Text("Only continue if you just scanned an invitation from your own device.") },
    )
}
