package np.com.manjultamrakar.relay.app.net

internal expect fun composed(text: String): String

internal expect fun decomposed(text: String): String

internal expect fun mimeTypeOf(path: String): String?

private const val UNRESERVED = "-._~"

internal fun percentEncoded(text: String): String = buildString {
    for (b in text.encodeToByteArray()) {
        val c = (b.toInt() and 0xff).toChar()
        if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in UNRESERVED) append(c) else append('%').append(b.toHexString(HexFormat.UpperCase))
    }
}

internal fun percentDecoded(text: String): String {
    val bytes = text.encodeToByteArray()
    val out = ByteArray(bytes.size)
    var size = 0
    var i = 0
    while (i < bytes.size) {
        out[size++] = when (val b = bytes[i++]) {
            '+'.code.toByte() -> ' '.code.toByte()
            '%'.code.toByte() -> {
                require(i + 2 <= bytes.size) { "escape" }
                bytes.decodeToString(i, i + 2).also { i += 2 }.hexToByte()
            }
            else -> b
        }
    }
    return out.decodeToString(0, size)
}
