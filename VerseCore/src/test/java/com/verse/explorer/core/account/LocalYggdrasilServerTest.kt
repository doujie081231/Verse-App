package com.verse.explorer.core.account

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** 离线账号本地 Yggdrasil 服务：元数据、带签名的 profile 与纹理下载 */
class LocalYggdrasilServerTest {

    private fun get(url: String): Pair<Int, ByteArray> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 3000
        conn.readTimeout = 3000
        val code = conn.responseCode
        val bytes = if (code == 200) conn.inputStream.readBytes() else ByteArray(0)
        conn.disconnect()
        return code to bytes
    }

    @Test
    fun metadataProfileAndTextureAreServed() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
        val tmp = File.createTempFile("verse-skin-", ".png").apply {
            writeBytes(png)
            deleteOnExit()
        }
        val root = LocalYggdrasilServer.publish(
            uuid = "00ce2ac5-cd52-3a6d-b2ea-5213217a0ffd",
            name = "zhang",
            skinFile = tmp,
            slim = true
        )
        assertNotNull(root)
        val base = root!!

        val (rootCode, rootBody) = get("$base/")
        assertEquals(200, rootCode)
        val rootJson = JsonParser.parseString(String(rootBody)).asJsonObject
        val pem = rootJson.get("signaturePublickey").asString
        assertTrue(pem.contains("BEGIN PUBLIC KEY"))
        assertEquals("Verse", rootJson.getAsJsonObject("meta").get("serverName").asString)

        val (profileCode, profileBody) = get(
            "$base/sessionserver/session/minecraft/profile/00ce2ac5cd523a6db2ea5213217a0ffd"
        )
        assertEquals(200, profileCode)
        val profile = JsonParser.parseString(String(profileBody)).asJsonObject
        assertEquals("zhang", profile.get("name").asString)
        val prop = profile.getAsJsonArray("properties")[0].asJsonObject
        assertEquals("textures", prop.get("name").asString)
        val value = prop.get("value").asString
        val signature = prop.get("signature").asString

        // 用元数据公钥验签
        val keyBytes = Base64.getMimeDecoder().decode(
            pem.replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .trim()
        )
        val publicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(keyBytes))
        val verifier = Signature.getInstance("SHA1withRSA")
        verifier.initVerify(publicKey)
        verifier.update(value.toByteArray(Charsets.UTF_8))
        assertTrue("textures 属性签名必须能被元数据公钥验证", verifier.verify(Base64.getDecoder().decode(signature)))

        val textures = JsonParser.parseString(
            String(Base64.getDecoder().decode(value))
        ).asJsonObject.getAsJsonObject("textures")
        val skinUrl = textures.getAsJsonObject("SKIN").get("url").asString
        assertEquals("slim", textures.getAsJsonObject("SKIN").getAsJsonObject("metadata").get("model").asString)
        val (texCode, texBody) = get(skinUrl)
        assertEquals(200, texCode)
        assertTrue(texBody.contentEquals(png))
    }
}
