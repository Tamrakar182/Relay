@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package np.com.manjultamrakar.relay.clipboard

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withContext
import platform.Foundation.NSData
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding
import platform.UIKit.UIPasteboard
import platform.UIKit.UIPasteboardOptionLocalOnly
import platform.posix.memcpy

/** Never reports [changes], because iOS doesn't say which copies are secret. */
public class IosClipboard(private val pasteboard: UIPasteboard = UIPasteboard.generalPasteboard) : SystemClipboard {
    override val changes: Flow<Unit> = emptyFlow()

    override suspend fun read(): ClipContent? = withContext(Dispatchers.Main) {
        val text = pasteboard.string?.ifEmpty { null }
        if (text != null) return@withContext ClipContent(text, pasteboard.dataForPasteboardType(HTML)?.let { NSString.create(it, NSUTF8StringEncoding)?.toString() })
        for ((type, mime) in IMAGES) {
            val data = pasteboard.dataForPasteboardType(type) ?: continue
            if (data.length.toLong() in 1..Clipboard.MAX_SIZE.toLong()) return@withContext ClipContent(image = data.toBytes(), imageType = mime)
        }
        null
    }

    override suspend fun write(content: ClipContent): Unit = withContext(Dispatchers.Main) {
        val item = buildMap<Any?, Any?> {
            content.text?.let { put(TEXT, it) }
            content.html?.let { put(HTML, NSString.create(string = it).dataUsingEncoding(NSUTF8StringEncoding)) }
            content.image?.let { image -> put(IMAGES.firstOrNull { it.second == content.imageType }?.first ?: "public.image", image.toData()) }
        }
        pasteboard.setItems(listOf(item), mapOf<Any?, Any?>(UIPasteboardOptionLocalOnly to content.sensitive))
    }

    private fun NSData.toBytes() = ByteArray(length.toInt()).also { bytes -> bytes.usePinned { memcpy(it.addressOf(0), this.bytes, length) } }

    private fun ByteArray.toData() = if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.convert()) }

    private companion object {
        const val TEXT = "public.utf8-plain-text"
        const val HTML = "public.html"
        val IMAGES = listOf("public.png" to "image/png", "public.jpeg" to "image/jpeg", "public.heic" to "image/heic", "com.compuserve.gif" to "image/gif")
    }
}
