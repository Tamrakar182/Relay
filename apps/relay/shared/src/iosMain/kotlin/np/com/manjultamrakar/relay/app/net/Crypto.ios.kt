@file:OptIn(ExperimentalForeignApi::class)

package np.com.manjultamrakar.relay.app.net

import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.free
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.cinterop.refTo
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import np.com.manjultamrakar.relay.app.net.engine.rn_local_agree
import np.com.manjultamrakar.relay.app.net.engine.rn_local_identity
import np.com.manjultamrakar.relay.app.net.engine.rn_local_open_gcm
import np.com.manjultamrakar.relay.app.net.engine.rn_local_p256
import np.com.manjultamrakar.relay.app.net.engine.rn_local_sign
import platform.CoreCrypto.CCCrypt
import platform.CoreCrypto.CCHmac
import platform.CoreCrypto.CCOperation
import platform.CoreCrypto.CC_SHA256_CTX
import platform.CoreCrypto.CC_SHA256_Final
import platform.CoreCrypto.CC_SHA256_Init
import platform.CoreCrypto.CC_SHA256_Update
import platform.CoreCrypto.CC_SHA512
import platform.CoreCrypto.kCCAlgorithmAES
import platform.CoreCrypto.kCCDecrypt
import platform.CoreCrypto.kCCEncrypt
import platform.CoreCrypto.kCCHmacAlgSHA256
import platform.CoreCrypto.kCCOptionPKCS7Padding
import platform.CoreCrypto.kCCSuccess
import platform.posix.size_tVar
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.createCleaner

internal inline fun <T> ByteArray.lend(block: (COpaquePointer?, Long) -> T): T =
    if (isEmpty()) block(null, 0) else usePinned { block(it.addressOf(0), size.toLong()) }

internal actual class Identity actual constructor(val key: ByteArray, val certificate: ByteArray) {
    actual val fingerprint: String = fingerprintOf(certificate)
}

internal actual fun newIdentity(): Pair<ByteArray, ByteArray> {
    val key = ByteArray(4096)
    val certificate = ByteArray(4096)
    val sizes = LongArray(2)
    val made = key.lend { k, kSize -> certificate.lend { c, cSize -> sizes.usePinned { rn_local_identity(k, kSize, c, cSize, it.addressOf(0)) } } }
    check(made == 0L) { "can't make a certificate" }
    return key.copyOf(sizes[0].toInt()) to certificate.copyOf(sizes[1].toInt())
}

internal actual class P256Pair {
    private val private = ByteArray(32)
    actual val public: Point

    init {
        val shown = ByteArray(64)
        check(private.lend { mine, _ -> shown.lend { theirs, _ -> rn_local_p256(mine, theirs) } } == 0L) { "can't make a key" }
        public = Point(shown.copyOfRange(0, 32), shown.copyOfRange(32, 64))
    }

    actual fun agree(theirs: Point): ByteArray {
        val secret = ByteArray(32)
        val n = private.lend { mine, _ -> (theirs.x + theirs.y).lend { point, _ -> secret.lend { out, _ -> rn_local_agree(mine, point, out) } } }
        return if (n == 32L) secret else throw CryptoException("public key")
    }

    actual fun sign(message: ByteArray): ByteArray {
        val proof = ByteArray(64)
        val n = private.lend { mine, _ -> message.lend { m, size -> proof.lend { out, _ -> rn_local_sign(mine, m, size, out) } } }
        return if (n == 64L) proof else throw CryptoException("signature")
    }
}

internal actual fun sha512(bytes: ByteArray): ByteArray {
    val digest = UByteArray(64)
    bytes.lend { p, size -> CC_SHA512(p, size.convert(), digest.refTo(0)) }
    return digest.toByteArray()
}

internal actual fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray {
    val code = ByteArray(32)
    val all = parts.fold(ByteArray(0)) { sum, part -> sum + part }
    key.lend { k, kSize -> all.lend { p, pSize -> CCHmac(kCCHmacAlgSHA256, k, kSize.convert(), p, pSize.convert(), code.refTo(0)) } }
    return code
}

private fun cbc(operation: CCOperation, key: ByteArray, iv: ByteArray, bytes: ByteArray): ByteArray = memScoped {
    if (iv.size != 16) throw CryptoException("iv")
    val out = ByteArray(bytes.size + 16)
    val moved = alloc<size_tVar>()
    val status = key.lend { k, kSize ->
        bytes.lend { p, pSize ->
            CCCrypt(operation, kCCAlgorithmAES, kCCOptionPKCS7Padding, k, kSize.convert(), iv.refTo(0), p, pSize.convert(), out.refTo(0), out.size.convert(), moved.ptr)
        }
    }
    if (status != kCCSuccess) throw CryptoException("encryption")
    out.copyOf(moved.value.toInt())
}

internal actual fun encryptCbc(key: ByteArray, iv: ByteArray, plain: ByteArray): ByteArray = cbc(kCCEncrypt, key, iv, plain)

internal actual fun decryptCbc(key: ByteArray, iv: ByteArray, sealed: ByteArray): ByteArray = cbc(kCCDecrypt, key, iv, sealed)

internal actual fun openGcm(key: ByteArray, iv: ByteArray, sealed: ByteArray, about: ByteArray): ByteArray {
    val plain = ByteArray(sealed.size)
    val n = key.lend { k, kSize ->
        iv.lend { v, vSize -> sealed.lend { s, sSize -> about.lend { a, aSize -> plain.lend { out, size -> rn_local_open_gcm(k, kSize, v, vSize, s, sSize, a, aSize, out, size) } } } }
    }
    return if (n >= 0) plain.copyOf(n.toInt()) else throw CryptoException("encryption")
}

internal actual class Digest {
    private val all = nativeHeap.alloc<CC_SHA256_CTX>().also { CC_SHA256_Init(it.ptr) }

    @OptIn(ExperimentalNativeApi::class)
    private val cleaner = createCleaner(all) { nativeHeap.free(it) }

    actual fun update(bytes: ByteArray, length: Int) {
        bytes.lend { p, _ -> CC_SHA256_Update(all.ptr, p, length.convert()) }
    }

    actual fun finish(): ByteArray {
        val digest = UByteArray(32)
        CC_SHA256_Final(digest.refTo(0), all.ptr)
        return digest.toByteArray()
    }
}
