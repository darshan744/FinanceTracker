package com.financetracker.core.util

import java.security.MessageDigest

/**
 * Pure JVM SHA-256 helper used to fingerprint imported statement files.
 */
object Sha256 {
    fun hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val out = StringBuilder(digest.size * 2)
        for (byte in digest) {
            val value = byte.toInt() and 0xFF
            out.append(HEX_CHARS[value ushr 4])
            out.append(HEX_CHARS[value and 0x0F])
        }
        return out.toString()
    }

    fun hex(text: String): String = hex(text.toByteArray(Charsets.UTF_8))

    private const val HEX_CHARS = "0123456789abcdef"
}
