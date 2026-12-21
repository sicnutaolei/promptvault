package xyz.promptvault.app.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * `ServerSnapshot` 的编解码：
 * - 沿用同一个 DataStore Key 与 JSON 布局，只把 `token` 值变成 `enc:v1:<cipher>`；旧版读到密文只会 401，不会泄露明文。
 * - 读取旧版明文 token 时保留在内存并标记 needsMigration，由 ServerStore 立即写回密文。
 * - 解密失败（密钥失效/数据损坏）时把该服务器 token 置空并标记迁移，按未登录处理，不影响其他服务器。
 * - 旧数据缺少 allowInsecureHttp 且地址是 http:// 时迁移为 true，避免升级后存量局域网服务器突然不可用。
 */
class ServerSnapshotCodec(
    private val json: Json,
    private val cipher: TokenCipher,
) {
    data class Decoded(
        val snapshot: ServerSnapshot,
        val needsMigration: Boolean,
    )

    fun decode(raw: String?): Decoded {
        if (raw.isNullOrBlank()) return Decoded(ServerSnapshot(), false)
        val root = json.parseToJsonElement(raw).jsonObject
        val serversElement = root["servers"] as? JsonArray ?: JsonArray(emptyList())
        var migration = false
        val servers = serversElement.map { element ->
            val obj = element.jsonObject.toMutableMap()
            val baseUrl = (obj["baseUrl"] as? JsonPrimitive)?.contentOrNull.orEmpty()

            if (!obj.containsKey("allowInsecureHttp")) {
                val insecure = baseUrl.startsWith("http://", ignoreCase = true)
                obj["allowInsecureHttp"] = JsonPrimitive(insecure)
                if (insecure) migration = true
            }

            val tokenPrimitive = obj["token"] as? JsonPrimitive
            val rawToken = tokenPrimitive?.takeIf { it !is JsonNull }?.contentOrNull
            if (!rawToken.isNullOrBlank()) {
                if (rawToken.startsWith(TOKEN_PREFIX)) {
                    val decrypted = cipher.decrypt(rawToken.removePrefix(TOKEN_PREFIX))
                    if (decrypted == null) {
                        obj["token"] = JsonNull
                        migration = true
                    } else {
                        obj["token"] = JsonPrimitive(decrypted)
                    }
                } else {
                    // 旧版明文：保留给本次使用，稍后统一加密写回。
                    migration = true
                }
            }
            json.decodeFromJsonElement(ServerProfile.serializer(), JsonObject(obj))
        }
        val activeId = (root["activeId"] as? JsonPrimitive)?.contentOrNull
        return Decoded(ServerSnapshot(servers = servers, activeId = activeId), migration)
    }

    fun encode(snapshot: ServerSnapshot): String {
        val servers = snapshot.servers.map { profile ->
            val obj = json.encodeToJsonElement(ServerProfile.serializer(), profile).jsonObject.toMutableMap()
            val token = profile.token
            if (token.isNullOrBlank()) {
                obj.remove("token")
            } else {
                obj["token"] = JsonPrimitive(TOKEN_PREFIX + cipher.encrypt(token))
            }
            JsonObject(obj)
        }
        val root = json.encodeToJsonElement(ServerSnapshot.serializer(), snapshot).jsonObject.toMutableMap()
        root["servers"] = JsonArray(servers)
        return JsonObject(root).toString()
    }

    companion object {
        const val TOKEN_PREFIX = "enc:v1:"
    }
}
