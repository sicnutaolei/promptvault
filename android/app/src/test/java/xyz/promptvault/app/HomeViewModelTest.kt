package xyz.promptvault.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.promptvault.app.data.ApiException
import xyz.promptvault.app.data.ErrorMapper
import xyz.promptvault.app.data.PromptDraft
import xyz.promptvault.app.data.PromptRepository
import xyz.promptvault.app.data.PromptSummary
import xyz.promptvault.app.data.ServerSnapshot
import xyz.promptvault.app.data.TagCount
import xyz.promptvault.app.testutil.FakePromptApi
import xyz.promptvault.app.testutil.InMemoryLocalStore
import xyz.promptvault.app.testutil.InMemoryServerStore
import xyz.promptvault.app.testutil.runVmTest
import xyz.promptvault.app.testutil.sampleServer
import xyz.promptvault.app.ui.home.HomeViewModel

class HomeViewModelTest {

    private class Fixture(server: xyz.promptvault.app.data.ServerProfile = sampleServer("A")) {
        val store = InMemoryServerStore(ServerSnapshot(listOf(server), server.id))
        val local = InMemoryLocalStore()
        val api = FakePromptApi()
        val repo = PromptRepository(store, local, api)
    }

    @Test
    fun initialLoadPopulatesItemsTagsAndRecent() = runVmTest {
        val f = Fixture()
        f.api.feedHandler = { _, _, _, _, _ ->
            listOf(
                PromptSummary(1, "猫", listOf("猫"), "https://a.test/t1.webp", null),
                PromptSummary(2, "狗"),
            ) to "cursor-2"
        }
        f.api.tagsHandler = { listOf(TagCount("猫", 2), TagCount("狗", 1)) }
        f.local.recents["A"] = MutableStateFlow(listOf(PromptSummary(9, "最近看过")))

        val vm = HomeViewModel(f.repo)
        advanceUntilIdle()

        val s = vm.state.value
        assertEquals("A", s.serverId)
        assertEquals("Server A", s.serverName)
        assertTrue(s.hasServer)
        assertTrue(s.canWrite)
        assertFalse(s.loading)
        assertNull(s.error)
        assertEquals(listOf(1L, 2L), s.items.map { it.id })
        assertEquals("cursor-2", s.nextCursor)
        assertEquals(listOf("猫", "狗"), s.tags.map { it.name })
        assertEquals(listOf(9L), s.recent.map { it.id })

        vm.clearRecent()
        advanceUntilIdle()
        assertTrue(vm.state.value.recent.isEmpty())
    }

    @Test
    fun noServerShowsEmptyState() = runVmTest {
        val store = InMemoryServerStore()
        val repo = PromptRepository(store, InMemoryLocalStore(), FakePromptApi())
        val vm = HomeViewModel(repo)
        advanceUntilIdle()
        val s = vm.state.value
        assertFalse(s.hasServer)
        assertNull(s.serverId)
        assertTrue(s.items.isEmpty())
        assertFalse(s.loading)
    }

    @Test
    fun refreshKeepsListVisibleAndReplacesOnCompletion() = runVmTest {
        val f = Fixture()
        f.api.feedHandler = { _, _, _, _, _ -> listOf(PromptSummary(1, "旧")) to "c1" }
        val vm = HomeViewModel(f.repo)
        advanceUntilIdle()
        assertEquals(listOf(1L), vm.state.value.items.map { it.id })

        val gate = CompletableDeferred<Pair<List<PromptSummary>, String?>>()
        f.api.feedHandler = { _, _, _, _, _ -> gate.await() }
        vm.refresh()
        runCurrent()
        val during = vm.state.value
        assertTrue("刷新中应显示刷新指示", during.refreshing)
        assertFalse("下拉刷新不应清空列表或显示全屏 loading", during.loading)
        assertEquals("刷新期间旧列表保持可见", listOf(1L), during.items.map { it.id })

        gate.complete(listOf(PromptSummary(3, "新")) to null)
        advanceUntilIdle()
        val after = vm.state.value
        assertFalse(after.refreshing)
        assertNull(after.error)
        assertEquals(listOf(3L), after.items.map { it.id })
        assertNull(after.nextCursor)
    }

    @Test
    fun queryChangeDebouncesCancelsOldRequestAndShowsOnlyNewResult() = runVmTest {
        val f = Fixture()
        f.api.feedHandler = { _, query, _, _, _ ->
            when (query) {
                "x" -> CompletableDeferred<Pair<List<PromptSummary>, String?>>().await()
                "y" -> listOf(PromptSummary(2, "y 的结果")) to null
                else -> listOf(PromptSummary(1, "初始")) to null
            }
        }
        val vm = HomeViewModel(f.repo)
        advanceUntilIdle()
        assertEquals(listOf(1L), vm.state.value.items.map { it.id })

        val callsBefore = f.api.feedCalls.size
        vm.onQueryChange("x")
        advanceTimeBy(319)
        runCurrent()
        assertEquals("小于 320ms 的防抖窗口不应发请求", callsBefore, f.api.feedCalls.size)
        advanceTimeBy(2)
        runCurrent()
        assertEquals("防抖结束后发出 x 请求", callsBefore + 1, f.api.feedCalls.size)
        assertEquals("x 仍在等待时不应出现请求中的旧数据", listOf(1L), vm.state.value.items.map { it.id })

        vm.onQueryChange("y")
        advanceTimeBy(400)
        runCurrent()
        advanceUntilIdle()
        assertEquals("只展示最新关键词的结果", listOf(2L), vm.state.value.items.map { it.id })
        // 被取消的 x 请求即使之后才结束，也不会覆盖当前结果。
        assertEquals("xy", f.api.feedCalls.takeLast(2).joinToString("") { it.second })
    }

    @Test
    fun loadMoreAppendsDeduplicatedAndStopsAtEnd() = runVmTest {
        val f = Fixture()
        f.api.feedHandler = { _, _, _, cursor, _ ->
            when (cursor) {
                null -> listOf(PromptSummary(1, "一"), PromptSummary(2, "二")) to "c1"
                "c1" -> listOf(PromptSummary(2, "二"), PromptSummary(3, "三")) to null
                else -> error("unexpected cursor $cursor")
            }
        }
        val vm = HomeViewModel(f.repo)
        advanceUntilIdle()
        assertEquals("c1", vm.state.value.nextCursor)

        vm.loadMore()
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals("分页追加并去重", listOf(1L, 2L, 3L), s.items.map { it.id })
        assertNull(s.nextCursor)
        assertFalse(s.loadingMore)

        val calls = f.api.feedCalls.size
        vm.loadMore()
        advanceUntilIdle()
        assertEquals("没有游标时不再请求", calls, f.api.feedCalls.size)
    }

    @Test
    fun tagSelectLoadsFilteredAndTogglesBack() = runVmTest {
        val f = Fixture()
        f.api.feedHandler = { _, _, tag, _, _ ->
            if (tag == "猫") listOf(PromptSummary(5, "猫图")) to null
            else listOf(PromptSummary(1, "全部")) to null
        }
        val vm = HomeViewModel(f.repo)
        advanceUntilIdle()
        vm.onTagSelect("猫")
        advanceUntilIdle()
        assertEquals("猫", vm.state.value.selectedTag)
        assertEquals(listOf(5L), vm.state.value.items.map { it.id })

        vm.onTagSelect("猫")
        advanceUntilIdle()
        assertNull(vm.state.value.selectedTag)
        assertEquals(listOf(1L), vm.state.value.items.map { it.id })
    }

    @Test
    fun networkErrorShowsClassifiedMessageAndRetryRecovers() = runVmTest {
        val f = Fixture()
        f.api.feedHandler = { _, _, _, _, _ -> throw ApiException("TIMEOUT", "连接服务器超时，请稍后重试") }
        val vm = HomeViewModel(f.repo)
        advanceUntilIdle()
        assertEquals("连接服务器超时，请稍后重试", vm.state.value.error)
        assertFalse(vm.state.value.loading)
        assertTrue(vm.state.value.items.isEmpty())
        assertEquals("A", f.store.current().servers.single().id)
        assertEquals("超时不清 token", "tok-A", f.store.current().servers.single().token)

        f.api.feedHandler = { _, _, _, _, _ -> listOf(PromptSummary(7, "恢复")) to null }
        vm.refresh()
        advanceUntilIdle()
        assertEquals(listOf(7L), vm.state.value.items.map { it.id })
        assertNull(vm.state.value.error)
    }

    @Test
    fun unauthorizedClearsTokenAndShowsLoginPrompt() = runVmTest {
        val f = Fixture()
        f.api.feedHandler = { _, _, _, _, _ ->
            throw ApiException("UNAUTHORIZED", "未登录或登录已失效", httpStatus = 401)
        }
        val vm = HomeViewModel(f.repo)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals("登录已失效，请重新登录", s.error)
        assertFalse("token 已失效后不再显示可写", s.canWrite)
        assertNull(f.store.current().servers.single().token)
        assertTrue(s.items.isEmpty())
    }

    @Test
    fun switchServerResetsListAndRecent() = runVmTest {
        val f = Fixture()
        f.store.upsert(sampleServer("B"), makeActive = false)
        f.api.feedHandler = { server, _, _, _, _ ->
            if (server.id == "A") listOf(PromptSummary(1, "A 站")) to null
            else listOf(PromptSummary(2, "B 站")) to null
        }
        f.local.recents["A"] = MutableStateFlow(listOf(PromptSummary(11, "A 的最近")))
        f.local.recents["B"] = MutableStateFlow(listOf(PromptSummary(22, "B 的最近")))
        val vm = HomeViewModel(f.repo)
        advanceUntilIdle()
        assertEquals(listOf(1L), vm.state.value.items.map { it.id })
        assertEquals(listOf(11L), vm.state.value.recent.map { it.id })

        f.repo.setActive("B")
        advanceUntilIdle()
        assertEquals("B", vm.state.value.serverId)
        assertEquals(listOf(2L), vm.state.value.items.map { it.id })
        assertEquals(listOf(22L), vm.state.value.recent.map { it.id })
    }

}
