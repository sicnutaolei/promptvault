package xyz.promptvault.app

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.promptvault.app.data.ApiException
import xyz.promptvault.app.data.ErrorMapper
import xyz.promptvault.app.data.ImageRoles
import xyz.promptvault.app.data.MAX_POSITIVE_LENGTH
import xyz.promptvault.app.data.PromptDetail
import xyz.promptvault.app.data.PromptDraft
import xyz.promptvault.app.data.PromptDraftValidator
import xyz.promptvault.app.data.PromptImage
import xyz.promptvault.app.data.ServerProfile
import xyz.promptvault.app.data.ServerSnapshot
import xyz.promptvault.app.data.ServerSnapshotCodec
import xyz.promptvault.app.data.ServerUrls
import xyz.promptvault.app.data.ShareParser
import xyz.promptvault.app.data.toSummary
import xyz.promptvault.app.testutil.FakeTokenCipher
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

/** 纯 JVM 逻辑：地址规范化、分享/深链解析、错误映射、校验器、快照加密迁移。 */
class PureLogicTest {

    // ---------- ServerUrls ----------

    @Test
    fun serverUrlsNormalize() {
        assertEquals("https://example.com", ServerUrls.normalize("example.com/"))
        assertEquals("https://example.com", ServerUrls.normalize("  https://example.com/api/v1/  "))
        assertEquals("https://example.com", ServerUrls.normalize("https://example.com/api"))
        assertEquals("http://192.168.1.10:3100", ServerUrls.normalize("http://192.168.1.10:3100/"))
        assertNull(ServerUrls.normalize("   "))
        assertNull(ServerUrls.normalize("https://"))
        assertNull(ServerUrls.normalize("https:///path"))
    }

    @Test
    fun serverUrlsJoinResolvePromptPage() {
        assertEquals("https://a.test/api/v1/meta", ServerUrls.join("https://a.test/", "/api/v1/meta"))
        assertEquals("https://a.test/api/v1/meta", ServerUrls.join("https://a.test", "api/v1/meta"))
        assertEquals("https://a.test/media/x.webp", ServerUrls.resolve("https://a.test", "/media/x.webp"))
        assertEquals("https://cdn.test/x.webp", ServerUrls.resolve("https://a.test", "https://cdn.test/x.webp"))
        assertNull(ServerUrls.resolve("https://a.test", "  "))
        assertEquals("https://a.test/p/12", ServerUrls.promptPage("https://a.test", 12))
    }

    @Test
    fun sameOriginRules() {
        assertTrue(ServerUrls.sameOrigin("https://Vault.Example.com", "https://vault.example.com:443/p/5"))
        assertTrue(ServerUrls.sameOrigin("http://192.168.1.5:3000", "http://192.168.1.5:3000/api"))
        assertFalse(ServerUrls.sameOrigin("https://a.test", "http://a.test"))
        assertFalse(ServerUrls.sameOrigin("https://a.test", "https://a.test:8443"))
        assertFalse(ServerUrls.sameOrigin("https://a.test", "https://evil-a.test"))
        assertFalse(ServerUrls.sameOrigin("not a url", "https://a.test"))
    }

    // ---------- ShareParser ----------

    @Test
    fun shareParserExtractsSourceUrl() {
        assertEquals("https://a.test/p/12", ShareParser.extractSourceUrl("看看这个 https://a.test/p/12，很不错"))
        assertEquals("https://a.test/p/3", ShareParser.extractSourceUrl("line1\nhttps://a.test/p/3."))
        assertNull(ShareParser.extractSourceUrl("没有链接"))
        assertNull(ShareParser.extractSourceUrl(null))
    }

    @Test
    fun shareParserTruncate() {
        assertEquals("abc" to false, ShareParser.truncate("abc", 10))
        assertEquals("abcde" to true, ShareParser.truncate("abcdefgh", 5))
        val long = "x".repeat(MAX_POSITIVE_LENGTH + 10)
        val (text, truncated) = ShareParser.truncate(long)
        assertEquals(MAX_POSITIVE_LENGTH, text.length)
        assertTrue(truncated)
    }

    @Test
    fun shareParserPromptLink() {
        val ok = ShareParser.parsePromptLink("https://vault.example.com/p/42?ref=share")
        assertNotNull(ok)
        assertEquals("https://vault.example.com", ok!!.origin)
        assertEquals(42L, ok.promptId)

        val upper = ShareParser.parsePromptLink("HTTP://Host.Example:8080/p/7")
        assertEquals("http://host.example:8080", upper?.origin)
        assertEquals(7L, upper?.promptId)

        val explicitDefault = ShareParser.parsePromptLink("https://host.example:443/p/9")
        assertEquals("https://host.example", explicitDefault?.origin)

        val bad = listOf(
            "https://vault.example.com/api/v1/prompts/1",
            "https://vault.example.com/p/0",
            "https://vault.example.com/p/abc",
            "https://vault.example.com/p/1/extra",
            "https://vault.example.com/p/",
            "ftp://vault.example.com/p/1",
            "javascript:alert(1)",
            "not a url",
            "/p/1",
        )
        bad.forEach { assertNull("应拒绝：$it", ShareParser.parsePromptLink(it)) }
    }

    // ---------- ErrorMapper ----------

    @Test
    fun networkErrorsClassified() {
        assertEquals("DNS_ERROR", ErrorMapper.fromNetwork(UnknownHostException("x")).code)
        assertEquals("TIMEOUT", ErrorMapper.fromNetwork(SocketTimeoutException("x")).code)
        assertEquals("CONNECT_FAILED", ErrorMapper.fromNetwork(ConnectException("x")).code)
        assertEquals("TLS_ERROR", ErrorMapper.fromNetwork(SSLHandshakeException("x")).code)
        assertEquals("NETWORK", ErrorMapper.fromNetwork(java.io.IOException("x")).code)
        assertEquals("无法解析服务器地址，请检查地址或网络", ErrorMapper.fromNetwork(UnknownHostException("x")).message)
    }

    @Test
    fun userMessages() {
        assertEquals(
            "登录已失效，请重新登录",
            ErrorMapper.userMessage(ApiException("UNAUTHORIZED", "未登录或登录已失效", httpStatus = 401)),
        )
        assertEquals(
            "用户名或密码错误",
            ErrorMapper.userMessage(ApiException("UNAUTHORIZED", "用户名或密码错误", httpStatus = 401)),
        )
        assertEquals(
            "操作过于频繁，请 7 秒后再试",
            ErrorMapper.userMessage(ApiException("RATE_LIMITED", "slow down", httpStatus = 429, retryAfterSeconds = 7)),
        )
        assertEquals("没有权限执行此操作", ErrorMapper.userMessage(ApiException("FORBIDDEN", "forbidden", httpStatus = 403)))
        assertEquals("连接服务器超时，请稍后重试", ErrorMapper.userMessage(SocketTimeoutException()))
        assertEquals("操作失败，请重试", ErrorMapper.userMessage(IllegalStateException("boom")))
    }

    // ---------- 草稿校验与模型 ----------

    @Test
    fun validatorMatchesServerRules() {
        val errors = PromptDraftValidator.validate(PromptDraft(title = "  ", positive = "", visibility = "weird", tagsText = "a,b"))
        assertTrue(errors.containsKey("title"))
        assertTrue(errors.containsKey("positive_prompt"))
        assertTrue(errors.containsKey("visibility"))
        assertEquals(setOf("title", "positive_prompt", "visibility"), errors.keys)

        val tooLong = PromptDraft(
            title = "t",
            positive = "p",
            negative = "n".repeat(MAX_POSITIVE_LENGTH + 1),
            notes = "x".repeat(8001),
            tagsText = (1..51).joinToString(",") { "t$it" },
        )
        val e2 = PromptDraftValidator.validate(tooLong)
        assertEquals(setOf("negative_prompt", "notes", "tags"), e2.keys)

        assertTrue(PromptDraftValidator.validate(PromptDraft(title = "t", positive = "p")).isEmpty())
    }

    @Test
    fun draftTagsSplitAndDedup() {
        val draft = PromptDraft(tagsText = " 猫, 狗，猫 ,,  风景 ")
        assertEquals(listOf("猫", "狗", "风景"), draft.tags())
    }

    @Test
    fun imageRolesCycle() {
        assertEquals(ImageRoles.REFERENCE, ImageRoles.next(ImageRoles.EXAMPLE))
        assertEquals(ImageRoles.GENERATED, ImageRoles.next(ImageRoles.REFERENCE))
        assertEquals(ImageRoles.EXAMPLE, ImageRoles.next(ImageRoles.GENERATED))
        assertEquals("示例图", ImageRoles.label(ImageRoles.EXAMPLE))
        assertEquals("参考图", ImageRoles.label(ImageRoles.REFERENCE))
        assertEquals("生成结果", ImageRoles.label(ImageRoles.GENERATED))
    }

    @Test
    fun detailToSummaryPicksThumbByRoleAndOrder() {
        val detail: PromptDetail = xyz.promptvault.app.testutil.sampleDetail(
            id = 3,
            images = listOf(
                PromptImage(id = 1, url = "u1", thumbUrl = "t1", role = ImageRoles.REFERENCE, sortOrder = 2),
                PromptImage(id = 2, url = "u2", thumbUrl = "t2", role = ImageRoles.GENERATED, sortOrder = 0),
                PromptImage(id = 3, url = "u3", thumbUrl = "t3", role = ImageRoles.EXAMPLE, sortOrder = 5),
            ),
        )
        val summary = detail.toSummary()
        assertEquals("t3", summary.thumbUrl)
        assertEquals("Prompt 3", summary.title)
        assertNull(detail.copy(images = emptyList()).toSummary().thumbUrl)
    }

    // ---------- ServerSnapshotCodec ----------

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    @Test
    fun codecEncryptsTokensOnEncodeAndRoundTrips() {
        val cipher = FakeTokenCipher()
        val codec = ServerSnapshotCodec(json, cipher)
        val snapshot = ServerSnapshot(
            servers = listOf(
                ServerProfile(id = "a", baseUrl = "https://a.test", name = "A", token = "secret-a"),
                ServerProfile(id = "b", baseUrl = "https://b.test", name = "B", token = null),
            ),
            activeId = "a",
        )
        val encoded = codec.encode(snapshot)
        assertFalse(encoded.contains("secret-a"))
        assertTrue(encoded.contains(ServerSnapshotCodec.TOKEN_PREFIX + cipher.encrypt("secret-a")))
        assertFalse(encoded.contains("enc:v1:\"\""))

        val decoded = codec.decode(encoded)
        assertFalse(decoded.needsMigration)
        assertEquals("secret-a", decoded.snapshot.servers[0].token)
        assertNull(decoded.snapshot.servers[1].token)
        assertEquals("a", decoded.snapshot.activeId)
    }

    @Test
    fun codecMigratesLegacyPlaintextAndLegacyHttp() {
        val codec = ServerSnapshotCodec(json, FakeTokenCipher())
        val raw = """
            {"servers":[
              {"id":"nas","baseUrl":"http://192.168.1.5:3000","name":"NAS","token":"plain-1"},
              {"id":"cloud","baseUrl":"https://cloud.test","name":"Cloud","token":"plain-2"}
            ],"activeId":"nas"}
        """.trimIndent()
        val decoded = codec.decode(raw)
        assertTrue(decoded.needsMigration)
        val nas = decoded.snapshot.servers.first { it.id == "nas" }
        val cloud = decoded.snapshot.servers.first { it.id == "cloud" }
        assertEquals("plain-1", nas.token)
        assertTrue("旧 http 服务器迁移后保持可用", nas.allowInsecureHttp)
        assertEquals("plain-2", cloud.token)
        assertFalse(cloud.allowInsecureHttp)
    }

    @Test
    fun codecClearsOnlyCorruptedServerToken() {
        val codec = ServerSnapshotCodec(json, FakeTokenCipher())
        val encoded = codec.encode(
            ServerSnapshot(
                servers = listOf(
                    ServerProfile(id = "a", baseUrl = "https://a.test", name = "A", token = "ta"),
                    ServerProfile(id = "b", baseUrl = "https://b.test", name = "B", token = "tb"),
                ),
                activeId = "b",
            ),
        )
        // 破坏 a 的密文，b 保持完整。
        val broken = encoded.replace(FakeTokenCipher().encrypt("ta"), "not-a-valid-ciphertext")
        val decoded = codec.decode(broken)
        assertTrue(decoded.needsMigration)
        assertNull(decoded.snapshot.servers.first { it.id == "a" }.token)
        assertEquals("tb", decoded.snapshot.servers.first { it.id == "b" }.token)
        assertEquals(2, decoded.snapshot.servers.size)

        val failingCipher = FakeTokenCipher().apply { failDecrypt = true }
        val failingCodec = ServerSnapshotCodec(json, failingCipher)
        val decoded2 = failingCodec.decode(encoded)
        assertTrue(decoded2.needsMigration)
        assertTrue(decoded2.snapshot.servers.all { it.token == null })
    }

    @Test
    fun serverProfileDerivedFlags() {
        val httpOld = ServerProfile(
            id = "x",
            baseUrl = "http://192.168.1.5:3000",
            name = "NAS",
            token = "t",
            allowInsecureHttp = true,
            expiresAtMillis = 1L,
        )
        assertTrue(httpOld.isHttp)
        assertTrue(httpOld.isLoggedIn)
        assertTrue(httpOld.hasValidToken)
        assertTrue("本地过期时间仅展示，不清 token", httpOld.isLocallyExpired)
        assertEquals("192.168.1.5:3000", httpOld.hostLabel)
        assertFalse(sampleHttps().isHttp)
        assertFalse(sampleHttps().isLocallyExpired)
    }

    private fun sampleHttps() = ServerProfile(id = "h", baseUrl = "https://h.test", name = "H", token = null)
}
