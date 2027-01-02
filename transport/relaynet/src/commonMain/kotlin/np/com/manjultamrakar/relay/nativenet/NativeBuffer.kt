package np.com.manjultamrakar.relay.nativenet

/** Memory the engine reads from and writes to without copying. */
public expect class NativeBuffer(capacity: Int) {
    /** Bytes between the position and the limit. */
    public val left: Int

    /** Empties it, ready to be written to. */
    public fun startFilling()

    /** Makes what was written readable. */
    public fun startReading()
    public fun take(into: ByteArray, offset: Int, length: Int)
    public fun add(from: ByteArray, offset: Int, length: Int)
    internal var position: Int
}
