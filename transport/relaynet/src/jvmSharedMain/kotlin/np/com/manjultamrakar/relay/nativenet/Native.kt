package np.com.manjultamrakar.relay.nativenet

import java.nio.ByteBuffer

internal object Native {
    const val ABI = 2L

    init {
        loadNativeLibrary()
        check(abiVersion() == ABI) { "native library has ABI ${abiVersion()}, expected $ABI" }
    }

    @JvmStatic external fun abiVersion(): Long
    @JvmStatic external fun liveHandles(): Long
    @JvmStatic external fun free(handle: Long)
    @JvmStatic external fun contextNew(timeoutMs: Long): Long
    @JvmStatic external fun contextCancel(context: Long)
    @JvmStatic external fun identityGenerate(): ByteArray?
    @JvmStatic external fun identityOpen(seed: ByteArray): Long
    @JvmStatic external fun identityId(identity: Long): ByteArray?
    @JvmStatic external fun setInterfaces(json: ByteArray): Long
    @JvmStatic external fun listen(identity: Long, address: ByteArray): Long
    @JvmStatic external fun listenerPort(listener: Long): Long
    @JvmStatic external fun listenerAllow(listener: Long, idsJson: ByteArray): Long
    @JvmStatic external fun accept(context: Long, listener: Long): Long
    @JvmStatic external fun dial(context: Long, identity: Long, address: ByteArray, peer: ByteArray): Long
    @JvmStatic external fun channelPeer(channel: Long): ByteArray?
    @JvmStatic external fun channelMethod(channel: Long): ByteArray?
    @JvmStatic external fun tailcatListen(context: Long, saved: ByteArray?): Long
    @JvmStatic external fun tailcatSave(listener: Long): ByteArray?
    @JvmStatic external fun tailcatAddress(listener: Long): ByteArray?
    @JvmStatic external fun tailcatDial(context: Long, address: ByteArray): Long
    @JvmStatic external fun connect(context: Long, identity: Long, channel: Long, peer: ByteArray?, initiator: Boolean, stunJson: ByteArray?): Long
    @JvmStatic external fun sessionNextState(context: Long, session: Long): Long
    @JvmStatic external fun sessionPeer(session: Long): ByteArray?
    @JvmStatic external fun sessionInfo(session: Long): ByteArray?
    @JvmStatic external fun streamOpen(context: Long, session: Long, unidirectional: Boolean): Long
    @JvmStatic external fun streamAccept(context: Long, session: Long, unidirectional: Boolean): Long
    @JvmStatic external fun streamRead(stream: Long, buffer: ByteBuffer, offset: Int, length: Int): Long
    @JvmStatic external fun streamWrite(stream: Long, buffer: ByteBuffer, offset: Int, length: Int): Long
    @JvmStatic external fun streamFinish(stream: Long): Long
    @JvmStatic external fun streamAbort(stream: Long)
    @JvmStatic external fun streamPriority(stream: Long, urgency: Int): Long
    @JvmStatic external fun tailscaleStart(configJson: ByteArray): Long
    @JvmStatic external fun tailscaleWait(context: Long, node: Long, seen: Long): Long
    @JvmStatic external fun tailscaleStatus(node: Long): ByteArray?
    @JvmStatic external fun tailscaleSave(node: Long): ByteArray?
    @JvmStatic external fun tailscaleListen(node: Long, identity: Long): Long
    @JvmStatic external fun tailscaleDial(context: Long, node: Long, identity: Long, address: ByteArray, peer: ByteArray): Long
    @JvmStatic external fun datagramSend(session: Long, data: ByteArray): Long
    @JvmStatic external fun datagramReceive(context: Long, session: Long, buffer: ByteBuffer, offset: Int, length: Int): Long
}

internal expect fun loadNativeLibrary()
