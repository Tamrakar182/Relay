package np.com.manjultamrakar.relay.app

import np.com.manjultamrakar.relay.Device
import np.com.manjultamrakar.relay.NearbyDevice
import np.com.manjultamrakar.relay.Platform
import np.com.manjultamrakar.relay.transfer.FileSource

sealed interface Recipient {
    val key: String
    val name: String
    val phone: Boolean
    val keys: Set<String> get() = setOf(key)

    class Favorite(val device: Device) : Recipient {
        override val key get() = device.id.value
        override val name get() = device.name
        override val phone get() = device.platform.isPhone
    }

    class Nearby(val relay: NearbyDevice?, val localSend: LocalSendDevice?) : Recipient {
        override val key get() = relay?.id?.value ?: localSend!!.key
        override val keys get() = setOfNotNull(relay?.id?.value, localSend?.key)
        override val name get() = relay?.name ?: localSend!!.name
        override val phone get() = relay?.platform?.isPhone ?: localSend!!.phone
    }

    class QuickShare(val device: QuickShareDevice) : Recipient {
        override val key get() = device.key
        override val name get() = device.name
        override val phone get() = device.phone
    }
}

internal val Platform.isPhone get() = this == Platform.Android || this == Platform.Ios

sealed interface Selection {
    class Files(val files: List<FileSource>) : Selection
    class Text(val text: String) : Selection
}

internal class BytesSource(override val path: String, override val mimeType: String?, private val bytes: ByteArray) : FileSource {
    override val size get() = bytes.size.toLong()
    override val modifiedMillis get() = 0L

    override suspend fun open(offset: Long) = object : FileSource.Reader {
        private var at = offset.toInt()

        override suspend fun read(into: ByteArray, offset: Int, length: Int): Int {
            if (at == bytes.size) return -1
            val n = minOf(length, bytes.size - at)
            bytes.copyInto(into, offset, at, at + n)
            at += n
            return n
        }

        override fun close() = Unit
    }
}
