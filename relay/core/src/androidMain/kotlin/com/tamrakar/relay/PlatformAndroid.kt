package com.tamrakar.relay

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

public actual val currentPlatform: Platform = Platform.Android

internal actual fun defaultDeviceName(): String = Build.MODEL

/**
 * Encrypts values with a key that never leaves the Android Keystore, and keeps
 * them in private files that aren't backed up.
 */
public class AndroidStore(context: Context, name: String = "relay") : RelayStore {
    private val files = FileStore(File(context.applicationContext.noBackupFilesDir, name))
    private val alias = "com.tamrakar.relay.$name"

    private val secret: SecretKey by lazy {
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        keys.getKey(alias, null) as SecretKey? ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }

    // The name is authenticated too, so files can't be swapped.
    private fun cipher() = Cipher.getInstance("AES/GCM/NoPadding")

    override suspend fun get(key: String): ByteArray? {
        val data = files.get(key) ?: return null
        val c = cipher()
        c.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, data, 0, 12))
        c.updateAAD(key.encodeToByteArray())
        return c.doFinal(data, 12, data.size - 12)
    }

    override suspend fun put(key: String, value: ByteArray) {
        val c = cipher()
        c.init(Cipher.ENCRYPT_MODE, secret)
        c.updateAAD(key.encodeToByteArray())
        files.put(key, c.iv + c.doFinal(value))
    }

    override suspend fun remove(key: String): Unit = files.remove(key)
}
