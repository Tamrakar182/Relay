package np.com.manjultamrakar.relay.app

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.suspendCancellableCoroutine
import np.com.manjultamrakar.relay.transfer.FileSource
import np.com.manjultamrakar.relay.transfer.asSources
import org.jetbrains.skia.Image
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSData
import platform.Foundation.NSURL
import platform.QuickLook.QLPreviewController
import platform.QuickLook.QLPreviewControllerDataSourceProtocol
import platform.QuickLook.QLPreviewItemProtocol
import platform.QuickLookThumbnailing.QLThumbnailGenerationRequest
import platform.QuickLookThumbnailing.QLThumbnailGenerationRequestRepresentationTypeThumbnail
import platform.QuickLookThumbnailing.QLThumbnailGenerator
import platform.UIKit.UIImage
import platform.UIKit.UIImagePNGRepresentation
import platform.darwin.NSInteger
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.posix.memcpy
import kotlin.coroutines.resume

internal class OnDisk(val url: NSURL, source: FileSource) : FileSource by source

internal fun NSURL.asLocalSources(): List<FileSource> {
    val above = URLByDeletingLastPathComponent!!
    val sources = asSources()
    return sources.map { OnDisk(if (sources.size == 1 && it.path == lastPathComponent) this else above.URLByAppendingPathComponent(it.path)!!, it) }
}

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toBytes() = ByteArray(length.toInt()).also { bytes -> if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), this.bytes, length) } }

@OptIn(ExperimentalForeignApi::class)
internal suspend fun thumbnail(url: NSURL, side: Int): ImageBitmap? {
    val request = QLThumbnailGenerationRequest(url, CGSizeMake(side.toDouble(), side.toDouble()), 1.0, QLThumbnailGenerationRequestRepresentationTypeThumbnail)
    val png = suspendCancellableCoroutine<NSData?> { waiting ->
        QLThumbnailGenerator.sharedGenerator.generateBestRepresentationForRequest(request) { made, _ -> waiting.resume((made?.UIImage as UIImage?)?.let(::UIImagePNGRepresentation)) }
        waiting.invokeOnCancellation { QLThumbnailGenerator.sharedGenerator.cancelRequest(request) }
    } ?: return null
    val image = Image.makeFromEncoded(png.toBytes())
    return try {
        image.toComposeImageBitmap()
    } finally {
        image.close()
    }
}

internal object QuickLook {
    private class Item(private val url: NSURL) : NSObject(), QLPreviewItemProtocol {
        override fun previewItemURL(): NSURL = url
    }

    private class One(url: NSURL) : NSObject(), QLPreviewControllerDataSourceProtocol {
        private val item = Item(url)
        override fun numberOfPreviewItemsInPreviewController(controller: QLPreviewController): NSInteger = 1
        override fun previewController(controller: QLPreviewController, previewItemAtIndex: NSInteger): QLPreviewItemProtocol = item
    }

    private var shown: One? = null

    fun show(url: NSURL) = dispatch_async(dispatch_get_main_queue()) {
        val source = One(url)
        shown = source
        present(QLPreviewController().apply { dataSource = source })
    }
}
