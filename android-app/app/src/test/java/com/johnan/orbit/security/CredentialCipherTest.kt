package com.johnan.orbit.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import javax.crypto.spec.SecretKeySpec

class CredentialCipherTest {
    private fun testKey(seed: Byte = 0x2A): SecretKeySpec = SecretKeySpec(ByteArray(32) { index -> (seed + index).toByte() }, "AES")

    @Test
    fun testNoOpCredentialCipherPassesThrough() {
        assertEquals("secret", NoOpCredentialCipher.encrypt("secret"))
        assertEquals("secret", NoOpCredentialCipher.decrypt("secret"))
        assertFalse(NoOpCredentialCipher.isEncrypted("secret"))
        assertFalse(NoOpCredentialCipher.isEncrypted("enc:v1:abc"))
    }

    @Test
    fun testAesGcmRoundTripAndRandomIv() {
        val cipher = AesGcmCredentialCipher { testKey() }
        val secret = "p@ss:word/+=🔐utf8"

        val encrypted1 = cipher.encrypt(secret)
        val encrypted2 = cipher.encrypt(secret)

        assertTrue(cipher.isEncrypted(encrypted1))
        assertTrue(encrypted1.startsWith(CredentialCipher.ENCRYPTED_PREFIX))
        assertNotEquals(encrypted1, encrypted2)
        assertEquals(secret, cipher.decrypt(encrypted1))
        assertEquals(secret, cipher.decrypt(encrypted2))
    }

    @Test
    fun testEmptyAndUnprefixedPassthrough() {
        val cipher = AesGcmCredentialCipher { testKey() }

        assertEquals("", cipher.encrypt(""))
        assertEquals("", cipher.decrypt(""))
        assertFalse(cipher.isEncrypted("legacy-plaintext"))
        assertEquals("legacy-plaintext", cipher.decrypt("legacy-plaintext"))
    }

    @Test
    fun testCorruptOrWrongKeyReturnsEmptyString() {
        val cipher1 = AesGcmCredentialCipher { testKey(0x11) }
        val cipher2 = AesGcmCredentialCipher { testKey(0x22) }

        val encrypted = cipher1.encrypt("my-password")
        assertEquals("", cipher2.decrypt(encrypted))
        assertEquals("", cipher1.decrypt(CredentialCipher.ENCRYPTED_PREFIX))
        assertEquals("", cipher1.decrypt(CredentialCipher.ENCRYPTED_PREFIX + "!!!not-base64!!!"))

        val shortBytes = Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3, 4))
        assertEquals("", cipher1.decrypt(CredentialCipher.ENCRYPTED_PREFIX + shortBytes))
    }
}
