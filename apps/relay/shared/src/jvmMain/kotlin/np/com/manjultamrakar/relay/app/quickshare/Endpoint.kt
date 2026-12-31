package np.com.manjultamrakar.relay.app.quickshare

import java.security.GeneralSecurityException
import java.security.KeyPair
import java.security.Signature
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal fun base64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

internal fun fromBase64(text: String): ByteArray? = try {
    Base64.getUrlDecoder().decode(text.trimEnd('='))
} catch (_: IllegalArgumentException) {
    null
}

private val invisible = Regex("[\\p{Cntrl}\\u202a-\\u202e\\u2066-\\u2069]")

internal fun tidyName(name: String) = name.replace(invisible, "").trim().take(100)

internal class Endpoint(val name: String?, val kind: Int, val scanned: ByteArray? = null) {
    fun encode(): ByteArray {
        val text = utf8Prefix(name.orEmpty(), 255)
        return byteArrayOf((kind shl 1).toByte()) + randomBytes(16) + text.size.toByte() + text
    }

    companion object {
        const val PHONE = 1
        const val TABLET = 2
        const val LAPTOP = 3
        const val FOLDABLE = 5
        private const val HIDDEN = 0x10
        private const val SCANNED = 1

        fun decode(bytes: ByteArray): Endpoint? {
            if (bytes.size < 17) return null
            var at = 17
            fun next(): ByteArray? {
                val size = (bytes.getOrNull(at) ?: return null).toInt() and 0xff
                if (at + 1 + size > bytes.size) return null
                return bytes.copyOfRange(at + 1, at + 1 + size).also { at += 1 + size }
            }
            val hidden = bytes[0].toInt() and HIDDEN != 0
            val name = if (hidden) null else tidyName((next() ?: return null).decodeToString())
            var scanned: ByteArray? = null
            while (at < bytes.size) {
                val type = bytes[at++].toInt()
                val value = next() ?: break
                if (type == SCANNED) scanned = value
            }
            return Endpoint(name, (bytes[0].toInt() shr 1) and 7, scanned)
        }

        private fun utf8Prefix(text: String, max: Int): ByteArray {
            var end = text.length
            while (true) {
                val bytes = text.substring(0, end).encodeToByteArray()
                if (bytes.size <= max) return bytes
                end = text.offsetByCodePoints(end, -1)
            }
        }
    }
}

internal object ServiceName {
    const val TYPE = "_FC9F5ED42C8A._tcp.local."
    private const val POINT_TO_POINT = 0x23.toByte()
    private val service = sha256("NearbySharing".encodeToByteArray()).copyOf(3)
    private val alphabet = ('0'..'9') + ('A'..'Z') + ('a'..'z')

    fun newId(): String = randomBytes(4).map { alphabet[(it.toInt() and 0xff) % alphabet.size] }.joinToString("")

    fun of(id: String): String = base64(byteArrayOf(POINT_TO_POINT) + id.encodeToByteArray() + service + ByteArray(2))

    fun idIn(name: String): String? {
        val bytes = fromBase64(name) ?: return null
        if (bytes.size < 8 || bytes[0] != POINT_TO_POINT || !bytes.copyOfRange(5, 8).contentEquals(service)) return null
        return bytes.copyOfRange(1, 5).decodeToString()
    }
}

internal class ScanCode {
    private val pair: KeyPair = P256.newPair()
    private val key = ByteArray(2) + P256.compressed(pair.public)
    private val token = hkdf(key, ByteArray(0), "advertisingContext".encodeToByteArray(), 16)
    private val nameKey = hkdf(key, ByteArray(0), "encryptionKey".encodeToByteArray(), 16)
    val link = "https://quickshare.google/qrcode#key=${base64(key)}"

    fun nameOf(found: Endpoint): String? {
        val scanned = found.scanned ?: return null
        if (scanned.contentEquals(token)) return found.name.orEmpty()
        if (scanned.size <= IV + TAG) return null
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(nameKey, "AES"), GCMParameterSpec(TAG * 8, scanned, 0, IV))
                updateAAD(token)
                tidyName(doFinal(scanned, IV, scanned.size - IV).decodeToString())
            }
        } catch (_: GeneralSecurityException) {
            null
        }
    }

    fun prove(authentication: ByteArray): ByteArray =
        Signature.getInstance("SHA256withECDSAinP1363Format").run { initSign(pair.private); update(authentication); sign() }

    private companion object {
        const val IV = 12
        const val TAG = 16
    }
}
