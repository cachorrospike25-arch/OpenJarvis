package com.openjarvis.jarvis.core

import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts each stored value with AES-256-GCM. On the phone the key lives in
 * the Android Keystore and never leaves it (store/Keys.kt); the tests use a
 * key made in memory.
 */
class Sealer(private val key: () -> SecretKey) {

    fun seal(plain: String): String {
        val cipher = Cipher.getInstance(ALGORITHM)
        // The provider picks a fresh random IV (the Keystore refuses one from us).
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv
        check(iv.size == IV_BYTES) { "IV inesperado" }
        val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return PREFIX + Base64.getEncoder().encodeToString(iv + body)
    }

    fun open(sealed: String): String {
        require(sealed.startsWith(PREFIX)) { "valor não criptografado" }
        val bytes = Base64.getDecoder().decode(sealed.removePrefix(PREFIX))
        val iv = bytes.copyOfRange(0, IV_BYTES)
        val cipher = Cipher.getInstance(ALGORITHM)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, iv))
        return cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).toString(Charsets.UTF_8)
    }

    companion object {
        const val ALGORITHM = "AES/GCM/NoPadding"
        const val PREFIX = "v1:"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
    }
}
