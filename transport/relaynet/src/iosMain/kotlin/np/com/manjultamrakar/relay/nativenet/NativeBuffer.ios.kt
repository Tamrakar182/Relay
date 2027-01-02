package np.com.manjultamrakar.relay.nativenet

public actual class NativeBuffer public actual constructor(capacity: Int) {
    internal val bytes = ByteArray(capacity)
    private var limit = capacity
    internal actual var position: Int = 0

    public actual val left: Int get() = limit - position

    public actual fun startFilling() {
        position = 0
        limit = bytes.size
    }

    public actual fun startReading() {
        limit = position
        position = 0
    }

    public actual fun take(into: ByteArray, offset: Int, length: Int) {
        require(length in 0..left) { "not enough in the buffer" }
        bytes.copyInto(into, offset, position, position + length)
        position += length
    }

    public actual fun add(from: ByteArray, offset: Int, length: Int) {
        require(length in 0..left) { "not enough space in the buffer" }
        from.copyInto(bytes, position, offset, offset + length)
        position += length
    }
}
