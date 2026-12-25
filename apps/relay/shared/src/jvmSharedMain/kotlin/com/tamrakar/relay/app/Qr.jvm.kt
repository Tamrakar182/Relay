package com.tamrakar.relay.app

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder

actual fun qr(text: String): List<BooleanArray> {
    val m = Encoder.encode(text, ErrorCorrectionLevel.L, mapOf(EncodeHintType.CHARACTER_SET to "UTF-8")).matrix
    return List(m.height) { y -> BooleanArray(m.width) { x -> m[x, y].toInt() == 1 } }
}

/**
 * Finds a QR code in a camera picture and returns its text. [luma] holds one
 * brightness byte per pixel, in rows of [stride] bytes.
 */
fun readQr(luma: ByteArray, stride: Int, width: Int, height: Int): String? = try {
    val picture = PlanarYUVLuminanceSource(luma, stride, height, 0, 0, width, height, false)
    QRCodeReader().decode(BinaryBitmap(HybridBinarizer(picture)), mapOf(DecodeHintType.TRY_HARDER to true)).text
} catch (_: ReaderException) {
    null
}
