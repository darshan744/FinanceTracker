package com.financetracker.app.data.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Generates and protects the SQLCipher database passphrase using Android Keystore.
 *
 * How it works:
 * 1. A random 32-byte key is generated once for the SQLCipher database.
 * 2. That random key is encrypted with an AES-256-GCM master key stored inside
 *    Android Keystore (hardware-backed on modern phones, never exportable).
 * 3. Only the IV + ciphertext are stored in private SharedPreferences
 *    (auto-backup is disabled in AndroidManifest.xml).
 *
 * Note: Keystore keys do not transfer to a new phone, which is why Phase 5
 * adds passphrase-encrypted backup export/restore.
 */
class DatabaseKeyManager(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE,
    )

    fun getOrCreateDatabaseKey(): ByteArray {
        val existingCiphertext = prefs.getString(KEY_CIPHERTEXT, null)
        val existingIv = prefs.getString(KEY_IV, null)

        if (existingCiphertext != null && existingIv != null) {
            return decryptKey(
                iv = Base64.decode(existingIv, Base64.NO_WRAP),
                ciphertext = Base64.decode(existingCiphertext, Base64.NO_WRAP),
            )
        }

        val rawKey = ByteArray(DB_KEY_LENGTH_BYTES).also { SecureRandom().nextBytes(it) }
        val (iv, ciphertext) = encryptKey(rawKey)

        prefs.edit()
            .putString(KEY_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
            .putString(KEY_CIPHERTEXT, Base64.encodeToString(ciphertext, Base64.NO_WRAP))
            .apply()

        return rawKey
    }

    private fun encryptKey(plaintext: ByteArray): Pair<ByteArray, ByteArray> {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateMasterKey())
        val ciphertext = cipher.doFinal(plaintext)
        return cipher.iv to ciphertext
    }

    private fun decryptKey(iv: ByteArray, ciphertext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val spec = GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateMasterKey(), spec)
        return cipher.doFinal(ciphertext)
    }

    private fun getOrCreateMasterKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(MASTER_KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE,
        )
        val spec = KeyGenParameterSpec.Builder(
            MASTER_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()

        generator.init(spec)
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val MASTER_KEY_ALIAS = "financetracker_db_master_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_LENGTH_BITS = 128
        const val DB_KEY_LENGTH_BYTES = 32
        const val PREFS_NAME = "financetracker_keystore_prefs"
        const val KEY_CIPHERTEXT = "db_key_ciphertext"
        const val KEY_IV = "db_key_iv"
    }
}
