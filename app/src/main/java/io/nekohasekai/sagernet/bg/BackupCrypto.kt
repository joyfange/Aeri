/******************************************************************************
 *                                                                            *
 * Copyright (C) 2026  Exclave contributors                                   *
 *                                                                            *
 * This program is free software: you can redistribute it and/or modify      *
 * it under the terms of the GNU General Public License as published by      *
 * the Free Software Foundation, either version 3 of the License, or         *
 *  (at your option) any later version.                                       *
 *                                                                            *
 ******************************************************************************/

package io.nekohasekai.sagernet.bg

import com.google.gson.JsonObject
import java.security.GeneralSecurityException
import java.security.NoSuchAlgorithmException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.encoding.Base64

/**
 * round 53: 加密备份. A backup JSON is wrapped as
 * `{"aeri_encrypted":1,"salt":b64,"iv":b64,"data":b64}`: AES-256-GCM over the UTF-8 JSON with a
 * key from PBKDF2WithHmacSHA256 (200k iterations, 16-byte salt) and a 12-byte IV; `data` is the
 * ciphertext followed by the 16-byte tag, as `Cipher.doFinal` returns it.
 */
object BackupCrypto {

    const val MARKER = "aeri_encrypted"
    private const val ITERATIONS = 200_000
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val KEY_BITS = 256
    private const val TAG_BITS = 128

    /** round 53: the password did not open the file (or the file was changed) */
    class WrongPasswordException(cause: Throwable) : GeneralSecurityException(cause)

    fun isEncrypted(json: JsonObject): Boolean {
        val marker = json.get(MARKER) ?: return false
        return marker.isJsonPrimitive && runCatching { marker.asInt == 1 }.getOrDefault(false)
    }

    /** round 53: blocking (the key derivation takes a moment); call off the main thread */
    fun encrypt(plain: String, password: String): String {
        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveKey(password, salt), GCMParameterSpec(TAG_BITS, iv))
        val data = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val out = JsonObject()
        out.addProperty(MARKER, 1)
        out.addProperty("salt", Base64.encode(salt))
        out.addProperty("iv", Base64.encode(iv))
        out.addProperty("data", Base64.encode(data))
        return out.toString()
    }

    /** round 53: blocking; throws [WrongPasswordException] when the password does not fit */
    fun decrypt(json: JsonObject, password: String): String {
        val salt = Base64.decode(json.get("salt").asString)
        val iv = Base64.decode(json.get("iv").asString)
        val data = Base64.decode(json.get("data").asString)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, deriveKey(password, salt), GCMParameterSpec(TAG_BITS, iv))
        val plain = try {
            cipher.doFinal(data)
        } catch (e: GeneralSecurityException) {
            // AEADBadTagException: a wrong password or a changed file
            throw WrongPasswordException(e)
        }
        return String(plain, Charsets.UTF_8)
    }

    private fun deriveKey(password: String, salt: ByteArray): SecretKeySpec {
        val key = try {
            val spec = PBEKeySpec(password.toCharArray(), salt, ITERATIONS, KEY_BITS)
            try {
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
        } catch (_: NoSuchAlgorithmException) {
            // Android before 8.0 has no PBKDF2WithHmacSHA256: the same derivation (RFC 8018) by hand
            pbkdf2Sha256(password.toByteArray(Charsets.UTF_8), salt)
        }
        return SecretKeySpec(key, "AES")
    }

    /** RFC 8018 PBKDF2 with HMAC-SHA256 for a 32-byte key (exactly one block) */
    private fun pbkdf2Sha256(password: ByteArray, salt: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(password, "HmacSHA256"))
        mac.update(salt)
        var u = mac.doFinal(byteArrayOf(0, 0, 0, 1))
        val result = u.copyOf()
        for (i in 1 until ITERATIONS) {
            u = mac.doFinal(u)
            for (j in result.indices) result[j] = (result[j].toInt() xor u[j].toInt()).toByte()
        }
        return result
    }

}
