package xyz.promptvault.app

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import xyz.promptvault.app.data.ApiException
import xyz.promptvault.app.data.PromptPatchRequest
import xyz.promptvault.app.data.RemoteApi
import xyz.promptvault.app.data.ServerProfile
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** 用 OkHttp MockWebServer 起本地桩服务，验证真实 OkHttp 请求/响应、错误码映射与明文策略。 */
class RemoteApiTest {

    private data class Resp(val code: Int, val body: String, val headers: Map<String, String> = emptyMap())

    private fun toMock(resp: Resp): MockResponse = MockResponse()
        .setResponseCode(resp.code)
        .addHeader("Content-Type", "application/json")
        .apply { resp.headers.forEach { (k, v) -> addHeader(k, v) } }
        .setBody(resp.body)

    private fun withServer(handler: (RecordedRequest) -> Resp, block: suspend (String, MockWebServer) -> Unit) {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = toMock(handler(request))
        }
        server.start()
        val base = server.url("/").toString().trimEnd('/')
        try {
            runBlocking { block(base, server) }
        } finally {
            server.shutdown()
        }
    }

    private fun server(baseUrl: String, token: String = "tok-1", allowHttp: Boolean = true) =
        ServerProfile(id = "s", baseUrl = baseUrl, name = "Stub", token = token, allowInsecureHttp = allowHttp)

    @Test
    fun cleartextBlockedBeforeAnyRequest() = runBlocking {
        val hits = AtomicInteger(0)
        withServer({ hits.incrementAndGet(); Resp(200, "{}") }, { base, server ->
            try {
                RemoteApi().feed(server(base, allowHttp = false), "", null, null, 24)
                fail("未授权 HTTP 应被阻止")
            } catch (e: ApiException) {
                assertEquals("CLEARTEXT_BLOCKED", e.code)
            }
            assertEquals(0, hits.get())
            assertEquals(0, server.requestCount)
        })
    }

    @Test
    fun metaParsesFieldsAndRejectsIncompatible() = runBlocking {
        val metaJson = """
            {"ok":true,"api":{"version":1},"site":{"name":"NAS Vault","url":"https://nas.test"},
             "auth":{"modes":["bearer"],"tokenTtlSeconds":604800},
             "features":{"promptPatch":true,"v1Uploads":true,"legacy":false,"v1Collections":true},
             "limits":{"pageSize":24,"maxPageSize":60,"uploadMaxMb":20}}
        """.trimIndent()
        withServer({ Resp(200, metaJson) }, { base, _ ->
            val meta = RemoteApi().fetchMeta(base, allowInsecureHttp = true)
            assertEquals("NAS Vault", meta.name)
            assertEquals("1", meta.apiVersion)
            assertEquals(listOf("promptPatch", "v1Uploads", "v1Collections"), meta.features)
            assertEquals(20, meta.uploadMaxMb)
            assertEquals(24, meta.pageSize)
            assertEquals(listOf("bearer"), meta.authModes)
        })
        withServer({ Resp(404, "<html>not found</html>") }, { base, _ ->
            try {
                RemoteApi().fetchMeta(base, true)
                fail("404 应判为不兼容")
            } catch (e: ApiException) {
                assertEquals("INCOMPATIBLE", e.code)
            }
        })
        withServer({ Resp(200, "{\"ok\":true}") }, { base, _ ->
            try {
                RemoteApi().fetchMeta(base, true)
                fail("缺少 api.version 应判为不兼容")
            } catch (e: ApiException) {
                assertEquals("INCOMPATIBLE", e.code)
            }
        })
    }

    @Test
    fun errorCodeMappingAndAuthHeader() = runBlocking {
        val lastAuth = AtomicReference<String?>()
        val response = AtomicReference<Resp>(Resp(200, "{}"))
        withServer({ req ->
            lastAuth.set(req.getHeader("Authorization"))
            response.get()
        }, { base, _ ->
            val api = RemoteApi()
            val srv = server(base)

            fun expect(code: String, status: Int, block: suspend () -> Unit) {
                try {
                    runBlocking { block() }
                    fail("应抛出 $code")
                } catch (e: ApiException) {
                    assertEquals(code, e.code)
                    assertEquals(status, e.httpStatus)
                }
            }

            response.set(Resp(401, "{\"ok\":false,\"error\":\"未登录或登录已失效\"}"))
            try {
                api.tags(srv)
                fail()
            } catch (e: ApiException) {
                assertEquals("UNAUTHORIZED", e.code)
                assertEquals("未登录或登录已失效", e.message)
                assertEquals(401, e.httpStatus)
            }
            assertEquals("Bearer tok-1", lastAuth.get())

            response.set(Resp(403, "{\"ok\":false,\"error\":\"禁止跨站请求\"}"))
            expect("FORBIDDEN", 403) { api.tags(srv) }

            response.set(Resp(404, "{\"ok\":false,\"error\":\"提示词不存在\"}"))
            expect("NOT_FOUND", 404) { api.tags(srv) }

            response.set(Resp(409, "{\"ok\":false,\"error\":\"图片正在被使用\"}"))
            expect("CONFLICT", 409) { api.tags(srv) }

            response.set(Resp(413, "{\"ok\":false,\"error\":\"图片不能超过 10 MB\"}"))
            expect("PAYLOAD_TOO_LARGE", 413) { api.tags(srv) }

            response.set(Resp(429, "{\"ok\":false,\"error\":\"请求过于频繁\"}", mapOf("Retry-After" to "7")))
            try {
                api.tags(srv)
                fail()
            } catch (e: ApiException) {
                assertEquals("RATE_LIMITED", e.code)
                assertEquals(7L, e.retryAfterSeconds)
            }

            response.set(Resp(503, "oops"))
            try {
                api.tags(srv)
                fail()
            } catch (e: ApiException) {
                assertEquals("SERVER_ERROR", e.code)
                assertEquals(503, e.httpStatus)
                assertTrue(e.message.contains("503"))
            }

            response.set(Resp(200, "not-json"))
            expect("BAD_RESPONSE", 200) { api.tags(srv) }

            response.set(Resp(200, "{\"ok\":true,\"items\":[{\"name\":\"猫\",\"count\":3}]}"))
            val tags = api.tags(srv)
            assertEquals("猫", tags[0].name)
            assertEquals(3, tags[0].count)

            response.set(Resp(400, "{\"ok\":false,\"error\":\"校验失败\",\"fields\":{\"title\":[\"标题必填\"]}}"))
            try {
                api.patchPrompt(srv, 1, PromptPatchRequest(title = ""))
                fail()
            } catch (e: ApiException) {
                assertEquals("VALIDATION_ERROR", e.code)
                assertEquals(400, e.httpStatus)
                assertEquals(listOf("标题必填"), e.fields["title"])
            }
        })
    }

    @Test
    fun feedAndDetailResolveUrlsAndPatchSendsPartialBody() = runBlocking {
        val capturedQuery = AtomicReference<String>()
        val patchMethod = AtomicReference<String>()
        val patchBody = AtomicReference<String>()
        val patchAuth = AtomicReference<String?>()
        val feedJson = """
            {"ok":true,"items":[
              {"id":1,"title":"","tags":["猫"],"thumbUrl":"/media/thumb/a.webp","updatedAt":"2026-01-01T00:00:00Z"}
            ],"nextCursor":"cursor-2"}
        """.trimIndent()
        val detailJson = """
            {"ok":true,"prompt":{"id":5,"title":"新标题","type":"img2img","positivePrompt":"一只猫","negativePrompt":"模糊",
             "model":"sd-xl","sampler":"euler","steps":28,"cfgScale":7.5,"seed":"99","width":1024,"height":768,"lora":"l1",
             "sourceUrl":"https://src.test/1","notes":"备注","visibility":"private","tags":["猫","室内"],"updatedAt":"2026-02-02T00:00:00Z",
             "images":[
               {"id":1,"role":"reference","url":"/media/original/b.webp","thumbUrl":"/media/thumb/b.webp","filePath":"original/b.webp","thumbPath":"thumb/b.webp","sortOrder":1},
               {"id":2,"role":"example","url":"/media/original/a.webp","thumbUrl":"/media/thumb/a.webp","filePath":"original/a.webp","thumbPath":"thumb/a.webp","sortOrder":0}
             ]}}
        """.trimIndent()
        withServer({ req ->
            val path = req.requestUrl?.encodedPath ?: req.path.orEmpty().substringBefore('?')
            when {
                req.method == "GET" && path == "/api/v1/prompts" -> {
                    capturedQuery.set(req.requestUrl?.encodedQuery)
                    Resp(200, feedJson)
                }

                req.method == "GET" && path == "/api/v1/prompts/5" -> Resp(200, detailJson)

                req.method == "PATCH" -> {
                    patchMethod.set(req.method)
                    patchAuth.set(req.getHeader("Authorization"))
                    patchBody.set(req.body.clone().readUtf8())
                    Resp(200, detailJson)
                }

                else -> Resp(404, "{\"ok\":false,\"error\":\"not found\"}")
            }
        }, { base, _ ->
            val api = RemoteApi()
            val srv = server(base)
            val page = api.feed(srv, "猫 提示词", "tag1", "c1", 10)
            val q = capturedQuery.get() ?: ""
            assertTrue("query=$q", q.contains("limit=10"))
            assertTrue("query=$q", q.contains("tag=tag1"))
            assertTrue("query=$q", q.contains("cursor=c1"))
            assertTrue("query=$q", q.contains("q="))
            assertEquals(1, page.items.size)
            assertEquals("未命名", page.items[0].title)
            assertEquals("$base/media/thumb/a.webp", page.items[0].thumbUrl)
            assertEquals("cursor-2", page.nextCursor)

            val detail = api.detail(srv, 5)
            assertEquals("img2img", detail.type)
            assertEquals("一只猫", detail.positive)
            assertEquals("模糊", detail.negative)
            assertEquals("sd-xl", detail.model)
            assertEquals("1024 × 768", detail.sizeLabel)
            assertEquals(2, detail.images.size)
            assertEquals("example", detail.images[0].role)
            assertEquals("$base/media/original/a.webp", detail.images[0].url)
            assertEquals("$base/media/thumb/a.webp", detail.images[0].thumbUrl)
            assertEquals("original/a.webp", detail.images[0].filePath)
            assertEquals("thumb/a.webp", detail.images[0].thumbPath)
            assertEquals("reference", detail.images[1].role)

            val patched = api.patchPrompt(srv, 5, PromptPatchRequest(title = "新标题", tags = listOf("猫")))
            assertEquals("PATCH", patchMethod.get())
            assertEquals("Bearer tok-1", patchAuth.get())
            val body = patchBody.get() ?: ""
            assertTrue("body=$body", body.contains("\"title\":\"新标题\""))
            assertTrue("body=$body", body.contains("\"tags\":[\"猫\"]"))
            assertFalse("未编辑字段不应出现在 PATCH 请求体", body.contains("model"))
            assertFalse("未改图片时不应提交 images", body.contains("images"))
            assertEquals("新标题", patched.title)
        })
    }

    @Test
    fun uploadUsesMultipartProgressAndDeleteUploadSendsPaths() = runBlocking {
        val uploadMethod = AtomicReference<String>()
        val uploadContentType = AtomicReference<String>()
        val uploadBody = AtomicReference<String>()
        val uploadAuth = AtomicReference<String?>()
        val deleteBody = AtomicReference<String>()
        val deleteMethod = AtomicReference<String>()
        withServer({ req ->
            when (req.requestUrl?.encodedPath) {
                "/api/v1/uploads" -> {
                    if (req.method == "POST") {
                        uploadMethod.set(req.method)
                        uploadContentType.set(req.getHeader("Content-Type"))
                        uploadAuth.set(req.getHeader("Authorization"))
                        // 请求体含二进制 WebP 字节，用 ISO-8859-1 逐字节无损保存后再查 ASCII 片段。
                        uploadBody.set(String(req.body.clone().readByteArray(), Charsets.ISO_8859_1))
                        Resp(
                            201,
                            """{"ok":true,"upload":{"role":"reference","filePath":"original/x.webp","thumbPath":"thumb/x.webp","url":"/media/original/x.webp","thumbUrl":"/media/thumb/x.webp"},"limits":{"uploadMaxMb":10}}""",
                        )
                    } else {
                        deleteMethod.set(req.method)
                        deleteBody.set(req.body.clone().readUtf8())
                        Resp(200, "{\"ok\":true,\"deleted\":true}")
                    }
                }

                else -> Resp(404, "{}")
            }
        }, { base, _ ->
            val api = RemoteApi()
            val srv = server(base)
            val file = Files.createTempFile("pv-upload", ".webp").toFile().apply { writeBytes(ByteArray(4096) { 7 }) }
            try {
                val progress = mutableListOf<Float>()
                val uploaded = api.uploadImage(srv, file, "photo.webp", "image/webp", "reference") { progress += it }
                assertEquals("POST", uploadMethod.get())
                assertTrue(uploadContentType.get()!!.startsWith("multipart/form-data"))
                assertEquals("Bearer tok-1", uploadAuth.get())
                val body = uploadBody.get() ?: ""
                assertTrue(body.contains("name=\"role\""))
                assertTrue(body.contains("reference"))
                assertTrue(body.contains("name=\"file\"; filename=\"photo.webp\""))
                assertEquals("original/x.webp", uploaded.filePath)
                assertEquals("thumb/x.webp", uploaded.thumbPath)
                assertEquals("$base/media/original/x.webp", uploaded.url)
                assertEquals("$base/media/thumb/x.webp", uploaded.thumbUrl)
                assertEquals("reference", uploaded.role)
                assertTrue(progress.isNotEmpty())
                assertEquals(1f, progress.last())

                api.deleteUpload(srv, "original/x.webp", "thumb/x.webp")
                assertEquals("DELETE", deleteMethod.get())
                assertTrue(deleteBody.get().contains("\"filePath\":\"original/x.webp\""))
                assertTrue(deleteBody.get().contains("\"thumbPath\":\"thumb/x.webp\""))
            } finally {
                file.delete()
            }
        })
    }

    @Test
    fun collectionsEndpointsDecodeAndEncode() = runBlocking {
        val requestLog = mutableListOf<String>()
        withServer({ req ->
            val path = req.requestUrl?.encodedPath ?: ""
            val body = if (req.method == "GET" || req.method == "DELETE") "" else req.body.clone().readUtf8()
            requestLog += "${req.method} $path $body"
            when {
                req.method == "GET" && path == "/api/v1/collections" -> Resp(
                    200,
                    """{"ok":true,"items":[{"id":1,"name":"猫图","slug":"cats","description":"可爱","isPublic":true,"coverPath":"original/c.webp","coverThumbPath":"thumb/c.webp","coverUrl":"/media/original/c.webp","coverThumbUrl":"/media/thumb/c.webp","promptCount":2,"sortOrder":0,"createdAt":"2026-01-01","updatedAt":"2026-01-02"}]}""",
                )

                req.method == "GET" && path == "/api/v1/collections/1" -> Resp(
                    200,
                    """{"ok":true,"collection":{"id":1,"name":"猫图","slug":"cats","isPublic":false,"promptCount":2},"promptIds":[10,11]}""",
                )

                req.method == "POST" && path == "/api/v1/collections" -> Resp(
                    201,
                    """{"ok":true,"collection":{"id":9,"name":"新收藏夹","slug":"new","isPublic":true,"promptCount":0}}""",
                )

                req.method == "PATCH" && path == "/api/v1/collections/9" -> Resp(
                    200,
                    """{"ok":true,"collection":{"id":9,"name":"改名","slug":"new","isPublic":false,"coverPath":"original/x.webp","coverThumbPath":"thumb/x.webp","coverUrl":"/media/original/x.webp","coverThumbUrl":"/media/thumb/x.webp","promptCount":0}}""",
                )

                req.method == "POST" && path == "/api/v1/collections/9/prompts" -> Resp(200, "{\"ok\":true,\"promptIds\":[5,6]}")

                req.method == "DELETE" && path == "/api/v1/collections/9/prompts/5" -> Resp(200, "{\"ok\":true,\"promptIds\":[6]}")

                req.method == "DELETE" && path == "/api/v1/collections/9" -> Resp(200, "{\"ok\":true,\"deletedId\":9}")

                else -> Resp(404, "{\"ok\":false,\"error\":\"not found\"}")
            }
        }, { base, _ ->
            val api = RemoteApi()
            val srv = server(base)
            val list = api.listCollections(srv)
            assertEquals(1, list.size)
            assertEquals("$base/media/thumb/c.webp", list[0].coverThumbUrl)
            assertEquals("$base/media/original/c.webp", list[0].coverUrl)
            assertEquals(2, list[0].promptCount)

            val detail = api.collectionDetail(srv, 1)
            assertEquals(listOf(10L, 11L), detail.promptIds)
            assertFalse(detail.collection.isPublic)

            val created = api.createCollection(srv, "新收藏夹", "描述", true)
            assertEquals(9L, created.id)

            val updated = api.updateCollection(
                srv, 9, "改名", "", false,
                coverPath = "original/x.webp", coverThumbPath = "thumb/x.webp", clearCover = false,
            )
            assertEquals("original/x.webp", updated.coverPath)

            assertEquals(listOf(5L, 6L), api.addPromptToCollection(srv, 9, 5))
            assertEquals(listOf(6L), api.removePromptFromCollection(srv, 9, 5))
            api.deleteCollection(srv, 9)

            assertTrue(requestLog.any { it.startsWith("POST /api/v1/collections ") && it.contains("\"name\":\"新收藏夹\"") && it.contains("\"is_public\":true") })
            val patch = requestLog.first { it.startsWith("PATCH /api/v1/collections/9 ") }
            assertTrue(patch.contains("\"cover_path\":\"original/x.webp\""))
            assertTrue(patch.contains("\"cover_thumb_path\":\"thumb/x.webp\""))
            assertFalse(patch.contains("cover_path\":null"))
            assertTrue(requestLog.any { it.startsWith("POST /api/v1/collections/9/prompts ") && it.contains("\"promptId\":5") })
        })
    }

    @Test
    fun clearCoverSendsExplicitNulls() = runBlocking {
        val patchBody = AtomicReference<String>()
        withServer({ req ->
            patchBody.set(req.body.clone().readUtf8())
            Resp(200, """{"ok":true,"collection":{"id":3,"name":"x","slug":"x","isPublic":true,"promptCount":0}}""")
        }, { base, _ ->
            RemoteApi().updateCollection(server(base), 3, "x", null, true, coverPath = null, coverThumbPath = null, clearCover = true)
            val body = patchBody.get() ?: ""
            assertTrue(body.contains("\"cover_path\":null"))
            assertTrue(body.contains("\"cover_thumb_path\":null"))
        })
    }

    @Test
    fun unreachableServerMapsToNetworkException() = runBlocking {
        // 先起一个服务拿到端口再停掉，确保该端口上没有监听。
        val server = MockWebServer()
        server.start()
        val port = server.port
        server.shutdown()
        val api = RemoteApi()
        try {
            api.fetchMeta("http://127.0.0.1:$port", allowInsecureHttp = true)
            fail("连接已关闭端口应失败")
        } catch (e: ApiException) {
            assertTrue("实际=${e.code}", e.code in setOf("CONNECT_FAILED", "NETWORK", "TIMEOUT"))
            assertFalse(e.message.contains("tok-"))
        }
    }
}
