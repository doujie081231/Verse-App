package com.verse.explorer.core.account

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.BufferedInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * 离线账号的本地 Yggdrasil 服务（离线账号本地皮肤方案）。
 *
 * 为什么不再用 `--userProperties` 塞 textures：
 * 26.x 的 authlib 13 已经不再从该参数读取皮肤（日志里 --userProperties 也未被传入/忽略），
 * 离线账号进游戏只能显示默认皮肤。
 * 正确做法是：为带本地皮肤的离线账号启动 authlib-injector，并指向一个本地
 * Yggdrasil 服务（GET / 元数据、profile 返回带签名的 textures 属性、textures 吐 PNG），
 * 游戏就会像外置登录一样从本机拿皮肤。这里复刻该协议的最小实现。
 *
 * 仅监听 127.0.0.1，只在启动游戏期间存在；纹理 URL 也指向 127.0.0.1。
 */
object LocalYggdrasilServer {

    private val gson = Gson()

    private data class Profile(
        val uuid32: String,
        val name: String,
        val skinBytes: ByteArray,
        val slim: Boolean
    )

    private val profilesByUuid = ConcurrentHashMap<String, Profile>()
    private val profilesByName = ConcurrentHashMap<String, Profile>()

    /** 1024 位 RSA 足够 authlib-injector 校验 textures 属性签名，生成耗时也只有几十毫秒 */
    private val keyPair: KeyPair by lazy {
        KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }.generateKeyPair()
    }

    private val publicKeyPem: String by lazy {
        val b64 = Base64.getMimeEncoder(64, "\n".toByteArray())
            .encodeToString(keyPair.public.encoded)
        "-----BEGIN PUBLIC KEY-----\n$b64\n-----END PUBLIC KEY-----\n"
    }

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var port: Int = 0

    /**
     * 发布一个离线账号的本地皮肤，返回本地 Yggdrasil 根地址（交给 authlib-injector）。
     * 返回 null 表示启动服务失败（调用方退回不带皮肤的启动）。
     */
    @Synchronized
    fun publish(uuid: String, name: String, skinFile: File, slim: Boolean): String? {
        if (!skinFile.isFile || skinFile.length() == 0L) return null
        val bytes = runCatching { skinFile.readBytes() }.getOrNull() ?: return null
        val uuid32 = uuid.replace("-", "").lowercase()
        if (uuid32.isEmpty()) return null
        ensureStarted()
        val p = port
        if (p <= 0) return null
        val profile = Profile(uuid32, name, bytes, slim)
        profilesByUuid[uuid32] = profile
        profilesByName[name.lowercase()] = profile
        return "http://127.0.0.1:$p"
    }

    @Synchronized
    private fun ensureStarted() {
        val current = serverSocket
        if (current != null && !current.isClosed) return
        runCatching {
            val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
            serverSocket = server
            port = server.localPort
            thread(isDaemon = true, name = "verse-yggdrasil") {
                while (!server.isClosed) {
                    val client = runCatching { server.accept() }.getOrNull() ?: break
                    runCatching { handle(client) }
                }
            }
        }.onFailure {
            port = 0
        }
    }

    private fun handle(client: Socket) {
        client.use { c ->
            c.soTimeout = 5000
            val input = BufferedInputStream(c.getInputStream())
            val requestLine = readLine(input) ?: return
            // 读取并丢弃请求头
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
            }
            val parts = requestLine.split(' ')
            val method = parts.getOrNull(0).orEmpty().uppercase()
            val target = parts.getOrNull(1).orEmpty()
            val path = target.substringBefore('?')
            val query = target.substringAfter('?', "")

            val response: Response = when {
                method == "GET" && path == "/" -> Response.json(rootMetadata())
                method == "GET" && path == "/status" -> Response.json(
                    gson.toJson(mapOf(
                        "user.count" to profilesByUuid.size,
                        "token.count" to 0,
                        "pendingAuthentication.count" to 0
                    ))
                )
                method == "POST" && path == "/api/profiles/minecraft" -> {
                    val arr = JsonArray()
                    profilesByUuid.values.forEach { p ->
                        arr.add(JsonObject().apply {
                            addProperty("id", p.uuid32)
                            addProperty("name", p.name)
                        })
                    }
                    Response.json(gson.toJson(arr))
                }
                method == "GET" && path.startsWith("/sessionserver/session/minecraft/profile/") -> {
                    val uuid = path.substringAfterLast('/').lowercase()
                    val p = profilesByUuid[uuid]
                    if (p == null) Response.noContent() else Response.json(profileJson(p))
                }
                method == "GET" && path == "/sessionserver/session/minecraft/hasJoined" -> {
                    val name = queryParam(query, "username").orEmpty()
                    val p = profilesByName[name.lowercase()]
                    if (p == null) Response.noContent() else Response.json(profileJson(p))
                }
                method == "POST" && path == "/sessionserver/session/minecraft/join" -> Response.noContent()
                method == "GET" && path.startsWith("/textures/") -> {
                    val token = path.removePrefix("/textures/").substringBefore('?')
                    val uuid = token.removeSuffix(".png")
                    val p = profilesByUuid[uuid]
                    if (p == null) Response.notFound() else Response.png(p.skinBytes)
                }
                else -> Response.notFound()
            }
            writeResponse(c, response)
        }
    }

    private fun rootMetadata(): String {
        val meta = JsonObject().apply {
            addProperty("serverName", "Verse")
            addProperty("implementationName", "Verse")
            addProperty("implementationVersion", "1.0")
            addProperty("feature.non_email_login", true)
        }
        val domains = JsonArray().apply {
            add("127.0.0.1")
            add("localhost")
        }
        val root = JsonObject().apply {
            addProperty("signaturePublickey", publicKeyPem)
            add("skinDomains", domains)
            add("meta", meta)
        }
        return gson.toJson(root)
    }

    private fun profileJson(p: Profile): String {
        val skin = JsonObject().apply {
            addProperty("url", "http://127.0.0.1:$port/textures/${p.uuid32}.png")
            if (p.slim) {
                add("metadata", JsonObject().apply { addProperty("model", "slim") })
            }
        }
        val textures = JsonObject().apply {
            add("SKIN", skin)
        }
        val texturePayload = JsonObject().apply {
            addProperty("timestamp", System.currentTimeMillis())
            addProperty("profileId", p.uuid32)
            addProperty("profileName", p.name)
            add("textures", textures)
        }
        val value = Base64.getEncoder().encodeToString(
            gson.toJson(texturePayload).toByteArray(Charsets.UTF_8)
        )
        val property = JsonObject().apply {
            addProperty("name", "textures")
            addProperty("value", value)
            addProperty("signature", sign(value))
        }
        val properties = JsonArray().apply { add(property) }
        val profile = JsonObject().apply {
            addProperty("id", p.uuid32)
            addProperty("name", p.name)
            add("properties", properties)
        }
        return gson.toJson(profile)
    }

    private fun sign(data: String): String {
        val signature = Signature.getInstance("SHA1withRSA")
        signature.initSign(keyPair.private)
        signature.update(data.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(signature.sign())
    }

    private fun queryParam(query: String, key: String): String? {
        if (query.isEmpty()) return null
        return query.split('&').firstOrNull { it.substringBefore('=') == key }
            ?.substringAfter('=', "")
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
    }

    private fun readLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) {
                if (sb.endsWith("\r")) sb.setLength(sb.length - 1)
                return sb.toString()
            }
            sb.append(b.toChar())
            prev = b
        }
    }

    private fun writeResponse(socket: Socket, response: Response) {
        val out = socket.getOutputStream()
        val head = buildString {
            append("HTTP/1.1 ${response.code} ${response.reason}\r\n")
            if (response.body.isNotEmpty()) {
                append("Content-Type: ${response.contentType}\r\n")
                append("Content-Length: ${response.body.size}\r\n")
            } else {
                append("Content-Length: 0\r\n")
            }
            append("Connection: close\r\n")
            append("\r\n")
        }
        out.write(head.toByteArray(Charsets.US_ASCII))
        if (response.body.isNotEmpty()) out.write(response.body)
        out.flush()
    }

    private data class Response(
        val code: Int,
        val reason: String,
        val contentType: String,
        val body: ByteArray
    ) {
        companion object {
            fun json(text: String) = Response(
                200, "OK", "application/json; charset=utf-8", text.toByteArray(Charsets.UTF_8)
            )
            fun png(bytes: ByteArray) = Response(200, "OK", "image/png", bytes)
            fun noContent() = Response(204, "No Content", "text/plain", ByteArray(0))
            fun notFound() = Response(404, "Not Found", "text/plain", "404".toByteArray())
        }
    }
}
