package xyz.promptvault.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.promptvault.app.data.ApiException
import xyz.promptvault.app.data.ImageRoles
import xyz.promptvault.app.data.ImageWriteDto
import xyz.promptvault.app.data.IncomingIntent
import xyz.promptvault.app.data.PendingUpload
import xyz.promptvault.app.data.PromptDraft
import xyz.promptvault.app.data.PromptImage
import xyz.promptvault.app.data.PromptRepository
import xyz.promptvault.app.data.SavedEditorState
import xyz.promptvault.app.data.ServerProfile
import xyz.promptvault.app.data.ServerSnapshot
import xyz.promptvault.app.data.UploadedImage
import xyz.promptvault.app.testutil.FakeImageStore
import xyz.promptvault.app.testutil.FakePromptApi
import xyz.promptvault.app.testutil.InMemoryLocalStore
import xyz.promptvault.app.testutil.InMemoryServerStore
import xyz.promptvault.app.testutil.runVmTest
import xyz.promptvault.app.testutil.sampleDetail
import xyz.promptvault.app.testutil.sampleServer
import xyz.promptvault.app.ui.editor.EditorViewModel
import java.io.File
import java.nio.file.Files

class EditorViewModelTest {

    private class Fixture(server: ServerProfile = sampleServer("A")) {
        val store = InMemoryServerStore(ServerSnapshot(listOf(server), server.id))
        val local = InMemoryLocalStore()
        val api = FakePromptApi()
        val imageStore = FakeImageStore()
        val repo = PromptRepository(store, local, api)

        // 用独立的 Unconfined scope 立即落盘：coroutines-test 的 backgroundScope 不会执行从
        // UnconfinedTestDispatcher 里再 launch 的后台任务，会导致草稿断言依赖调度器实现细节。
        private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

        fun editor(
            @Suppress("UNUSED_PARAMETER") scope: CoroutineScope,
            promptId: Long? = null,
            share: IncomingIntent.Share? = null,
        ): EditorViewModel = EditorViewModel(repo, imageStore, "A", promptId, share, persistScope)
    }

    private fun tempFile(name: String = "shared.webp"): File =
        Files.createTempFile("pv-src", name).toFile().apply {
            writeBytes(ByteArray(64) { 1 })
            deleteOnExit()
        }

    private fun uploaded(file: File, role: String = ImageRoles.EXAMPLE): UploadedImage {
        val base = file.nameWithoutExtension
        return UploadedImage(role, "original/$base.webp", "thumb/$base.webp", "https://srv.test/o/$base.webp", "https://srv.test/t/$base.webp")
    }

    @Test
    fun newPromptSaveSuccessClearsDraft() = runVmTest {
        val f = Fixture()
        f.api.createHandler = { _, req -> sampleDetail(101, title = req.title, positive = req.positive_prompt) }
        val vm = f.editor(backgroundScope)
        advanceUntilIdle()
        assertTrue(vm.state.value.editableReady)
        assertFalse(vm.state.value.loading)

        vm.update { it.copy(title = "新标题", positive = "一只猫", tagsText = "猫, 室内，猫") }
        vm.persistDraftNow()
        advanceUntilIdle()
        assertTrue("编辑后写入本地草稿", f.local.drafts.containsKey("A|new"))
        assertEquals("新标题", f.local.drafts["A|new"]?.draft?.title)

        vm.save()
        advanceUntilIdle()
        val s = vm.state.value
        assertTrue(s.saved)
        assertEquals(101L, s.savedId)
        assertFalse(s.submitting)
        val req = f.api.created.single().second
        assertEquals("新标题", req.title)
        assertEquals("一只猫", req.positive_prompt)
        assertEquals(listOf("猫", "室内"), req.tags)
        assertFalse("保存成功后清除草稿", f.local.drafts.containsKey("A|new"))
    }

    @Test
    fun validationBlocksSaveBeforeNetwork() = runVmTest {
        val f = Fixture()
        val vm = f.editor(backgroundScope)
        advanceUntilIdle()
        vm.update { it.copy(title = "   ", positive = "", visibility = "weird") }
        vm.save()
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(setOf("title", "positive_prompt", "visibility"), s.fieldErrors.keys)
        assertEquals("标题必填", s.error)
        assertFalse(s.submitting)
        assertTrue(f.api.created.isEmpty())
    }

    @Test
    fun saveFailureKeepsDraftAndMapsFieldErrors() = runVmTest {
        val f = Fixture()
        f.api.createHandler = { _, _ ->
            throw ApiException(
                "VALIDATION_ERROR",
                "校验失败",
                fields = mapOf("title" to listOf("标题最多 200 字")),
                httpStatus = 400,
            )
        }
        val vm = f.editor(backgroundScope)
        advanceUntilIdle()
        vm.update { it.copy(title = "t", positive = "p") }
        vm.persistDraftNow()
        advanceUntilIdle()
        vm.save()
        advanceUntilIdle()
        val s = vm.state.value
        assertFalse(s.saved)
        assertFalse(s.submitting)
        assertEquals("校验失败", s.error)
        assertEquals("标题最多 200 字", s.fieldErrors["title"])
        assertEquals("失败后草稿仍保留", "t", f.local.drafts["A|new"]?.draft?.title)
    }

    @Test
    fun uploadProgressBlocksSaveUntilFinishedThenSavesReference() = runVmTest {
        val f = Fixture()
        val gate = CompletableDeferred<UploadedImage>()
        val file = tempFile("photo")
        f.api.uploadHandler = { _, _, _, _, _, onProgress ->
            onProgress(0.25f)
            val up = gate.await()
            onProgress(1f)
            up
        }
        val vm = f.editor(backgroundScope)
        advanceUntilIdle()
        assertTrue(vm.enqueueLocalFile(file.path))
        advanceUntilIdle()

        val pending = vm.state.value.pending.single()
        assertEquals(PendingUpload.STATUS_UPLOADING, pending.status)
        assertEquals(0.25f, pending.progress, 0.001f)
        assertTrue(vm.state.value.images.isEmpty())

        vm.update { it.copy(title = "T", positive = "P") }
        vm.save()
        advanceUntilIdle()
        assertTrue(vm.state.value.error!!.contains("还有图片正在上传"))
        assertTrue(f.api.created.isEmpty())

        gate.complete(UploadedImage(ImageRoles.EXAMPLE, "original/up.webp", "thumb/up.webp", "https://srv.test/up.webp", "https://srv.test/up-t.webp"))
        advanceUntilIdle()
        val s = vm.state.value
        assertTrue(s.pending.isEmpty())
        assertEquals(1, s.images.size)
        assertTrue(s.images[0].uploadedLocally)
        assertEquals("original/up.webp", s.images[0].filePath)
        assertEquals("thumb/up.webp", s.images[0].thumbPath)
        assertTrue("上传成功后删除本地临时压缩文件", f.imageStore.deletedPaths.contains(file.path))
        assertFalse(file.exists())
        assertTrue("草稿同步移除已完成的上传项", f.local.drafts["A|new"]?.pending?.isEmpty() == true)

        vm.save()
        advanceUntilIdle()
        assertTrue(vm.state.value.saved)
        val req = f.api.created.single().second
        assertEquals(listOf(ImageWriteDto(ImageRoles.EXAMPLE, "original/up.webp", "thumb/up.webp")), req.images)
    }

    @Test
    fun uploadFailureKeepsFileBlocksSaveAndRetrySucceeds() = runVmTest {
        val f = Fixture()
        val file = tempFile("retry")
        f.api.uploadHandler = { _, _, _, _, _, _ ->
            throw ApiException("SERVER_ERROR", "服务器暂时不可用（HTTP 500）", httpStatus = 500)
        }
        val vm = f.editor(backgroundScope)
        advanceUntilIdle()
        assertTrue(vm.enqueueLocalFile(file.path))
        advanceUntilIdle()

        val failed = vm.state.value.pending.single()
        assertEquals(PendingUpload.STATUS_FAILED, failed.status)
        assertEquals("服务器暂时不可用（HTTP 500）", failed.error)
        assertTrue(vm.state.value.images.isEmpty())
        assertTrue("失败不删除本地文件", f.imageStore.deletedPaths.isEmpty())
        assertTrue(file.exists())
        assertEquals(failed.clientId, f.local.drafts["A|new"]?.pending?.single()?.clientId)

        vm.update { it.copy(title = "T", positive = "P") }
        vm.save()
        advanceUntilIdle()
        assertTrue(vm.state.value.error!!.contains("有图片未上传成功"))
        assertTrue(f.api.created.isEmpty())

        f.api.uploadHandler = { _, fileArg, _, _, role, _ -> uploaded(fileArg, role) }
        vm.retryUpload(failed.clientId)
        advanceUntilIdle()
        assertTrue(vm.state.value.pending.isEmpty())
        assertEquals(1, vm.state.value.images.size)
        assertEquals("original/${file.nameWithoutExtension}.webp", vm.state.value.images[0].filePath)
        assertTrue(f.imageStore.deletedPaths.contains(file.path))
    }

    @Test
    fun cancelUploadMarksFailedAndRetainsLocalFile() = runVmTest {
        val f = Fixture()
        val file = tempFile("cancel")
        f.api.uploadHandler = { _, _, _, _, _, _ -> CompletableDeferred<UploadedImage>().await() }
        val vm = f.editor(backgroundScope)
        advanceUntilIdle()
        vm.enqueueLocalFile(file.path)
        advanceUntilIdle()
        val id = vm.state.value.pending.single().clientId
        assertEquals(PendingUpload.STATUS_UPLOADING, vm.state.value.pending.single().status)

        vm.cancelUpload(id)
        advanceUntilIdle()
        val item = vm.state.value.pending.single()
        assertEquals(PendingUpload.STATUS_FAILED, item.status)
        assertEquals("已取消上传", item.error)
        assertTrue(vm.state.value.images.isEmpty())
        assertTrue(f.imageStore.deletedPaths.isEmpty())
        assertTrue(file.exists())
    }

    @Test
    fun removePendingDeletesLocalTempFile() = runVmTest {
        val f = Fixture()
        val file = tempFile("remove")
        f.api.uploadHandler = { _, _, _, _, _, _ ->
            throw ApiException("NETWORK", "网络不可用，请检查网络连接")
        }
        val vm = f.editor(backgroundScope)
        advanceUntilIdle()
        vm.enqueueLocalFile(file.path)
        advanceUntilIdle()
        val id = vm.state.value.pending.single().clientId

        vm.removePending(id)
        advanceUntilIdle()
        assertTrue(vm.state.value.pending.isEmpty())
        assertTrue(f.imageStore.deletedPaths.contains(file.path))
        assertFalse(file.exists())
    }

    @Test
    fun removeUploadedImageCallsServerDeleteAndHandlesFailureAnd404() = runVmTest {
        val f = Fixture()
        val fileA = tempFile("imgA")
        val fileB = tempFile("imgB")
        val vm = f.editor(backgroundScope)
        advanceUntilIdle()

        vm.enqueueLocalFile(fileA.path)
        advanceUntilIdle()
        val imgA = vm.state.value.images.single()
        val baseA = fileA.nameWithoutExtension

        // 1) 服务端 5xx：保留图片并给出提示
        f.api.deleteUploadHandler = { _, _, _ ->
            throw ApiException("SERVER_ERROR", "服务器暂时不可用（HTTP 500）", httpStatus = 500)
        }
        vm.removeImage(imgA.clientId)
        advanceUntilIdle()
        var s = vm.state.value
        assertTrue(s.removingImageIds.isEmpty())
        assertEquals(1, s.images.size)
        assertTrue(s.notice!!.contains("图片已保留"))

        // 2) 服务端成功：移出并记录路径
        f.api.deleteUploadHandler = { _, _, _ -> }
        vm.removeImage(imgA.clientId)
        advanceUntilIdle()
        s = vm.state.value
        assertTrue(s.images.isEmpty())
        assertTrue(s.removingImageIds.isEmpty())
        val deleteCall = f.api.deleteUploadCalls.last()
        assertEquals("original/$baseA.webp", deleteCall.second)
        assertEquals("thumb/$baseA.webp", deleteCall.third)

        // 3) 服务端已不存在（404）：视为删除成功
        vm.enqueueLocalFile(fileB.path)
        advanceUntilIdle()
        val imgB = vm.state.value.images.single()
        f.api.deleteUploadHandler = { _, _, _ ->
            throw ApiException("NOT_FOUND", "图片不存在", httpStatus = 404)
        }
        vm.removeImage(imgB.clientId)
        advanceUntilIdle()
        assertTrue(vm.state.value.images.isEmpty())
    }

    @Test
    fun editExistingImageRemovalOnlyPatchesOnSave() = runVmTest {
        val f = Fixture()
        f.api.detailHandler = { _, id ->
            sampleDetail(
                id = id,
                title = "原标题",
                images = listOf(
                    PromptImage(
                        id = 7,
                        url = "https://srv.test/o.webp",
                        thumbUrl = "https://srv.test/t.webp",
                        filePath = "original/o.webp",
                        thumbPath = "thumb/o.webp",
                        role = ImageRoles.EXAMPLE,
                        sortOrder = 0,
                    ),
                ),
            )
        }
        val vm = f.editor(backgroundScope, promptId = 5)
        advanceUntilIdle()
        val s0 = vm.state.value
        assertEquals("原标题", s0.draft.title)
        assertEquals("text2img", s0.draft.type)
        val image = s0.images.single()
        assertEquals("srv-7", image.clientId)
        assertFalse(image.uploadedLocally)
        assertEquals("original/o.webp", image.filePath)

        vm.removeImage("srv-7")
        advanceUntilIdle()
        assertTrue("已入库图片移除不立即调服务端删除", f.api.deleteUploadCalls.isEmpty())
        assertTrue(vm.state.value.images.isEmpty())

        vm.update { it.copy(title = "新标题") }
        vm.save()
        advanceUntilIdle()
        val (serverId, id, req) = f.api.patched.single()
        assertEquals("A", serverId)
        assertEquals(5L, id)
        assertEquals("新标题", req.title)
        assertEquals("图片有变化时 PATCH 显式提交列表", emptyList<ImageWriteDto>(), req.images)
        assertTrue(vm.state.value.saved)
        assertFalse(f.local.drafts.containsKey("A|prompt-5"))
    }

    @Test
    fun editWithoutImageChangeSendsNullImages() = runVmTest {
        val f = Fixture()
        f.api.detailHandler = { _, id ->
            sampleDetail(
                id = id,
                title = "原标题",
                images = listOf(PromptImage(1, "u", "t", "original/a.webp", "thumb/a.webp", ImageRoles.EXAMPLE, 0)),
            )
        }
        val vm = f.editor(backgroundScope, promptId = 5)
        advanceUntilIdle()
        vm.update { it.copy(title = "改标题", notes = "加备注") }
        vm.save()
        advanceUntilIdle()
        val req = f.api.patched.single().third
        assertEquals("改标题", req.title)
        assertEquals("加备注", req.notes)
        assertNull("未改图片时 images 为 null，服务端保留原图片", req.images)
        assertEquals("text2img", vm.state.value.draft.type)
    }

    @Test
    fun imageRoleCyclingOnUploadedAndPendingImages() = runVmTest {
        val f = Fixture()
        val file = tempFile("role")
        val vm = f.editor(backgroundScope)
        advanceUntilIdle()
        vm.enqueueLocalFile(file.path)
        advanceUntilIdle()
        val clientId = vm.state.value.images.single().clientId
        assertEquals(ImageRoles.EXAMPLE, vm.state.value.images.single().role)

        vm.cycleImageRole(clientId)
        advanceUntilIdle()
        assertEquals(ImageRoles.REFERENCE, vm.state.value.images.single().role)
        vm.cycleImageRole(clientId)
        advanceUntilIdle()
        assertEquals(ImageRoles.GENERATED, vm.state.value.images.single().role)
        vm.cycleImageRole(clientId)
        advanceUntilIdle()
        assertEquals(ImageRoles.EXAMPLE, vm.state.value.images.single().role)

        // 待上传项：失败态可切换角色，重试时按新角色上传
        val file2 = tempFile("pending-role")
        f.api.uploadHandler = { _, _, _, _, _, _ ->
            throw ApiException("NETWORK", "网络不可用，请检查网络连接")
        }
        vm.enqueueLocalFile(file2.path)
        advanceUntilIdle()
        val p = vm.state.value.pending.single()
        assertEquals(ImageRoles.EXAMPLE, p.role)
        vm.cyclePendingRole(p.clientId)
        advanceUntilIdle()
        assertEquals(ImageRoles.REFERENCE, vm.state.value.pending.single().role)

        f.api.uploadHandler = { _, fileArg, _, _, role, _ -> uploaded(fileArg, role) }
        vm.retryUpload(p.clientId)
        advanceUntilIdle()
        assertTrue(vm.state.value.pending.isEmpty())
        assertEquals(ImageRoles.REFERENCE, vm.state.value.images.last().role)
        assertEquals(ImageRoles.REFERENCE, f.api.uploadCalls.last().second)
    }

    @Test
    fun restoreDraftMarksInterruptedUploadFailed() = runVmTest {
        val f = Fixture()
        val file = tempFile("interrupted")
        f.local.drafts["A|new"] = SavedEditorState(
            draft = PromptDraft(title = "旧草稿", positive = "内容"),
            images = emptyList(),
            pending = listOf(PendingUpload("p1", file.path, ImageRoles.EXAMPLE, PendingUpload.STATUS_UPLOADING, progress = 0.4f)),
            dirty = true,
        )
        val vm = f.editor(backgroundScope)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals("旧草稿", s.draft.title)
        assertEquals("内容", s.draft.positive)
        assertTrue(s.editableReady)
        assertTrue("恢复草稿不自动重传，标记失败交由用户重试", s.pending.single().status == PendingUpload.STATUS_FAILED)
        assertEquals("上次上传未完成，请重试", s.pending.single().error)
        assertTrue(s.pending.single().progress == 0f)
        assertTrue(f.api.uploadCalls.isEmpty())

        vm.save()
        advanceUntilIdle()
        assertTrue(vm.state.value.error!!.contains("有图片未上传成功"))
        assertTrue(f.api.created.isEmpty())
    }

    @Test
    fun sharePrefillsQuickCreateDraftAndUploadsImages() = runVmTest {
        val f = Fixture()
        val file = tempFile("share-img")
        val share = IncomingIntent.Share(
            text = "第一行内容\n第二行细节",
            sourceUrl = "https://src.test/p/1",
            imageFiles = listOf(file.path),
            truncated = false,
            imageError = null,
        )
        val vm = f.editor(backgroundScope, share = share)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals("第一行内容", s.draft.title)
        assertEquals("第一行内容\n第二行细节", s.draft.positive)
        assertEquals("https://src.test/p/1", s.draft.sourceUrl)
        assertEquals("公开", if (s.draft.visibility == "public") "公开" else s.draft.visibility)
        assertTrue(s.pending.isEmpty())
        assertEquals(1, s.images.size)
        assertTrue(s.images[0].uploadedLocally)
        assertEquals(1, f.api.uploadCalls.size)
        assertEquals("分享预填应自动写入草稿", "第一行内容\n第二行细节", f.local.drafts["A|new"]?.draft?.positive)
        assertEquals("草稿包含已上传图片引用", 1, f.local.drafts["A|new"]?.images?.size)
    }

    @Test
    fun shareWithLongTextAndImageErrorShowsNoticeAndTruncates() = runVmTest {
        val f = Fixture()
        val longText = "x".repeat(20050)
        val share = IncomingIntent.Share(longText, null, emptyList(), truncated = true, imageError = "有 1 张图片无法读取，已跳过")
        val vm = f.editor(backgroundScope, share = share)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(20000, s.draft.positive.length)
        assertNotNull(s.notice)
        assertTrue(s.notice!!.contains("已截断"))
        assertTrue(s.notice!!.contains("有 1 张图片无法读取，已跳过"))
    }

    @Test
    fun shareMergesIntoExistingDraftWithoutOverwriting() = runVmTest {
        val f = Fixture()
        f.local.drafts["A|new"] = SavedEditorState(
            draft = PromptDraft(title = "已有标题", positive = "已有正文", sourceUrl = "https://old.test"),
            dirty = true,
        )
        val vm = f.editor(
            backgroundScope,
            share = IncomingIntent.Share("分享文本", "https://new.test", emptyList(), false, null),
        )
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals("已有正文", s.draft.positive)
        assertEquals("已有标题", s.draft.title)
        assertEquals("https://old.test", s.draft.sourceUrl)
        assertTrue(s.editableReady)
    }

    @Test
    fun notLoggedInBlocksUploadAndSaveThenRecoversAfterLogin() = runVmTest {
        val f = Fixture(server = sampleServer("A", token = null))
        val file = tempFile("locked")
        val vm = f.editor(backgroundScope)
        advanceUntilIdle()
        assertFalse(vm.state.value.canWrite)

        assertTrue(vm.enqueueLocalFile(file.path))
        advanceUntilIdle()
        val p = vm.state.value.pending.single()
        assertEquals(PendingUpload.STATUS_FAILED, p.status)
        assertEquals("请先登录后再上传图片", p.error)
        assertTrue(f.api.uploadCalls.isEmpty())
        assertTrue(file.exists())

        vm.update { it.copy(title = "T", positive = "P") }
        vm.save()
        advanceUntilIdle()
        assertEquals("请先登录后再保存", vm.state.value.error)
        assertTrue(f.api.created.isEmpty())

        f.store.update("A") { it.copy(token = "tok-new") }
        advanceUntilIdle()
        assertTrue(vm.state.value.canWrite)
        f.api.uploadHandler = { _, fileArg, _, _, role, _ -> uploaded(fileArg, role) }
        vm.retryUpload(p.clientId)
        advanceUntilIdle()
        assertTrue(vm.state.value.pending.isEmpty())
        assertEquals(1, vm.state.value.images.size)
        vm.save()
        advanceUntilIdle()
        assertTrue(vm.state.value.saved)
    }

    @Test
    fun upload401InvalidatesTokenAndFailsPendingItem() = runVmTest {
        val f = Fixture()
        val file = tempFile("expired")
        f.api.uploadHandler = { _, _, _, _, _, _ ->
            throw ApiException("UNAUTHORIZED", "未登录或登录已失效", httpStatus = 401)
        }
        val vm = f.editor(backgroundScope)
        advanceUntilIdle()
        assertTrue(vm.state.value.canWrite)
        vm.enqueueLocalFile(file.path)
        advanceUntilIdle()
        val p = vm.state.value.pending.single()
        assertEquals(PendingUpload.STATUS_FAILED, p.status)
        assertEquals("登录已失效，请重新登录", p.error)
        assertNull("服务端 401 后清除本服务器 token", f.store.current().servers.single().token)
        assertFalse("登录态同步失效", vm.state.value.canWrite)
        assertTrue(file.exists())
    }

    @Test
    fun deletePromptRemovesDraftAndPendingFiles() = runVmTest {
        val f = Fixture()
        f.local.drafts["A|prompt-5"] = SavedEditorState(draft = PromptDraft(title = "草稿"))
        val vm = f.editor(backgroundScope, promptId = 5)
        advanceUntilIdle()
        assertEquals("草稿覆盖服务端详情", "草稿", vm.state.value.draft.title)

        vm.delete()
        advanceUntilIdle()
        val s = vm.state.value
        assertTrue(s.deleted)
        assertEquals(listOf("A" to 5L), f.api.deletedPrompts)
        assertFalse(f.local.drafts.containsKey("A|prompt-5"))
    }

    @Test
    fun loadFailureWithoutDraftCanRetryAndRecover() = runVmTest {
        val f = Fixture()
        f.api.detailHandler = { _, _ ->
            throw ApiException("SERVER_ERROR", "服务器暂时不可用（HTTP 503）", httpStatus = 503)
        }
        val vm = f.editor(backgroundScope, promptId = 5)
        advanceUntilIdle()
        assertFalse(vm.state.value.editableReady)
        assertFalse(vm.state.value.loading)
        assertEquals("服务器暂时不可用（HTTP 503）", vm.state.value.loadError)

        f.api.detailHandler = { _, id -> sampleDetail(id, title = "恢复了") }
        vm.retryLoad()
        advanceUntilIdle()
        assertTrue(vm.state.value.editableReady)
        assertEquals("恢复了", vm.state.value.draft.title)
    }

    @Test
    fun editorIsPinnedToItsServerWhenActiveServerSwitches() = runVmTest {
        val f = Fixture()
        f.store.upsert(sampleServer("B"), makeActive = false)
        val vm = f.editor(backgroundScope)
        advanceUntilIdle()
        // 模拟编辑期间切换当前服务器：保存仍应落到创建编辑器时固定的 A。
        f.store.setActive("B")
        advanceUntilIdle()
        vm.update { it.copy(title = "T", positive = "P") }
        vm.save()
        advanceUntilIdle()
        assertEquals("A", f.api.created.single().first)
        assertTrue(vm.state.value.saved)
    }

    @Test
    fun invalidEntryIsNotUploadedAndSaveStillWorks() = runVmTest {
        val f = Fixture()
        f.api.uploadHandler = { _, fileArg, _, _, role, _ -> uploaded(fileArg, role) }
        val vm = f.editor(backgroundScope)
        advanceUntilIdle()
        vm.enqueueLocalFile(tempFile("a").path, ImageRoles.GENERATED)
        advanceUntilIdle()
        assertEquals(ImageRoles.GENERATED, vm.state.value.images.single().role)
        vm.update { it.copy(title = "T", positive = "P") }
        vm.save()
        advanceUntilIdle()
        val req = f.api.created.single().second
        assertEquals(ImageRoles.GENERATED, req.images!!.single().role)
    }
}
