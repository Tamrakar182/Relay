package np.com.manjultamrakar.relay.app

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import platform.CoreImage.CIContext
import platform.CoreImage.CIFilter
import platform.CoreImage.filterWithName
import platform.CoreImage.kCIFormatR8
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding
import platform.Foundation.setValue

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
actual fun qr(text: String): List<BooleanArray> {
    val filter = CIFilter.filterWithName("CIQRCodeGenerator")!!
    filter.setValue(NSString.create(string = text).dataUsingEncoding(NSUTF8StringEncoding), "inputMessage")
    filter.setValue("L", "inputCorrectionLevel")
    val image = filter.outputImage!!
    val size = image.extent.useContents { this.size.width.toInt() }
    val pixels = ByteArray(size * size)
    pixels.usePinned { CIContext().render(image, it.addressOf(0), size.convert(), image.extent, kCIFormatR8, null) }
    val rows = List(size) { y -> BooleanArray(size) { x -> pixels[y * size + x] >= 0 } }
    val dark = rows.indices.filter { y -> rows[y].any { it } }
    return rows.subList(dark.first(), dark.last() + 1).map { it.copyOfRange(dark.first(), dark.last() + 1) }
}
