package xyz.promptvault.app.data

import kotlinx.serialization.Serializable

/**
 * 一台已保存的兼容服务器。
 * baseUrl 统一规范成站点根（不带结尾斜杠、不带 /api/v1），接口路径由 [RemoteApi] 拼。
 */
@Serializable
data class ServerProfile(
    val id: String,
    val baseUrl: String,
    val name: String,
    val token: String? = null,
    val username: String? = null,
    val expiresAt: String? = null,
    val expiresAtMillis: Long? = null,
    val apiVersion: String? = null,
    val features: List<String> = emptyList(),
    /**
     * 是否允许对该服务器使用明文 HTTP。
     * 新服务器默认 false，必须由用户在添加时显式确认风险；旧版本已有的 http 服务器在迁移时置 true。
     */
    val allowInsecureHttp: Boolean = false,
) {
    /** 只要本地存有 token 就视为“已登录”；是否真实有效一律以服务端 401 为准，不拿本地时钟提前下线。 */
    val isLoggedIn: Boolean get() = !token.isNullOrBlank()

    /** 兼容旧调用点；语义已统一为“持有 token”。 */
    val hasValidToken: Boolean get() = isLoggedIn

    val isHttp: Boolean get() = baseUrl.startsWith("http://", ignoreCase = true)

    /** 本地记录的过期时间仅用于展示提示，不参与是否发送 token 的判断。 */
    val isLocallyExpired: Boolean
        get() = isLoggedIn && expiresAtMillis != null && expiresAtMillis <= System.currentTimeMillis()

    val hostLabel: String get() = baseUrl.substringAfter("://").substringBefore("/")
}

@Serializable
data class ServerSnapshot(
    val servers: List<ServerProfile> = emptyList(),
    val activeId: String? = null,
)
