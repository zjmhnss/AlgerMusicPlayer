package com.alger.music.data.network

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

data class WeApiPayload(
    val params: String,
    val encSecKey: String
)

/**
 * 网易云音乐 WEAPI 与 EAPI 加密工具类（纯 JDK 实现）。
 */
object NeteaseCrypto {
    private const val BASE62 = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    private const val WEAPI_PRESET_KEY = "0CoJUm6Qyw8W8jud"
    private const val WEAPI_IV = "0102030405060708"
    private const val WEAPI_PUBLIC_EXPONENT = "010001"
    private const val WEAPI_MODULUS =
        "00e0b509f6259df8642dbc35662901477df22677ec152b5ff68ace615bb7b725152b3ab17a876aea8a5aa76d2e417629ec4ee341f56135fccf695280104e0312ecbda92557c93870114af6c9d05c4f7f0c3685b7a46bee255932575cce10b424d813cfe4875d3e82047b97ddef52741d546b8e289dc6935b3ece0462db0a22b8e7"
    private const val EAPI_KEY = "e82ckenh8dichen8"

    private val secureRandom = SecureRandom()

    fun randomSecretKey(length: Int = 16): String = buildString(length) {
        repeat(length) {
            append(BASE62[secureRandom.nextInt(BASE62.length)])
        }
    }

    fun weapi(jsonBody: String, secretKey: String = randomSecretKey()): WeApiPayload {
        val firstPass = aesCbcBase64(jsonBody.toByteArray(Charsets.UTF_8), WEAPI_PRESET_KEY)
        val params = aesCbcBase64(firstPass.toByteArray(Charsets.UTF_8), secretKey)
        val encSecKey = rsaEncrypt(secretKey.reversed())
        return WeApiPayload(params = params, encSecKey = encSecKey)
    }

    fun eapi(urlPath: String, jsonBody: String): String {
        val message = "nobody${urlPath}use${jsonBody}md5forencrypt"
        val digest = md5Hex(message)
        val data = "$urlPath-36cd479b6b5-$jsonBody-36cd479b6b5-$digest"
        val encrypted = aesEcbEncrypt(data.toByteArray(Charsets.UTF_8), EAPI_KEY)
        return bytesToHex(encrypted).uppercase()
    }

    fun eapiDecrypt(encryptedBytes: ByteArray): String {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        val keySpec = SecretKeySpec(EAPI_KEY.toByteArray(Charsets.UTF_8), "AES")
        cipher.init(Cipher.DECRYPT_MODE, keySpec)
        return String(cipher.doFinal(encryptedBytes), Charsets.UTF_8)
    }

    private fun aesCbcBase64(input: ByteArray, key: String): String {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        val keySpec = SecretKeySpec(key.toByteArray(Charsets.UTF_8), "AES")
        val ivSpec = IvParameterSpec(WEAPI_IV.toByteArray(Charsets.UTF_8))
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, ivSpec)
        val encrypted = cipher.doFinal(input)
        return Base64.getEncoder().encodeToString(encrypted)
    }

    private fun aesEcbEncrypt(input: ByteArray, key: String): ByteArray {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        val keySpec = SecretKeySpec(key.toByteArray(Charsets.UTF_8), "AES")
        cipher.init(Cipher.ENCRYPT_MODE, keySpec)
        return cipher.doFinal(input)
    }

    private fun rsaEncrypt(text: String): String {
        val modulus = BigInteger(WEAPI_MODULUS, 16)
        val exponent = BigInteger(WEAPI_PUBLIC_EXPONENT, 16)
        val messageInt = BigInteger(1, text.toByteArray(Charsets.UTF_8))
        val encrypted = messageInt.modPow(exponent, modulus)
        return encrypted.toString(16).padStart(256, '0')
    }

    fun md5Hex(input: String): String {
        val md = MessageDigest.getInstance("MD5")
        val bytes = md.digest(input.toByteArray(Charsets.UTF_8))
        return bytesToHex(bytes)
    }

    private fun bytesToHex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        val hexChars = "0123456789abcdef"
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            append(hexChars[v ushr 4])
            append(hexChars[v and 0x0F])
        }
    }
}
