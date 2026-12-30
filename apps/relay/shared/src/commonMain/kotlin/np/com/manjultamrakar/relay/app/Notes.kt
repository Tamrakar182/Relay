package np.com.manjultamrakar.relay.app

import kotlinx.coroutines.withTimeout
import np.com.manjultamrakar.relay.DeviceId
import np.com.manjultamrakar.relay.Permission
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.transport.RelayStream
import np.com.manjultamrakar.relay.transport.use
import kotlin.time.Duration.Companion.seconds

internal object Notes {
    val SEND = Permission("app.note")
    private const val SERVICE = "relay.app.note"
    const val MAX_BYTES = 64 * 1024

    fun receive(relay: Relay, show: (DeviceId, String) -> Boolean) {
        relay.serve(SERVICE, SEND) { s ->
            val text = withTimeout(15.seconds) { readAll(s.stream) }.decodeToString()
            s.stream.write(byteArrayOf(if (show(s.device, text)) 1 else 0))
            s.stream.finish()
            while (s.stream.read(ByteArray(16)) >= 0) continue
        }
    }

    suspend fun send(relay: Relay, to: DeviceId, text: String) {
        val shown = relay.openStream(to, SERVICE).use { s ->
            s.write(text.encodeToByteArray())
            s.finish()
            withTimeout(15.seconds) { readAll(s) }
        }
        if (shown.singleOrNull() != 1.toByte()) throw RelayException(RelayError.TransferRejected)
    }

    private suspend fun readAll(s: RelayStream): ByteArray {
        var all = ByteArray(0)
        val part = ByteArray(8192)
        while (true) {
            val n = s.read(part)
            if (n < 0) return all
            all += part.copyOf(n)
            if (all.size > MAX_BYTES) throw RelayException(RelayError.MalformedData)
        }
    }
}
