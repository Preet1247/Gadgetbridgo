package dev.wearbridge.core.security

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dev.wearbridge.core.model.SecretProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores per-device secrets (e.g. Xiaomi auth keys) encrypted with an AES-256-GCM key held in the
 * Android Keystore (hardware-backed where available). Ciphertexts live in a dedicated preferences
 * file, separate from ordinary settings, which is excluded from cloud backup and device transfer
 * (see app/src/main/res/xml/data_extraction_rules.xml).
 *
 * Secrets never leave this class in logs: [toString] is redacted and no method logs values.
 */
class KeystoreSecretStore(context: Context) : SecretProvider {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)

    override suspend fun secret(address: String, name: String): ByteArray? = withContext(Dispatchers.IO) {
        val stored = prefs.getString(key(address, name), null) ?: return@withContext null
        runCatching { decrypt(stored) }.getOrNull()
    }

    suspend fun put(address: String, name: String, value: ByteArray) = withContext(Dispatchers.IO) {
        val encoded = encrypt(value)
        check(prefs.edit().putString(key(address, name), encoded).commit()) { "Failed to persist secret" }
    }

    suspend fun has(address: String, name: String): Boolean = withContext(Dispatchers.IO) {
        prefs.contains(key(address, name))
    }

    suspend fun delete(address: String, name: String) = withContext(Dispatchers.IO) {
        prefs.edit().remove(key(address, name)).commit()
    }

    suspend fun deleteAllFor(address: String) = withContext(Dispatchers.IO) {
        val prefix = "${address.uppercase()}|"
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith(prefix) }.forEach(editor::remove)
        editor.commit()
    }

    /** Removes every secret and the Keystore key itself. */
    suspend fun wipe() = withContext(Dispatchers.IO) {
        prefs.edit().clear().commit()
        runCatching { keyStore().deleteEntry(KEY_ALIAS) }
    }

    override fun toString(): String = "KeystoreSecretStore(<redacted>)"

    private val keyLock = Any()

    private fun key(address: String, name: String) = "${address.uppercase()}|$name"

    private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    /** Synchronised so two first-time writes cannot both generate (and so replace) the key. */
    private fun secretKey(): SecretKey = synchronized(keyLock) {
        val ks = keyStore()
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return@synchronized it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        generator.generateKey()
    }

    private fun encrypt(plain: ByteArray): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain)
        return Base64.encodeToString(byteArrayOf(iv.size.toByte()) + iv + ct, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): ByteArray {
        val blob = Base64.decode(encoded, Base64.NO_WRAP)
        val ivLen = blob[0].toInt()
        require(ivLen in 12..16 && blob.size > 1 + ivLen) { "Corrupt secret" }
        val iv = blob.copyOfRange(1, 1 + ivLen)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(blob, 1 + ivLen, blob.size - 1 - ivLen)
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "wearbridge_device_secrets_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val PREFS_FILE = "wearbridge_secrets"
    }
}
