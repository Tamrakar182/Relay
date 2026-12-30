package np.com.manjultamrakar.relay.app.localsend

import np.com.manjultamrakar.relay.RelayStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.Socket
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
import java.security.spec.PKCS8EncodedKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

internal class Identity(private val key: PrivateKey, private val certificate: X509Certificate) {
    val fingerprint = fingerprintOf(certificate)

    fun context(expected: String? = null): SSLContext =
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
            if (expected != null && !fingerprintOf(c).equals(expected, ignoreCase = true)) throw CertificateException("a different device answered")
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, type: String?) = check(chain)
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, type: String?, socket: Socket?) = check(chain)
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, type: String?, engine: SSLEngine?) = check(chain)
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, type: String?) = check(chain)
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, type: String?, socket: Socket?) = check(chain)
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, type: String?, engine: SSLEngine?) = check(chain)
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    }

    companion object {
        private const val ALIAS = "relay"
        private const val STORED_KEY = "localsend-key"
        private const val STORED_CERTIFICATE = "localsend-certificate"

        fun fingerprintOf(c: X509Certificate): String = MessageDigest.getInstance("SHA-256").digest(c.encoded).joinToString("") { "%02X".format(it) }

        suspend fun load(store: RelayStore): Identity {
            val key = store.get(STORED_KEY)
            val certificate = store.get(STORED_CERTIFICATE)
            if (key != null && certificate != null) return Identity(KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(key)), parse(certificate))
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            val made = selfSigned(pair.public.encoded, pair.private)
            store.put(STORED_KEY, pair.private.encoded)
            store.put(STORED_CERTIFICATE, made)
            return Identity(pair.private, parse(made))
        }

        private fun parse(der: ByteArray) = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate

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
    }
}
