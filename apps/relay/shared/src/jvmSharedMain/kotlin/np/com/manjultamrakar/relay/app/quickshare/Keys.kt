package np.com.manjultamrakar.relay.app.quickshare

import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

internal fun broken(why: String, cause: Throwable? = null): Nothing = throw RelayException(RelayError.MalformedData, why, cause)

internal fun randomBytes(count: Int) = ByteArray(count).also(SecureRandom()::nextBytes)

internal fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

internal fun sha512(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-512").digest(bytes)

internal fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); parts.forEach(::update); doFinal() }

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

internal object P256 {
    private val curve = AlgorithmParameters.getInstance("EC").run { init(ECGenParameterSpec("secp256r1")); getParameterSpec(ECParameterSpec::class.java) }
    private val prime = (curve.curve.field as ECFieldFp).p

    fun newPair(): KeyPair = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }

    fun encode(key: PublicKey): ByteArray {
        val point = (key as ECPublicKey).w
        return proto(GenericPublicKey(EC_P256, EcPoint(point.affineX.toByteArray(), point.affineY.toByteArray())))
    }

    fun decode(bytes: ByteArray): PublicKey {
        val point = parse<GenericPublicKey>(bytes).point
        val x = BigInteger(1, point?.x ?: broken("public key"))
        val y = BigInteger(1, point.y ?: broken("public key"))
        val right = x.pow(3).add(curve.curve.a.multiply(x)).add(curve.curve.b).mod(prime)
        if (x >= prime || y >= prime || y.modPow(BigInteger.valueOf(2), prime) != right) broken("public key")
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), curve))
    }

    fun compressed(key: PublicKey): ByteArray {
        val point = (key as ECPublicKey).w
        val x = point.affineX.toByteArray().takeLast(32).toByteArray()
        return byteArrayOf(if (point.affineY.testBit(0)) 3 else 2) + ByteArray(32 - x.size) + x
    }

    fun sign(key: PrivateKey, message: ByteArray): ByteArray {
        val der = Signature.getInstance("SHA256withECDSA").run { initSign(key); update(message); sign() }
        var at = 2
        fun number(): ByteArray {
            val size = der[at + 1].toInt()
            val digits = der.copyOfRange(at + 2, at + 2 + size).takeLast(32).toByteArray()
            at += 2 + size
            return ByteArray(32 - digits.size) + digits
        }
        return number() + number()
    }

    fun agree(mine: KeyPair, theirs: PublicKey): ByteArray =
        KeyAgreement.getInstance("ECDH").run { init(mine.private); doPhase(theirs, true); generateSecret() }

    private const val EC_P256 = 1
}

internal class SessionKeys(mine: KeyPair, theirs: PublicKey, clientInit: ByteArray, serverInit: ByteArray, server: Boolean) {
    private val secret = sha256(P256.agree(mine, theirs))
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
        val body = cipher(Cipher.ENCRYPT_MODE, sendKey, iv).doFinal(plain)
        val signed = proto(HeaderAndBody(SecureHeader(HMAC_SHA256, AES_256_CBC, iv, proto(SecureMetadata(DEVICE_TO_DEVICE, 1))), body))
        return proto(SecureMessage(signed, hmac(sendSignature, signed)))
    }

    fun open(sealed: ByteArray): ByteArray {
        val message = parse<SecureMessage>(sealed)
        val signed = message.headerAndBody ?: broken("secure message")
        if (!MessageDigest.isEqual(hmac(receiveSignature, signed), message.signature)) broken("signature")
        val inside = parse<HeaderAndBody>(signed)
        if (inside.header?.signatureScheme != HMAC_SHA256 || inside.header.encryptionScheme != AES_256_CBC) broken("encryption")
        return try {
            cipher(Cipher.DECRYPT_MODE, receiveKey, inside.header.iv ?: broken("iv")).doFinal(inside.body ?: broken("body"))
        } catch (e: GeneralSecurityException) {
            broken("body", e)
        }
    }

    private fun cipher(mode: Int, key: ByteArray, iv: ByteArray) =
        Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv)) }

    private fun part(key: ByteArray, purpose: String) = hkdf(key, sha256("SecureMessage".encodeToByteArray()), purpose.encodeToByteArray())

    private companion object {
        const val HMAC_SHA256 = 1
        const val AES_256_CBC = 2
        const val DEVICE_TO_DEVICE = 13
    }
}
