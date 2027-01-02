package np.com.manjultamrakar.relay.app.net

import np.com.manjultamrakar.relay.RelayStore
import np.com.manjultamrakar.relay.sha256

private const val STORED_KEY = "localsend-key"
private const val STORED_CERTIFICATE = "localsend-certificate"

internal expect class Identity(key: ByteArray, certificate: ByteArray) {
    val fingerprint: String
}

internal expect fun newIdentity(): Pair<ByteArray, ByteArray>

internal fun fingerprintOf(certificate: ByteArray): String = sha256(certificate).toHexString(HexFormat.UpperCase)

internal suspend fun loadIdentity(store: RelayStore): Identity {
    val key = store.get(STORED_KEY)
    val certificate = store.get(STORED_CERTIFICATE)
    if (key != null && certificate != null) return Identity(key, certificate)
    val (newKey, newCertificate) = newIdentity()
    store.put(STORED_KEY, newKey)
    store.put(STORED_CERTIFICATE, newCertificate)
    return Identity(newKey, newCertificate)
}

internal class CryptoException(message: String, cause: Throwable? = null) : Exception(message, cause)

internal class Point(val x: ByteArray, val y: ByteArray)

internal expect class P256Pair() {
    val public: Point
    fun agree(theirs: Point): ByteArray
    fun sign(message: ByteArray): ByteArray
}

internal expect fun sha512(bytes: ByteArray): ByteArray

internal expect fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray

internal expect fun encryptCbc(key: ByteArray, iv: ByteArray, plain: ByteArray): ByteArray

internal expect fun decryptCbc(key: ByteArray, iv: ByteArray, sealed: ByteArray): ByteArray

internal expect fun openGcm(key: ByteArray, iv: ByteArray, sealed: ByteArray, about: ByteArray): ByteArray

internal expect class Digest() {
    fun update(bytes: ByteArray, length: Int)
    fun finish(): ByteArray
}

internal fun sameBytes(a: ByteArray, b: ByteArray?): Boolean {
    if (b == null || a.size != b.size) return false
    var different = 0
    for (i in a.indices) different = different or (a[i].toInt() xor b[i].toInt())
    return different == 0
}
