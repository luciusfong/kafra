package com.zlhng.kafra

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

internal object Backup {
    private val header = "KAFRA01".toByteArray()
    private val random = SecureRandom()
    const val limit = 32 * 1024 * 1024
    private fun crypt(mode: Int, bytes: ByteArray, pass: CharArray, salt: ByteArray, iv: ByteArray): ByteArray {
        val spec = PBEKeySpec(pass, salt, 600_000, 256)
        val key = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
            finally { spec.clearPassword() }
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").run {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128,iv))
                updateAAD(header)
                doFinal(bytes)
            }
        } finally { key.fill(0) }
    }
    fun seal(bytes: ByteArray, pass: CharArray): ByteArray {
        require(bytes.size <= limit - 64 && pass.size >= 10)
        val salt = ByteArray(16).also(random::nextBytes)
        val iv = ByteArray(12).also(random::nextBytes)
        return header + salt + iv + crypt(Cipher.ENCRYPT_MODE, bytes, pass, salt, iv)
    }
    fun open(bytes: ByteArray, pass: CharArray): ByteArray {
        require(bytes.size in 51..limit && bytes.copyOfRange(0,7).contentEquals(header))
        return crypt(Cipher.DECRYPT_MODE, bytes.copyOfRange(35, bytes.size), pass,
            bytes.copyOfRange(7,23),bytes.copyOfRange(23,35))
    }
}
