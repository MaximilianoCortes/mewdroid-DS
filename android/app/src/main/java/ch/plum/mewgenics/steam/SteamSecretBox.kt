package ch.plum.mewgenics.steam

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts the Steam refresh token and guard data at rest (AES-256-GCM). The key lives in the Android Keystore and never
 * leaves the device, so a copy of `session.json` is of no use anywhere else. Both app processes share the key.
 */
internal object SteamSecretBox {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "mew_steam_session"
    private const val TRANSFORM = "AES/GCM/NoPadding"
    private const val PREFIX = "v1:"
    private const val IV_LEN = 12
    private const val TAG_BITS = 128

    fun isSealed(value: String): Boolean = value.startsWith(PREFIX)

    /** [lockDir]: where the lock file goes that keeps two processes from making the key at the same time. */
    fun seal(lockDir: File, plain: String): String {
        if (plain.isEmpty()) return ""
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(lockDir))
        val out = cipher.iv + cipher.doFinal(plain.toByteArray(StandardCharsets.UTF_8))
        return PREFIX + Base64.encodeToString(out, Base64.NO_WRAP)
    }

    /** Throws if the key is gone or the data was changed. */
    fun open(sealed: String): String {
        if (sealed.isEmpty()) return ""
        val raw = Base64.decode(sealed.removePrefix(PREFIX), Base64.NO_WRAP)
        val key = existingKey() ?: throw IllegalStateException("session key not found")
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, raw, 0, IV_LEN))
        return String(cipher.doFinal(raw, IV_LEN, raw.size - IV_LEN), StandardCharsets.UTF_8)
    }

    private fun existingKey(): SecretKey? =
        KeyStore.getInstance(KEYSTORE).apply { load(null) }.getKey(ALIAS, null) as? SecretKey

    @Synchronized
    private fun getOrCreateKey(lockDir: File): SecretKey {
        existingKey()?.let { return it }
        RandomAccessFile(File(lockDir, "session.lock"), "rw").use { raf ->
            raf.channel.lock().use {
                existingKey()?.let { return it }
                val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
                gen.init(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build()
                )
                return gen.generateKey()
            }
        }
    }
}
