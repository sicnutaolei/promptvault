package xyz.promptvault.app.data

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * 统一业务/网络异常。code 是稳定分类；message 是可直接给用户看的简洁中文，不携带请求头或 token。
 * fields 仅来自服务端 400 的字段级错误。
 */
class ApiException(
    val code: String,
    override val message: String,
    val fields: Map<String, List<String>> = emptyMap(),
    val httpStatus: Int? = null,
    val retryAfterSeconds: Long? = null,
) : Exception(message)

/** 把底层异常/业务错误翻译成用户可读文案；技术细节只保留在 code 中供逻辑分支与测试断言。 */
object ErrorMapper {

    fun fromNetwork(error: IOException): ApiException = when (error) {
        is UnknownHostException -> ApiException("DNS_ERROR", "无法解析服务器地址，请检查地址或网络")
        is SocketTimeoutException -> ApiException("TIMEOUT", "连接服务器超时，请稍后重试")
        is ConnectException -> ApiException("CONNECT_FAILED", "无法连接服务器，请检查地址和端口")
        is SSLException -> ApiException("TLS_ERROR", "安全连接失败，请检查服务器的 HTTPS 证书")
        else -> ApiException("NETWORK", "网络不可用，请检查网络连接")
    }

    fun userMessage(error: Throwable): String = when (error) {
        is ApiException -> when (error.code) {
            "NETWORK", "DNS_ERROR", "TIMEOUT", "CONNECT_FAILED", "TLS_ERROR",
            "SERVER_ERROR", "BAD_RESPONSE", "CLEARTEXT_BLOCKED", "BAD_URL",
            "IMAGE_ERROR", "TOKEN_STORAGE", "INCOMPATIBLE" -> error.message
            "UNAUTHORIZED" -> if (error.message.contains("密码") || error.message.contains("用户名")) {
                error.message
            } else {
                "登录已失效，请重新登录"
            }
            "RATE_LIMITED" -> error.retryAfterSeconds?.let { "操作过于频繁，请 ${it} 秒后再试" }
                ?: "操作过于频繁，请稍后再试"
            "FORBIDDEN" -> "没有权限执行此操作"
            else -> error.message.ifBlank { "操作失败，请重试" }
        }
        is IOException -> fromNetwork(error).message
        else -> "操作失败，请重试"
    }
}
