@file:OptIn(ExperimentalForeignApi::class)

package np.com.manjultamrakar.relay.nativenet

import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSLock
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.Worker
import np.com.manjultamrakar.relay.nativenet.engine.*

internal actual object Native {
    actual fun abiVersion(): Long = rn_abi_version()
    actual fun liveHandles(): Long = rn_live_handles()
    actual fun free(handle: Long) = rn_free(handle)
    actual fun contextNew(timeoutMs: Long): Long = rn_context_new(timeoutMs)
    actual fun contextCancel(context: Long) = rn_context_cancel(context)
    actual fun identityGenerate(): ByteArray? {
        val seed = ByteArray(32)
        val written = seed.usePinned { rn_identity_generate(it.addressOf(0), seed.size.toLong()) }
        return if (written == seed.size.toLong()) seed else null
    }
    actual fun identityOpen(seed: ByteArray): Long = seed.lend { seedBytes, seedSize -> rn_identity_open(seedBytes, seedSize) }
    actual fun identityId(identity: Long): ByteArray? = readAll { into, size -> rn_identity_id(identity, into, size) }
    actual fun setInterfaces(json: ByteArray): Long = json.lend { jsonBytes, jsonSize -> rn_set_interfaces(jsonBytes, jsonSize) }
    actual fun listen(identity: Long, address: ByteArray): Long = address.lend { addressBytes, addressSize -> rn_listen(identity, addressBytes, addressSize) }
    actual fun listenerPort(listener: Long): Long = rn_listener_port(listener)
    actual fun listenerAllow(listener: Long, idsJson: ByteArray): Long = idsJson.lend { idsJsonBytes, idsJsonSize -> rn_listener_allow(listener, idsJsonBytes, idsJsonSize) }
    actual fun accept(context: Long, listener: Long): Long = rn_accept(context, listener)
    actual fun dial(context: Long, identity: Long, address: ByteArray, peer: ByteArray): Long = address.lend { addressBytes, addressSize -> peer.lend { peerBytes, peerSize -> rn_dial(context, identity, addressBytes, addressSize, peerBytes, peerSize) } }
    actual fun channelPeer(channel: Long): ByteArray? = readAll { into, size -> rn_channel_peer(channel, into, size) }
    actual fun channelMethod(channel: Long): ByteArray? = readAll { into, size -> rn_channel_method(channel, into, size) }
    actual fun tailcatListen(context: Long, saved: ByteArray?): Long = saved.lend { savedBytes, savedSize -> rn_tailcat_listen(context, savedBytes, savedSize) }
    actual fun tailcatSave(listener: Long): ByteArray? = readAll { into, size -> rn_tailcat_save(listener, into, size) }
    actual fun tailcatAddress(listener: Long): ByteArray? = readAll { into, size -> rn_tailcat_address(listener, into, size) }
    actual fun tailcatDial(context: Long, address: ByteArray): Long = address.lend { addressBytes, addressSize -> rn_tailcat_dial(context, addressBytes, addressSize) }
    actual fun connect(context: Long, identity: Long, channel: Long, peer: ByteArray?, initiator: Boolean, stunJson: ByteArray?): Long = peer.lend { peerBytes, peerSize -> stunJson.lend { stunJsonBytes, stunJsonSize -> rn_connect(context, identity, channel, peerBytes, peerSize, if (initiator) 1 else 0, stunJsonBytes, stunJsonSize) } }
    actual fun sessionNextState(context: Long, session: Long): Long = rn_session_next_state(context, session)
    actual fun sessionPeer(session: Long): ByteArray? = readAll { into, size -> rn_session_peer(session, into, size) }
    actual fun sessionInfo(session: Long): ByteArray? = readAll { into, size -> rn_session_info(session, into, size) }
    actual fun streamOpen(context: Long, session: Long, unidirectional: Boolean): Long = rn_stream_open(context, session, if (unidirectional) 1 else 0)
    actual fun streamAccept(context: Long, session: Long, unidirectional: Boolean): Long = rn_stream_accept(context, session, if (unidirectional) 1 else 0)
    actual fun streamRead(stream: Long, buffer: NativeBuffer, offset: Int, length: Int): Long = buffer.bytes.usePinned { memory -> rn_stream_read(stream, memory.addressOf(offset), length.toLong()) }
    actual fun streamWrite(stream: Long, buffer: NativeBuffer, offset: Int, length: Int): Long = buffer.bytes.usePinned { memory -> rn_stream_write(stream, memory.addressOf(offset), length.toLong()) }
    actual fun streamFinish(stream: Long): Long = rn_stream_finish(stream)
    actual fun streamAbort(stream: Long) = rn_stream_abort(stream)
    actual fun streamPriority(stream: Long, urgency: Int): Long = rn_stream_priority(stream, urgency.toLong())
    actual fun tailscaleStart(configJson: ByteArray): Long = configJson.lend { configJsonBytes, configJsonSize -> rn_tailscale_start(configJsonBytes, configJsonSize) }
    actual fun tailscaleWait(context: Long, node: Long, seen: Long): Long = rn_tailscale_wait(context, node, seen)
    actual fun tailscaleStatus(node: Long): ByteArray? = readAll { into, size -> rn_tailscale_status(node, into, size) }
    actual fun tailscaleSave(node: Long): ByteArray? = readAll { into, size -> rn_tailscale_save(node, into, size) }
    actual fun tailscaleListen(node: Long, identity: Long): Long = rn_tailscale_listen(node, identity)
    actual fun tailscaleDial(context: Long, node: Long, identity: Long, address: ByteArray, peer: ByteArray): Long = address.lend { addressBytes, addressSize -> peer.lend { peerBytes, peerSize -> rn_tailscale_dial(context, node, identity, addressBytes, addressSize, peerBytes, peerSize) } }
    actual fun datagramSend(session: Long, data: ByteArray): Long = data.lend { dataBytes, dataSize -> rn_datagram_send(session, dataBytes, dataSize) }
    actual fun datagramReceive(context: Long, session: Long, buffer: NativeBuffer, offset: Int, length: Int): Long = buffer.bytes.usePinned { memory -> rn_datagram_receive(context, session, memory.addressOf(offset), length.toLong()) }
}

internal inline fun <T> ByteArray?.lend(block: (COpaquePointer?, Long) -> T): T =
    if (this == null || isEmpty()) block(null, 0) else usePinned { block(it.addressOf(0), size.toLong()) }

internal inline fun readAll(read: (COpaquePointer, Long) -> Long): ByteArray? {
    var buffer = ByteArray(1024)
    while (true) {
        val size = buffer.usePinned { read(it.addressOf(0), buffer.size.toLong()) }
        if (size < 0) return null
        if (size <= buffer.size) return buffer.copyOf(size.toInt())
        buffer = ByteArray(size.toInt())
    }
}

@OptIn(ObsoleteWorkersApi::class)
private object Threads {
    private const val KEPT = 16
    private val lock = NSLock()
    private val idle = ArrayDeque<Worker>()

    fun run(block: () -> Unit) {
        lock.lock()
        val worker = idle.removeLastOrNull()
        lock.unlock()
        val chosen = worker ?: Worker.start(name = "relay-net")
        chosen.executeAfter(0) {
            try {
                block()
            } finally {
                giveBack(chosen)
            }
        }
    }

    private fun giveBack(worker: Worker) {
        lock.lock()
        val keep = idle.size < KEPT
        if (keep) idle.addLast(worker)
        lock.unlock()
        if (!keep) { val _ = worker.requestTermination(processScheduledJobs = false) }
    }
}

internal actual fun onThread(block: () -> Unit) = Threads.run(block)
