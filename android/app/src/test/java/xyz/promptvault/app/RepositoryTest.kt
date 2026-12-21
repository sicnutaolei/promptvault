package xyz.promptvault.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.promptvault.app.data.ApiException
import xyz.promptvault.app.data.AuthEvent
import xyz.promptvault.app.data.EditableImage
import xyz.promptvault.app.data.PromptDraft
import xyz.promptvault.app.data.PromptRepository
import xyz.promptvault.app.data.SavedEditorState
import xyz.promptvault.app.data.ServerSnapshot
import xyz.promptvault.app.testutil.FakePromptApi
import xyz.promptvault.app.testutil.InMemoryLocalStore
import xyz.promptvault.app.testutil.InMemoryServerStore
import xyz.promptvault.app.testutil.sampleDetail
import xyz.promptvault.app.testutil.sampleServer

/** 仓库层：401 服务器级失效与去重、不清其他服务器、HTTP 授权、PATCH 语义、本地隔离。 */
class RepositoryTest {

    private fun snapshot(vararg servers: xyz.promptvault.app.data.ServerProfile, active: String? = servers.firstOrNull()?.id) =
        ServerSnapshot(servers.toList(), active)

    @Test
    fun unauthorizedInvalidatesOnlyThatServerAndEmitsOnce() = runTest {
        val store = InMemoryServerStore(snapshot(sampleServer("A"), sampleServer("B")))
        val local = InMemoryLocalStore()
        val api = FakePromptApi()
        val gate = CompletableDeferred<Unit>()
        api.feedHandler = { _, _, _, _, _ ->
            gate.await()
            throw ApiException("UNAUTHORIZED", "未登录或登录已失效", httpStatus = 401)
        }
        val repo = PromptRepository(store, local, api)
        val events = mutableListOf<AuthEvent>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repo.authEvents.collect { events += it }
        }

        val calls = listOf(
            async { runCatching { repo.feedFor("A", "", null, null) } },
            async { runCatching { repo.feedFor("A", "", null, null) } },
        )
        runCurrent()
        gate.complete(Unit)
        val results = calls.awaitAll()

        results.forEach { r ->
            val e = r.exceptionOrNull()
            assertTrue("应为 UNAUTHORIZED：$r", e is ApiException && e.code == "UNAUTHORIZED")
        }
        val after = store.current()
        assertNull("A 的 token 应被清空", after.servers.first { it.id == "A" }.token)
        assertEquals("B 的 token 不受影响", "tok-B", after.servers.first { it.id == "B" }.token)
        assertEquals("并发 401 只广播一次", 1, events.size)
        assertEquals("A", events[0].serverId)
        assertEquals("Server A", events[0].serverName)
        collector.cancel()
    }

    @Test
    fun serverErrorAndNetworkErrorNeverClearToken() = runTest {
        val store = InMemoryServerStore(snapshot(sampleServer("A")))
        val api = FakePromptApi()
        val repo = PromptRepository(store, InMemoryLocalStore(), api)
        val events = mutableListOf<AuthEvent>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repo.authEvents.collect { events += it }
        }

        api.feedHandler = { _, _, _, _, _ -> throw ApiException("SERVER_ERROR", "服务器暂时不可用（HTTP 503）", httpStatus = 503) }
        runCatching { repo.feedFor("A", "", null, null) }.let { assertTrue(it.exceptionOrNull() is ApiException) }
        api.feedHandler = { _, _, _, _, _ -> throw ApiException("TIMEOUT", "连接服务器超时，请稍后重试") }
        runCatching { repo.feedFor("A", "", null, null) }
        api.feedHandler = { _, _, _, _, _ -> throw ApiException("BAD_RESPONSE", "服务器响应格式无法识别", httpStatus = 200) }
        runCatching { repo.feedFor("A", "", null, null) }

        assertEquals("tok-A", store.current().servers.first { it.id == "A" }.token)
        assertTrue(events.isEmpty())
        assertEquals(0, store.invalidateCalls)
        collector.cancel()
    }

    @Test
    fun wrongOldTokenDoesNotClearNewerLogin() = runTest {
        val store = InMemoryServerStore(snapshot(sampleServer("A", token = "tok-new")))
        val api = FakePromptApi()
        val repo = PromptRepository(store, InMemoryLocalStore(), api)
        // 模拟：使用旧 token 的请求返回 401，但期间用户已经重新登录换了新 token。
        val changed = store.invalidateTokenIfMatches("A", "tok-old")
        assertFalse(changed)
        assertEquals("tok-new", store.current().servers.first { it.id == "A" }.token)
        assertFalse(store.invalidateTokenIfMatches("A", null))
    }

    @Test
    fun httpServerRequiresExplicitConsentAndRemembersIt() = runTest {
        val store = InMemoryServerStore()
        val api = FakePromptApi()
        val repo = PromptRepository(store, InMemoryLocalStore(), api)

        val blocked = runCatching { repo.addServer("http://192.168.1.10:3100") }.exceptionOrNull()
        assertTrue(blocked is ApiException && blocked.code == "CLEARTEXT_BLOCKED")
        assertTrue("被阻止时不应发出任何网络探测", api.metaCalls.isEmpty())
        assertTrue(store.current().servers.isEmpty())

        val profile = repo.addServer("http://192.168.1.10:3100/", allowInsecureHttp = true)
        assertTrue(profile.allowInsecureHttp)
        assertTrue(profile.isHttp)
        assertEquals("http://192.168.1.10:3100", profile.baseUrl)
        assertEquals(listOf("http://192.168.1.10:3100" to true), api.metaCalls)
        assertEquals(profile.id, store.current().activeId)
        assertEquals(1, store.current().servers.size)

        // 同一地址再次添加：沿用已保存的 HTTP 授权，不重复要用户确认；也不会产生重复服务器。
        val again = repo.addServer("http://192.168.1.10:3100", allowInsecureHttp = false)
        assertEquals(profile.id, again.id)
        assertTrue(again.allowInsecureHttp)
        assertEquals(1, store.current().servers.size)
        assertEquals(true, api.metaCalls.last().second)
    }

    @Test
    fun httpsServerAddsWithDefaultNoInsecureFlag() = runTest {
        val store = InMemoryServerStore()
        val api = FakePromptApi()
        val repo = PromptRepository(store, InMemoryLocalStore(), api)
        val profile = repo.addServer("vault.example.test", displayName = "  我的站点  ")
        assertEquals("https://vault.example.test", profile.baseUrl)
        assertFalse(profile.allowInsecureHttp)
        assertEquals("我的站点", profile.name)
        assertEquals("1", profile.apiVersion)
        assertTrue(profile.features.contains("promptPatch"))
        assertEquals("https://vault.example.test" to false, api.metaCalls.single())
        assertNull("添加服务器不代表已登录", profile.token)
    }

    @Test
    fun incompatibleServerRejected() = runTest {
        val api = FakePromptApi().apply { metaError = ApiException("INCOMPATIBLE", "该地址不是 PromptVault 兼容服务") }
        val repo = PromptRepository(InMemoryServerStore(), InMemoryLocalStore(), api)
        val e = runCatching { repo.addServer("https://not-vault.test") }.exceptionOrNull()
        assertTrue(e is ApiException && e.code == "INCOMPATIBLE")
        assertTrue(storeEmpty(repo))
    }

    private suspend fun storeEmpty(repo: PromptRepository): Boolean = repo.servers.first().isEmpty()

    @Test
    fun connectionTestDoesNotChangeLoginState() = runTest {
        val logoutServer = sampleServer("A", token = null)
        val store = InMemoryServerStore(snapshot(logoutServer))
        val api = FakePromptApi().apply { meta = meta.copy(name = "Changed Name", apiVersion = "2", uploadMaxMb = 30) }
        val repo = PromptRepository(store, InMemoryLocalStore(), api)
        val meta = repo.testConnection("A")
        assertEquals("Changed Name", meta.name)
        assertEquals("2", meta.apiVersion)
        assertEquals(30, meta.uploadMaxMb)
        val saved = store.current().servers.single()
        assertNull("连接测试不应改变登录状态", saved.token)
        assertEquals("2", saved.apiVersion)
        assertEquals(api.meta.features, saved.features)

        api.metaError = ApiException("TIMEOUT", "连接服务器超时，请稍后重试")
        val err = runCatching { repo.testConnection("A") }.exceptionOrNull()
        assertTrue(err is ApiException && err.code == "TIMEOUT")
    }

    @Test
    fun loginStoresTokenAndLogoutClearsIt() = runTest {
        val store = InMemoryServerStore(snapshot(sampleServer("A", token = null)))
        val api = FakePromptApi()
        val repo = PromptRepository(store, InMemoryLocalStore(), api)
        val before = System.currentTimeMillis()
        val logged = repo.login("A", "  admin  ", "pw")
        assertEquals("tok-login", logged.token)
        assertEquals("admin", logged.username)
        val expires = logged.expiresAtMillis
        assertNotNull(expires)
        assertTrue(expires!! in before + 3500_000..System.currentTimeMillis() + 3700_000)
        assertEquals("admin", api.tokenCalls.single().first)

        repo.logout("A")
        val after = store.current().servers.single()
        assertNull(after.token)
        assertNull(after.expiresAt)
        assertNull(after.expiresAtMillis)
        assertFalse(after.isLoggedIn)

        api.tokenError = ApiException("UNAUTHORIZED", "用户名或密码错误", httpStatus = 401)
        val err = runCatching { repo.login("A", "admin", "bad") }.exceptionOrNull()
        assertTrue(err is ApiException && err.code == "UNAUTHORIZED")
        assertNull("登录失败不应写入 token", store.current().servers.single().token)
    }

    @Test
    fun createPromptSendsEditableFieldsAndImages() = runTest {
        val store = InMemoryServerStore(snapshot(sampleServer("A")))
        val api = FakePromptApi()
        val repo = PromptRepository(store, InMemoryLocalStore(), api)
        val draft = PromptDraft(
            title = "  标题  ",
            positive = "一只猫",
            negative = "  ",
            sourceUrl = " https://src.test/1 ",
            notes = " 备注 ",
            visibility = "private",
            tagsText = "猫, 室内，猫",
        )
        val images = listOf(
            EditableImage("c1", role = "reference", url = "u", filePath = "original/a.webp", thumbPath = "thumb/a.webp", uploadedLocally = true),
            EditableImage("c2", role = "example", url = "u2", filePath = "original/b.webp", thumbPath = "thumb/b.webp"),
        )
        repo.createPrompt("A", draft, images)

        val (serverId, req) = api.created.single()
        assertEquals("A", serverId)
        assertEquals("标题", req.title)
        assertEquals("一只猫", req.positive_prompt)
        assertNull("空负向不提交", req.negative_prompt)
        assertEquals("https://src.test/1", req.source_url)
        assertEquals(" 备注 ", req.notes)
        assertEquals("private", req.visibility)
        assertEquals(listOf("猫", "室内"), req.tags)
        assertEquals(2, req.images?.size)
        assertEquals("reference", req.images!![0].role)
        assertEquals("original/a.webp", req.images[0].filePath)
        assertEquals("thumb/b.webp", req.images[1].thumbPath)
    }

    @Test
    fun createPromptRejectsImageMissingServerReference() = runTest {
        val store = InMemoryServerStore(snapshot(sampleServer("A")))
        val api = FakePromptApi()
        val repo = PromptRepository(store, InMemoryLocalStore(), api)
        val draft = PromptDraft(title = "t", positive = "p")
        val bad = listOf(EditableImage("c1", url = "u", filePath = null, thumbPath = "thumb/a.webp"))
        val err = runCatching { repo.createPrompt("A", draft, bad) }.exceptionOrNull()
        assertTrue(err is ApiException && err.code == "VALIDATION_ERROR")
        assertTrue(api.created.isEmpty())
    }

    @Test
    fun updatePromptUsesPatchAndOnlySendsImagesWhenChanged() = runTest {
        val store = InMemoryServerStore(snapshot(sampleServer("A")))
        val api = FakePromptApi()
        val repo = PromptRepository(store, InMemoryLocalStore(), api)
        val draft = PromptDraft(title = "新标题", positive = "新内容", negative = "", sourceUrl = "", notes = "")

        repo.updatePrompt("A", 5, draft, null)
        val (_, id1, req1) = api.patched.last()
        assertEquals(5L, id1)
        assertEquals("新标题", req1.title)
        assertEquals("新内容", req1.positive_prompt)
        assertEquals("", req1.negative_prompt)
        assertNull("images=null 表示不改图片，请求体里不应带 images", req1.images)
        assertEquals("草稿整表单 PATCH：空来源链接提交空串表示清空", "", req1.source_url)

        repo.updatePrompt("A", 5, draft, emptyList())
        val req2 = api.patched.last().third
        assertEquals("清空图片时显式提交空列表", emptyList<Any>(), req2.images)

        val withImages = listOf(EditableImage("c1", role = "generated", url = "u", filePath = "original/x.webp", thumbPath = "thumb/x.webp"))
        repo.updatePrompt("A", 6, draft, withImages)
        val req3 = api.patched.last().third
        assertEquals(1, req3.images?.size)
        assertEquals("generated", req3.images!![0].role)
        assertEquals("original/x.webp", req3.images[0].filePath)
    }

    @Test
    fun writeRequiresLoginButPublicFeedDoesNot() = runTest {
        val store = InMemoryServerStore(snapshot(sampleServer("A", token = null)))
        val api = FakePromptApi()
        api.feedHandler = { _, _, _, _, _ -> listOf(xyz.promptvault.app.data.PromptSummary(1, "公开")) to null }
        val repo = PromptRepository(store, InMemoryLocalStore(), api)

        val page = repo.feedFor("A", "", null, null)
        assertEquals(1, page.items.size)

        val write = runCatching { repo.createPrompt("A", PromptDraft(title = "t", positive = "p"), emptyList()) }.exceptionOrNull()
        assertTrue(write is ApiException && write.code == "UNAUTHORIZED")
        assertTrue(api.created.isEmpty())
        val upload = runCatching { repo.uploadImage("A", java.io.File("x"), "example") {} }.exceptionOrNull()
        assertTrue(upload is ApiException && upload.code == "UNAUTHORIZED")
        assertTrue(api.uploadCalls.isEmpty())
    }

    @Test
    fun recentAndDraftAreIsolatedPerServer() = runTest {
        val store = InMemoryServerStore(snapshot(sampleServer("A"), sampleServer("B")))
        val local = InMemoryLocalStore()
        val repo = PromptRepository(store, local, FakePromptApi())

        val detailA = sampleDetail(
            id = 1,
            title = "A 的提示词",
            images = listOf(
                xyz.promptvault.app.data.PromptImage(1, "u1", "t1", role = "reference", sortOrder = 0),
                xyz.promptvault.app.data.PromptImage(2, "u2", "t2", role = "example", sortOrder = 1),
            ),
        )
        repo.addRecent("A", detailA)
        val recentA = repo.recentFlow("A").first()
        assertEquals(1, recentA.size)
        assertEquals("A 的提示词", recentA[0].title)
        assertEquals("示例图优先", "t2", recentA[0].thumbUrl)
        assertTrue("B 不应看到 A 的最近浏览", repo.recentFlow("B").first().isEmpty())

        repo.addRecent("B", sampleDetail(id = 2, title = "B 的提示词"))
        assertEquals(2L, repo.recentFlow("B").first().single().id)
        assertEquals(1L, repo.recentFlow("A").first().single().id)

        val state = SavedEditorState(draft = PromptDraft(title = "A 草稿", positive = "p"), dirty = true)
        repo.saveDraft("A", repo.draftKey(null), state)
        repo.saveDraft("A", repo.draftKey(9), SavedEditorState(draft = PromptDraft(title = "A-9 草稿")))
        assertEquals("A 草稿", repo.loadDraft("A", "new")?.draft?.title)
        assertNull("B 不应读到 A 的草稿", repo.loadDraft("B", "new"))
        assertEquals("A-9 草稿", repo.loadDraft("A", "prompt-9")?.draft?.title)

        repo.clearRecent("A")
        assertTrue(repo.recentFlow("A").first().isEmpty())
        assertEquals(1, repo.recentFlow("B").first().size)
    }

    @Test
    fun removeServerClearsItsLocalDataAndKeepsOthers() = runTest {
        val store = InMemoryServerStore(snapshot(sampleServer("A"), sampleServer("B")))
        val local = InMemoryLocalStore()
        val repo = PromptRepository(store, local, FakePromptApi())
        repo.saveDraft("A", "new", SavedEditorState(draft = PromptDraft(title = "A 草稿")))
        repo.saveDraft("B", "new", SavedEditorState(draft = PromptDraft(title = "B 草稿")))

        repo.removeServer("A")
        assertEquals(listOf("A"), local.clearedServers)
        assertEquals(1, store.current().servers.size)
        assertEquals("B", store.current().servers.single().id)
        assertEquals("B", store.current().activeId)
        assertEquals("B 草稿", repo.loadDraft("B", "new")?.draft?.title)
    }

    @Test
    fun uploadAndDeleteUploadForwardToApi() = runTest {
        val store = InMemoryServerStore(snapshot(sampleServer("A")))
        val api = FakePromptApi()
        val repo = PromptRepository(store, InMemoryLocalStore(), api)
        val file = java.nio.file.Files.createTempFile("pv", ".webp").toFile().apply { writeBytes(byteArrayOf(1)) }
        try {
            val uploaded = repo.uploadImage("A", file, "generated") {}
            assertEquals("generated", uploaded.role)
            assertEquals("original/${file.nameWithoutExtension}.webp", uploaded.filePath)
            assertEquals("A", api.uploadCalls.single().first)
            assertEquals("generated", api.uploadCalls.single().second)

            repo.deleteUpload("A", uploaded.filePath, uploaded.thumbPath)
            assertEquals("A", api.deleteUploadCalls.single().first)
            assertEquals(uploaded.filePath, api.deleteUploadCalls.single().second)
            assertEquals(uploaded.thumbPath, api.deleteUploadCalls.single().third)
        } finally {
            file.delete()
        }
    }
}
