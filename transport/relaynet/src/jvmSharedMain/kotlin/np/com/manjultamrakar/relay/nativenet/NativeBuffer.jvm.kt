package np.com.manjultamrakar.relay.nativenet

import java.nio.ByteBuffer

/** Wraps a direct buffer. */
public actual class NativeBuffer(internal val bytes: ByteBuffer) {
    public actual constructor(capacity: Int) : this(ByteBuffer.allocateDirect(capacity))

    init {
        require(bytes.isDirect) { "buffer must be direct" }
    }

    public actual val left: Int get() = bytes.remaining()

    public actual fun startFilling() {
        bytes.clear()
    }

    public actual fun startReading() {
        bytes.flip()
    }

    public actual fun take(into: ByteArray, offset: Int, length: Int) {
        bytes.get(into, offset, length)
    }

    public actual fun add(from: ByteArray, offset: Int, length: Int) {
        bytes.put(from, offset, length)
    }

    internal actual var position: Int
        get() = bytes.position()
        set(value) {
            bytes.position(value)
        }
}

public suspend fun NativeStream.read(buffer: ByteBuffer): Int = read(NativeBuffer(buffer))

public suspend fun NativeStream.write(buffer: ByteBuffer): Unit = write(NativeBuffer(buffer))
