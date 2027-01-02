package np.com.manjultamrakar.relay.app.net

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.Socket
import java.security.AlgorithmParameters
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

private const val ALIAS = "relay"

internal actual class Identity actual constructor(key: ByteArray, certificate: ByteArray) {
    private val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(key))
    private val certificate = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(certificate)) as X509Certificate
    private val open by lazy { newContext(null) }
    actual val fingerprint: String = fingerprintOf(certificate)

    fun context(expected: String?): SSLContext = if (expected == null) open else newContext(expected)

    private fun newContext(expected: String?): SSLContext =
        SSLContext.getInstance("TLS").apply { init(arrayOf(Keys()), arrayOf(SelfSigned(expected)), SecureRandom()) }

    private inner class Keys : X509ExtendedKeyManager() {
        override fun getClientAliases(type: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS)
        override fun getServerAliases(type: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS)
        override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS
        override fun chooseEngineClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = ALIAS
        override fun chooseServerAlias(type: String?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS.takeIf { type == null || "RSA" in type }
        override fun chooseEngineServerAlias(type: String?, issuers: Array<out Principal>?, engine: SSLEngine?) = chooseServerAlias(type, issuers, null)
        override fun getCertificateChain(alias: String?) = arrayOf(certificate)
        override fun getPrivateKey(alias: String?) = key
    }

    private class SelfSigned(private val expected: String?) : X509ExtendedTrustManager() {
        private fun check(chain: Array<out X509Certificate>?) {
            val c = chain?.firstOrNull() ?: throw CertificateException("no certificate")
            try {
                c.checkValidity()
                c.verify(c.publicKey)
            } catch (e: CertificateException) {
                throw e
            } catch (e: Exception) {
                throw CertificateException(e)
            }
            if (expected != null && !fingerprintOf(c.encoded).equals(expected, ignoreCase = true)) throw CertificateException("a different device answered")
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, type: String?) = check(chain)
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, type: String?, socket: Socket?) = check(chain)
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, type: String?, engine: SSLEngine?) = check(chain)
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, type: String?) = check(chain)
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, type: String?, socket: Socket?) = check(chain)
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, type: String?, engine: SSLEngine?) = check(chain)
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    }
}

internal actual fun newIdentity(): Pair<ByteArray, ByteArray> {
    val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    return pair.private.encoded to selfSigned(pair.public.encoded, pair.private)
}

private fun selfSigned(publicKey: ByteArray, key: PrivateKey): ByteArray {
    val sha256WithRsa = sequence(der(0x06, byteArrayOf(0x2a, 0x86.toByte(), 0x48, 0x86.toByte(), 0xf7.toByte(), 0x0d, 1, 1, 0x0b)), der(0x05))
    val name = sequence(der(0x31, sequence(der(0x06, byteArrayOf(0x55, 4, 3)), der(0x0c, "LocalSend User".encodeToByteArray()))))
    val body = sequence(
        der(0xa0, integer(BigInteger.valueOf(2))),
        integer(BigInteger(120, SecureRandom()).setBit(100)),
        sha256WithRsa,
        name,
        sequence(der(0x17, "200101000000Z".encodeToByteArray()), der(0x17, "491231235959Z".encodeToByteArray())),
        name,
        publicKey,
    )
    val signature = Signature.getInstance("SHA256withRSA").run { initSign(key); update(body); sign() }
    return sequence(body, sha256WithRsa, der(0x03, byteArrayOf(0) + signature))
}

private fun integer(n: BigInteger) = der(0x02, n.toByteArray())

private fun sequence(vararg parts: ByteArray) = der(0x30, *parts)

private fun der(tag: Int, vararg parts: ByteArray): ByteArray {
    val size = parts.sumOf { it.size }
    return ByteArrayOutputStream(size + 6).apply {
        write(tag)
        if (size < 128) write(size) else {
            val length = BigInteger.valueOf(size.toLong()).toByteArray().dropWhile { it == 0.toByte() }
            write(0x80 or length.size)
            write(length.toByteArray())
        }
        parts.forEach(::write)
    }.toByteArray()
}

private object P256 {
    val curve: ECParameterSpec = AlgorithmParameters.getInstance("EC").run { init(ECGenParameterSpec("secp256r1")); getParameterSpec(ECParameterSpec::class.java) }
    val prime: BigInteger = (curve.curve.field as ECFieldFp).p
}

internal actual class P256Pair {
    private val pair = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }
    actual val public: Point = (pair.public as ECPublicKey).w.let { Point(digits(it.affineX.toByteArray()), digits(it.affineY.toByteArray())) }

    actual fun agree(theirs: Point): ByteArray {
        val x = BigInteger(1, theirs.x)
        val y = BigInteger(1, theirs.y)
        val right = x.pow(3).add(P256.curve.curve.a.multiply(x)).add(P256.curve.curve.b).mod(P256.prime)
        if (x >= P256.prime || y >= P256.prime || y.modPow(BigInteger.valueOf(2), P256.prime) != right) throw CryptoException("public key")
        val key = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), P256.curve))
        return KeyAgreement.getInstance("ECDH").run { init(pair.private); doPhase(key, true); generateSecret() }
    }

    actual fun sign(message: ByteArray): ByteArray {
        val der = Signature.getInstance("SHA256withECDSA").run { initSign(pair.private); update(message); sign() }
        var at = 2
        fun number(): ByteArray {
            val size = der[at + 1].toInt()
            return digits(der.copyOfRange(at + 2, at + 2 + size)).also { at += 2 + size }
        }
        return number() + number()
    }

    private fun digits(number: ByteArray): ByteArray = number.takeLast(32).toByteArray().let { ByteArray(32 - it.size) + it }
}

internal actual fun sha512(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-512").digest(bytes)

internal actual fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); parts.forEach(::update); doFinal() }

private fun cbc(mode: Int, key: ByteArray, iv: ByteArray, bytes: ByteArray) = try {
    Cipher.getInstance("AES/CBC/PKCS5Padding").run { init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv)); doFinal(bytes) }
} catch (e: GeneralSecurityException) {
    throw CryptoException("encryption", e)
}

internal actual fun encryptCbc(key: ByteArray, iv: ByteArray, plain: ByteArray): ByteArray = cbc(Cipher.ENCRYPT_MODE, key, iv, plain)

internal actual fun decryptCbc(key: ByteArray, iv: ByteArray, sealed: ByteArray): ByteArray = cbc(Cipher.DECRYPT_MODE, key, iv, sealed)

internal actual fun openGcm(key: ByteArray, iv: ByteArray, sealed: ByteArray, about: ByteArray): ByteArray = try {
    Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        updateAAD(about)
        doFinal(sealed)
    }
} catch (e: GeneralSecurityException) {
    throw CryptoException("encryption", e)
}

internal actual class Digest {
    private val digest = MessageDigest.getInstance("SHA-256")

    actual fun update(bytes: ByteArray, length: Int) = digest.update(bytes, 0, length)
    actual fun finish(): ByteArray = digest.digest()
}
