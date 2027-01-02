package np.com.manjultamrakar.relay.app.quickshare

import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.app.net.CryptoException
import np.com.manjultamrakar.relay.app.net.P256Pair
import np.com.manjultamrakar.relay.app.net.Point
import np.com.manjultamrakar.relay.app.net.decryptCbc
import np.com.manjultamrakar.relay.app.net.encryptCbc
import np.com.manjultamrakar.relay.app.net.hmac
import np.com.manjultamrakar.relay.app.net.sameBytes
import np.com.manjultamrakar.relay.secureRandomBytes as randomBytes
import np.com.manjultamrakar.relay.sha256

internal fun broken(why: String, cause: Throwable? = null): Nothing = throw RelayException(RelayError.MalformedData, why, cause)

internal fun hkdf(secret: ByteArray, salt: ByteArray, info: ByteArray, length: Int = 32): ByteArray {
    val key = hmac(if (salt.isEmpty()) ByteArray(32) else salt, secret)
    var block = ByteArray(0)
    var out = ByteArray(0)
    var i = 1
    while (out.size < length) {
        block = hmac(key, block, info, byteArrayOf(i++.toByte()))
        out += block
    }
    return out.copyOf(length)
}

private const val EC_P256 = 1

private fun signed(number: ByteArray): ByteArray {
    val digits = number.dropWhile { it == 0.toByte() }.toByteArray()
    return if (digits.isEmpty() || digits[0] < 0) byteArrayOf(0) + digits else digits
}

private fun unsigned(number: ByteArray?): ByteArray {
    val digits = (number ?: broken("public key")).dropWhile { it == 0.toByte() }.toByteArray()
    if (digits.size > 32) broken("public key")
    return ByteArray(32 - digits.size) + digits
}

internal fun encoded(key: Point): ByteArray = proto(GenericPublicKey(EC_P256, EcPoint(signed(key.x), signed(key.y))))

internal fun pointIn(bytes: ByteArray): Point = parse<GenericPublicKey>(bytes).point.let { Point(unsigned(it?.x), unsigned(it?.y)) }

internal fun compressed(key: Point): ByteArray = byteArrayOf(if (key.y.last().toInt() and 1 == 1) 3 else 2) + key.x

private fun agree(mine: P256Pair, theirs: Point): ByteArray = try {
    mine.agree(theirs)
} catch (e: CryptoException) {
    broken("public key", e)
}

internal class SessionKeys(mine: P256Pair, theirs: Point, clientInit: ByteArray, serverInit: ByteArray, server: Boolean) {
    private val secret = sha256(agree(mine, theirs))
    private val transcript = clientInit + serverInit
    private val next = hkdf(secret, "UKEY2 v1 next".encodeToByteArray(), transcript)
    private val client = hkdf(next, sha256("D2D".encodeToByteArray()), "client".encodeToByteArray())
    private val host = hkdf(next, sha256("D2D".encodeToByteArray()), "server".encodeToByteArray())
    private val sending = if (server) host else client
    private val receiving = if (server) client else host
    private val sendKey = part(sending, "ENC:2")
    private val sendSignature = part(sending, "SIG:1")
    private val receiveKey = part(receiving, "ENC:2")
    private val receiveSignature = part(receiving, "SIG:1")

    val authentication = hkdf(secret, "UKEY2 v1 auth".encodeToByteArray(), transcript)

    val code: String = run {
        var hash = 0
        var multiplier = 1
        for (b in authentication) {
            hash = (hash + b * multiplier) % 9973
            multiplier = multiplier * 31 % 9973
        }
        kotlin.math.abs(hash).toString().padStart(4, '0')
    }

    fun seal(plain: ByteArray): ByteArray {
        val iv = randomBytes(16)
        val body = encryptCbc(sendKey, iv, plain)
        val signed = proto(HeaderAndBody(SecureHeader(HMAC_SHA256, AES_256_CBC, iv, proto(SecureMetadata(DEVICE_TO_DEVICE, 1))), body))
        return proto(SecureMessage(signed, hmac(sendSignature, signed)))
    }

    fun open(sealed: ByteArray): ByteArray {
        val message = parse<SecureMessage>(sealed)
        val signed = message.headerAndBody ?: broken("secure message")
        if (!sameBytes(hmac(receiveSignature, signed), message.signature)) broken("signature")
        val inside = parse<HeaderAndBody>(signed)
        if (inside.header?.signatureScheme != HMAC_SHA256 || inside.header.encryptionScheme != AES_256_CBC) broken("encryption")
        return try {
            decryptCbc(receiveKey, inside.header.iv ?: broken("iv"), inside.body ?: broken("body"))
        } catch (e: CryptoException) {
            broken("body", e)
        }
    }

    private fun part(key: ByteArray, purpose: String) = hkdf(key, sha256("SecureMessage".encodeToByteArray()), purpose.encodeToByteArray())

    private companion object {
        const val HMAC_SHA256 = 1
        const val AES_256_CBC = 2
        const val DEVICE_TO_DEVICE = 13
    }
}
