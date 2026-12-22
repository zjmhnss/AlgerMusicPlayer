package com.alger.music

import com.alger.music.data.network.NeteaseCrypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class NeteaseCryptoTest {
    @Test
    fun weapiGeneratesValidBase64ParamsAndHexSecKey() {
        val payload = NeteaseCrypto.weapi("""{"id":12345,"csrf_token":""}""", "0123456789abcdef")
        val decoded = Base64.getDecoder().decode(payload.params)
        assertTrue(decoded.isNotEmpty())
        assertEquals(0, decoded.size % 16)
        assertEquals(256, payload.encSecKey.length)
        assertTrue(payload.encSecKey.matches(Regex("^[0-9a-f]{256}$")))
    }

    @Test
    fun eapiGeneratesUppercaseHexMultipleOf32AndDecrypts() {
        val encrypted = NeteaseCrypto.eapi(
            "/api/song/enhance/player/url/v1",
            """{"ids":"[186016]","level":"exhigh","encodeType":"flac"}"""
        )
        assertTrue(encrypted.isNotEmpty())
        assertEquals(0, encrypted.length % 32)
        assertTrue(encrypted.matches(Regex("^[0-9A-F]+$")))

        val bytes = encrypted.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val decrypted = NeteaseCrypto.eapiDecrypt(bytes)
        assertTrue(decrypted.contains("/api/song/enhance/player/url/v1"))
        assertTrue(decrypted.contains("186016"))
    }
}
