package com.johnan.orbit.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts and decrypts persisted credential secrets at rest.
 */
interface CredentialCipher {
    fun encrypt(plaintext: String): String

    fun decrypt(storedValue: String): String

    fun isEncrypted(storedValue: String): Boolean

    companion object {
        const val ENCRYPTED_PREFIX = "enc:v1:"
    }
}

/**
 * Pass-through [CredentialCipher] used when encryption is unavailable or disabled in tests.
 */
object NoOpCredentialCipher : CredentialCipher {
    override fun encrypt(plaintext: String): String = plaintext

    override fun decrypt(storedValue: String): String = storedValue

    override fun isEncrypted(storedValue: String): Boolean = false
}

/**
 * AES-GCM [CredentialCipher] backed by a caller-supplied [SecretKey] provider.
 */
class AesGcmCredentialCipher(
    private val secretKeyProvider: () -> SecretKey,
) : CredentialCipher {
    override fun isEncrypted(storedValue: String): Boolean = storedValue.startsWith(CredentialCipher.ENCRYPTED_PREFIX)

    override fun encrypt(plaintext: String): String {
        if (plaintext.isEmpty()) return ""
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKeyProvider())
        val iv = cipher.iv
        require(iv != null && iv.size == IV_LENGTH_BYTES) {
            "Expected $IV_LENGTH_BYTES-byte GCM IV from cipher provider"
        }
        val ciphertext = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        val combined = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
        val encoded = Base64.getEncoder().encodeToString(combined)
        return CredentialCipher.ENCRYPTED_PREFIX + encoded
    }

    override fun decrypt(storedValue: String): String {
        if (storedValue.isEmpty()) return ""
        if (!isEncrypted(storedValue)) return storedValue
        val payloadBase64 = storedValue.removePrefix(CredentialCipher.ENCRYPTED_PREFIX)
        if (payloadBase64.isEmpty()) return ""
        return try {
            val combined = Base64.getDecoder().decode(payloadBase64)
            if (combined.size <= IV_LENGTH_BYTES) return ""
            val iv = combined.copyOfRange(0, IV_LENGTH_BYTES)
            val ciphertext = combined.copyOfRange(IV_LENGTH_BYTES, combined.size)
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                secretKeyProvider(),
                GCMParameterSpec(TAG_LENGTH_BITS, iv),
            )
            val plaintextBytes = cipher.doFinal(ciphertext)
            String(plaintextBytes, StandardCharsets.UTF_8)
        } catch (_: GeneralSecurityException) {
            ""
        } catch (_: IllegalArgumentException) {
            ""
        }
    }

    companion object {
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH_BYTES = 12
        private const val TAG_LENGTH_BITS = 128
    }
}

/**
 * [CredentialCipher] backed by an AES-256 GCM key stored in the Android Keystore.
 */
class AndroidKeystoreCredentialCipher(
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
) : CredentialCipher {
    private val delegate = AesGcmCredentialCipher { getOrCreateSecretKey() }

    override fun encrypt(plaintext: String): String = delegate.encrypt(plaintext)

    override fun decrypt(storedValue: String): String = delegate.decrypt(storedValue)

    override fun isEncrypted(storedValue: String): Boolean = delegate.isEncrypted(storedValue)

    @Synchronized
    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing =
            try {
                keyStore.getKey(keyAlias, null) as? SecretKey
            } catch (_: GeneralSecurityException) {
                runCatching { keyStore.deleteEntry(keyAlias) }
                null
            }
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec =
            KeyGenParameterSpec
                .Builder(
                    keyAlias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_SIZE_BITS)
                .setRandomizedEncryptionRequired(true)
                .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    companion object {
        const val DEFAULT_KEY_ALIAS = "orbit_http_basic_pass_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_SIZE_BITS = 256
    }
}
