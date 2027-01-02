package np.com.manjultamrakar.relay.nativenet

import java.nio.ByteBuffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

internal actual object Native {
    const val ABI = 2L

    init {
        loadNativeLibrary()
        check(abiVersion() == ABI) { "native library has ABI ${abiVersion()}, expected $ABI" }
    }

    @JvmStatic actual external fun abiVersion(): Long
    @JvmStatic actual external fun liveHandles(): Long
    @JvmStatic actual external fun free(handle: Long)
    @JvmStatic actual external fun contextNew(timeoutMs: Long): Long
    @JvmStatic actual external fun contextCancel(context: Long)
    @JvmStatic actual external fun identityGenerate(): ByteArray?
    @JvmStatic actual external fun identityOpen(seed: ByteArray): Long
    @JvmStatic actual external fun identityId(identity: Long): ByteArray?
    @JvmStatic actual external fun setInterfaces(json: ByteArray): Long
    @JvmStatic actual external fun listen(identity: Long, address: ByteArray): Long
    @JvmStatic actual external fun listenerPort(listener: Long): Long
    @JvmStatic actual external fun listenerAllow(listener: Long, idsJson: ByteArray): Long
    @JvmStatic actual external fun accept(context: Long, listener: Long): Long
    @JvmStatic actual external fun dial(context: Long, identity: Long, address: ByteArray, peer: ByteArray): Long
    @JvmStatic actual external fun channelPeer(channel: Long): ByteArray?
    @JvmStatic actual external fun channelMethod(channel: Long): ByteArray?
    @JvmStatic actual external fun tailcatListen(context: Long, saved: ByteArray?): Long
    @JvmStatic actual external fun tailcatSave(listener: Long): ByteArray?
    @JvmStatic actual external fun tailcatAddress(listener: Long): ByteArray?
    @JvmStatic actual external fun tailcatDial(context: Long, address: ByteArray): Long
    @JvmStatic actual external fun connect(context: Long, identity: Long, channel: Long, peer: ByteArray?, initiator: Boolean, stunJson: ByteArray?): Long
    @JvmStatic actual external fun sessionNextState(context: Long, session: Long): Long
    @JvmStatic actual external fun sessionPeer(session: Long): ByteArray?
    @JvmStatic actual external fun sessionInfo(session: Long): ByteArray?
    @JvmStatic actual external fun streamOpen(context: Long, session: Long, unidirectional: Boolean): Long
    @JvmStatic actual external fun streamAccept(context: Long, session: Long, unidirectional: Boolean): Long
    @JvmStatic external fun streamRead(stream: Long, buffer: ByteBuffer, offset: Int, length: Int): Long
    actual fun streamRead(stream: Long, buffer: NativeBuffer, offset: Int, length: Int): Long = streamRead(stream, buffer.bytes, offset, length)
    @JvmStatic external fun streamWrite(stream: Long, buffer: ByteBuffer, offset: Int, length: Int): Long
    actual fun streamWrite(stream: Long, buffer: NativeBuffer, offset: Int, length: Int): Long = streamWrite(stream, buffer.bytes, offset, length)
    @JvmStatic actual external fun streamFinish(stream: Long): Long
    @JvmStatic actual external fun streamAbort(stream: Long)
    @JvmStatic actual external fun streamPriority(stream: Long, urgency: Int): Long
    @JvmStatic actual external fun tailscaleStart(configJson: ByteArray): Long
    @JvmStatic actual external fun tailscaleWait(context: Long, node: Long, seen: Long): Long
    @JvmStatic actual external fun tailscaleStatus(node: Long): ByteArray?
    @JvmStatic actual external fun tailscaleSave(node: Long): ByteArray?
    @JvmStatic actual external fun tailscaleListen(node: Long, identity: Long): Long
    @JvmStatic actual external fun tailscaleDial(context: Long, node: Long, identity: Long, address: ByteArray, peer: ByteArray): Long
    @JvmStatic actual external fun datagramSend(session: Long, data: ByteArray): Long
    @JvmStatic external fun datagramReceive(context: Long, session: Long, buffer: ByteBuffer, offset: Int, length: Int): Long
    actual fun datagramReceive(context: Long, session: Long, buffer: NativeBuffer, offset: Int, length: Int): Long = datagramReceive(context, session, buffer.bytes, offset, length)
}

internal expect fun loadNativeLibrary()

private val threads: ExecutorService = AtomicInteger().let { n ->
    Executors.newCachedThreadPool { r ->
        Thread(r, "relay-net-${n.incrementAndGet()}").apply { isDaemon = true }
    }
}

internal actual fun onThread(block: () -> Unit) = threads.execute(block)
