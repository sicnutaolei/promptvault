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
) {
    val isLoggedIn: Boolean get() = !token.isNullOrBlank()

    /** token 过期后按匿名处理，等用户重新登录。 */
    val hasValidToken: Boolean
        get() = isLoggedIn && (expiresAtMillis == null || expiresAtMillis > System.currentTimeMillis())

    val hostLabel: String get() = baseUrl.substringAfter("://").substringBefore("/")
}

@Serializable
data class ServerSnapshot(
    val servers: List<ServerProfile> = emptyList(),
    val activeId: String? = null,
)
