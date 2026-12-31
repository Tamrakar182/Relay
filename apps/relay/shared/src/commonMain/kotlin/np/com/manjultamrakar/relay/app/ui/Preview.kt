package np.com.manjultamrakar.relay.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import np.com.manjultamrakar.relay.app.AppModel
import np.com.manjultamrakar.relay.transfer.FileSource

private class Preview(val image: ImageBitmap?, val loading: Boolean)

@Composable
private fun previewOf(model: AppModel, file: FileSource, side: Int): Preview {
    val found by produceState(Preview(null, hasPreview(file.path)), model, file, side) {
        value = Preview(if (hasPreview(file.path)) model.preview(file, side) else null, false)
    }
    return found
}

@Composable
internal fun LargePreview(model: AppModel, file: FileSource, modifier: Modifier) {
    val preview = previewOf(model, file, 1000)
    if (preview.image == null && !preview.loading) return
    Box(modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainer), Alignment.Center) {
        preview.image?.let {
            Image(it, "Preview of ${file.path}", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            if (iconFor(file.path) == Icon.Video) PlayMark(44.dp)
        }
    }
}

@Composable
internal fun SmallPreview(model: AppModel, file: FileSource) {
    val preview = previewOf(model, file, 200)
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainer), Alignment.Center) {
        val image = preview.image
        if (image == null) Icon(iconFor(file.path).vector, null, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurfaceVariant)
        else {
            Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            if (iconFor(file.path) == Icon.Video) PlayMark(24.dp)
        }
    }
}

@Composable
private fun PlayMark(side: Dp) = Box(Modifier.size(side).background(Color.Black.copy(alpha = 0.55f), CircleShape), Alignment.Center) {
    Icon(Icon.Play.vector, null, Modifier.padding(start = side / 16).size(side / 2), Color.White)
}
