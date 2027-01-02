package np.com.manjultamrakar.relay.nativenet

internal expect object Native {
    fun abiVersion(): Long
    fun liveHandles(): Long
    fun free(handle: Long)
    fun contextNew(timeoutMs: Long): Long
    fun contextCancel(context: Long)
    fun identityGenerate(): ByteArray?
    fun identityOpen(seed: ByteArray): Long
    fun identityId(identity: Long): ByteArray?
    fun setInterfaces(json: ByteArray): Long
    fun listen(identity: Long, address: ByteArray): Long
    fun listenerPort(listener: Long): Long
    fun listenerAllow(listener: Long, idsJson: ByteArray): Long
    fun accept(context: Long, listener: Long): Long
    fun dial(context: Long, identity: Long, address: ByteArray, peer: ByteArray): Long
    fun channelPeer(channel: Long): ByteArray?
    fun channelMethod(channel: Long): ByteArray?
    fun tailcatListen(context: Long, saved: ByteArray?): Long
    fun tailcatSave(listener: Long): ByteArray?
    fun tailcatAddress(listener: Long): ByteArray?
    fun tailcatDial(context: Long, address: ByteArray): Long
    fun connect(context: Long, identity: Long, channel: Long, peer: ByteArray?, initiator: Boolean, stunJson: ByteArray?): Long
    fun sessionNextState(context: Long, session: Long): Long
    fun sessionPeer(session: Long): ByteArray?
    fun sessionInfo(session: Long): ByteArray?
    fun streamOpen(context: Long, session: Long, unidirectional: Boolean): Long
    fun streamAccept(context: Long, session: Long, unidirectional: Boolean): Long
    fun streamRead(stream: Long, buffer: NativeBuffer, offset: Int, length: Int): Long
    fun streamWrite(stream: Long, buffer: NativeBuffer, offset: Int, length: Int): Long
    fun streamFinish(stream: Long): Long
    fun streamAbort(stream: Long)
    fun streamPriority(stream: Long, urgency: Int): Long
    fun tailscaleStart(configJson: ByteArray): Long
    fun tailscaleWait(context: Long, node: Long, seen: Long): Long
    fun tailscaleStatus(node: Long): ByteArray?
    fun tailscaleSave(node: Long): ByteArray?
    fun tailscaleListen(node: Long, identity: Long): Long
    fun tailscaleDial(context: Long, node: Long, identity: Long, address: ByteArray, peer: ByteArray): Long
    fun datagramSend(session: Long, data: ByteArray): Long
    fun datagramReceive(context: Long, session: Long, buffer: NativeBuffer, offset: Int, length: Int): Long
}

internal expect fun onThread(block: () -> Unit)
