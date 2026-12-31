package np.com.manjultamrakar.relay.app

import np.com.manjultamrakar.relay.transfer.FileSource

suspend fun FileSource.bytes(limit: Int): ByteArray? {
    if (size > limit) return null
    val all = ByteArray(size.toInt())
    open(0).use { reader ->
        var at = 0
        while (at < all.size) {
            val n = reader.read(all, at, all.size - at)
            if (n < 0) return null
            at += n
        }
    }
    return all
}
