package xyz.promptvault.app.ui.editor

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import xyz.promptvault.app.data.ApiException
import xyz.promptvault.app.data.EditableImage
import xyz.promptvault.app.data.ErrorMapper
import xyz.promptvault.app.data.ImageRoles
import xyz.promptvault.app.data.ImageStore
import xyz.promptvault.app.data.IncomingIntent
import xyz.promptvault.app.data.MAX_POSITIVE_LENGTH
import xyz.promptvault.app.data.MAX_PROMPT_IMAGES
import xyz.promptvault.app.data.PendingUpload
import xyz.promptvault.app.data.PromptDetail
import xyz.promptvault.app.data.PromptDraft
import xyz.promptvault.app.data.PromptDraftValidator
import xyz.promptvault.app.data.PromptImage
import xyz.promptvault.app.data.PromptRepository
import xyz.promptvault.app.data.SavedEditorState
import xyz.promptvault.app.data.UploadedImage
import xyz.promptvault.app.data.toDraft
import java.io.File
import java.util.UUID

data class EditorUiState(
    val loading: Boolean = false,
    /** 编辑已有提示词时服务端详情加载失败的文案；有本地草稿时优先恢复草稿，不阻塞编辑。 */
    val loadError: String? = null,
    /** 已经可以编辑（服务端详情或本地草稿任一就绪；新建始终为 true）。 */
    val editableReady: Boolean = false,
    val draft: PromptDraft = PromptDraft(),
    val images: List<EditableImage> = emptyList(),
    val pending: List<PendingUpload> = emptyList(),
    val removingImageIds: Set<String> = emptySet(),
    val canWrite: Boolean = false,
    val submitting: Boolean = false,
    val deleting: Boolean = false,
    val error: String? = null,
    val fieldErrors: Map<String, String> = emptyMap(),
    val notice: String? = null,
    val saved: Boolean = false,
    val savedId: Long? = null,
    val deleted: Boolean = false,
    val dirty: Boolean = false,
    val maxImages: Int = MAX_PROMPT_IMAGES,
) {
    val totalImages: Int get() = images.size + pending.size
}

/**
 * 编辑器：编辑会话创建时固定 serverId，切换当前服务器不会影响保存目标。
 * - 草稿/待上传队列按 serverId + (promptId 或 new) 隔离，自动保存，保存/删除成功后才清除；
 * - 新上传图片先上传为服务端文件，再随保存写入引用；移除“本次刚上传”的图片会立即请求删除服务端文件，失败则保留并提示；
 * - 已入库图片的移除/角色变化只改本地列表，保存时通过 PATCH 提交。
 */
class EditorViewModel(
    private val repo: PromptRepository,
    private val imageStore: ImageStore,
    private val serverId: String,
    private val promptId: Long?,
    private val initialShare: IncomingIntent.Share? = null,
    private val persistScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : ViewModel() {

    private val draftKey: String = repo.draftKey(promptId)
    private val draftMutex = Mutex()
    private val uploadJobs = mutableMapOf<String, Job>()

    private var imagesChanged = false
    private var initialized = false
    private var saveDraftJob: Job? = null

    private val _state = MutableStateFlow(EditorUiState(loading = promptId != null))
    val state: StateFlow<EditorUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            repo.servers.collect { list ->
                val canWrite = list.firstOrNull { it.id == serverId }?.isLoggedIn == true
                val was = _state.value.canWrite
                _state.update { it.copy(canWrite = canWrite) }
                // 登录恢复后，仍处于“排队”状态的图片自动开始上传。
                if (!was && canWrite) {
                    _state.value.pending.filter { it.status == PendingUpload.STATUS_QUEUED }
                        .forEach { maybeStartUpload(it.clientId) }
                }
            }
        }
        viewModelScope.launch { load() }
    }

    fun retryLoad() {
        if (_state.value.loading) return
        viewModelScope.launch { load() }
    }

    private suspend fun load() {
        _state.update { it.copy(loading = promptId != null && !it.editableReady, loadError = null) }
        val canWrite = repo.serverFor(serverId)?.isLoggedIn == true
        _state.update { it.copy(canWrite = canWrite) }

        val local = runCatching { repo.loadDraft(serverId, draftKey) }.getOrNull()
        if (promptId != null) {
            var detail: PromptDetail? = null
            var detailError: String? = null
            try {
                detail = repo.detailFor(serverId, promptId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                detailError = ErrorMapper.userMessage(e)
            }
            if (local != null) {
                restoreDraft(local)
                _state.update { it.copy(loading = false, loadError = null, editableReady = true) }
            } else if (detail != null) {
                val loaded = detail
                _state.update {
                    it.copy(
                        loading = false,
                        loadError = null,
                        editableReady = true,
                        draft = loaded.toDraft(),
                        images = loaded.images.map { image -> image.toEditable() },
                        dirty = false,
                    )
                }
            } else {
                _state.update {
                    it.copy(loading = false, loadError = detailError ?: "加载失败", editableReady = false)
                }
            }
        } else {
            if (local != null) restoreDraft(local) else _state.update { it.copy(loading = false) }
            if (initialShare != null) {
                applyShare(initialShare, merge = local != null)
            }
            _state.update { it.copy(loading = false, editableReady = true, loadError = null) }
            if (local == null && initialShare != null) {
                _state.update { it.copy(dirty = true) }
                persistDraftNow()
            }
        }
        initialized = true
        _state.value.pending.filter { it.status == PendingUpload.STATUS_QUEUED }.forEach { maybeStartUpload(it.clientId) }
    }

    private fun PromptImage.toEditable(): EditableImage = EditableImage(
        clientId = "srv-$id",
        role = role,
        url = url,
        thumbUrl = thumbUrl,
        filePath = filePath,
        thumbPath = thumbPath,
        uploadedLocally = false,
    )

    private fun EditableImage.toSaved(): EditableImage = copy()

    private fun restoreDraft(saved: SavedEditorState) {
        val restoredPending = saved.pending.map {
            if (it.status == PendingUpload.STATUS_UPLOADING || it.status == PendingUpload.STATUS_QUEUED) {
                it.copy(status = PendingUpload.STATUS_FAILED, error = "上次上传未完成，请重试", progress = 0f)
            } else {
                it
            }
        }
        _state.update {
            it.copy(
                loading = false,
                editableReady = true,
                draft = saved.draft,
                images = saved.images,
                pending = restoredPending,
                dirty = true,
            )
        }
        // 草稿里保存的图片列表就是用户上次编辑后的状态；若与服务器原图不同，保存时需要带 images。
        if (promptId != null) imagesChanged = true
    }

    private fun applyShare(share: IncomingIntent.Share, merge: Boolean) {
        val rawText = share.text?.trim().orEmpty()
        val textOverflow = rawText.length > MAX_POSITIVE_LENGTH
        val text = if (textOverflow) rawText.substring(0, MAX_POSITIVE_LENGTH) else rawText
        val current = _state.value
        val nextDraft = if (!merge) {
            PromptDraft(
                title = deriveTitle(text),
                positive = text,
                sourceUrl = share.sourceUrl.orEmpty(),
            )
        } else {
            current.draft.copy(
                title = current.draft.title.ifBlank { deriveTitle(text) },
                positive = current.draft.positive.ifBlank { text },
                sourceUrl = current.draft.sourceUrl.ifBlank { share.sourceUrl.orEmpty() },
            )
        }
        _state.update { it.copy(draft = nextDraft, dirty = true) }
        var skipped = 0
        val notices = mutableListOf<String>()
        share.imageError?.let { notices += it }
        share.imageFiles.forEach { path ->
            if (!enqueueLocalFileInternal(path, ImageRoles.EXAMPLE)) skipped++
        }
        if (share.truncated || textOverflow) notices += "分享文本过长，已截断到 $MAX_POSITIVE_LENGTH 字"
        if (skipped > 0) notices += "$skipped 张图片超出上限或未能加入队列"
        if (notices.isNotEmpty()) _state.update { it.copy(notice = notices.joinToString("；")) }
    }

    private fun deriveTitle(text: String): String {
        val firstLine = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        return if (firstLine.length <= 40) firstLine else firstLine.take(40)
    }

    // ---------- 表单 ----------

    fun update(transform: (PromptDraft) -> PromptDraft) {
        _state.update {
            it.copy(
                draft = transform(it.draft),
                fieldErrors = emptyMap(),
                error = null,
                dirty = true,
            )
        }
        scheduleDraftSave()
    }

    fun consumeNotice() {
        _state.update { it.copy(notice = null) }
    }

    // ---------- 图片 ----------

    /** 相册选图结果：在 IO 线程逐张压缩为 WebP 后入队并自动上传。 */
    fun addImages(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val snapshot = _state.value
        val room = MAX_PROMPT_IMAGES - snapshot.totalImages
        if (room <= 0) {
            _state.update { it.copy(notice = "最多添加 $MAX_PROMPT_IMAGES 张图片") }
            return
        }
        val accepted = uris.take(room)
        if (uris.size > accepted.size) {
            _state.update { it.copy(notice = "最多添加 $MAX_PROMPT_IMAGES 张图片，多余的已忽略") }
        }
        viewModelScope.launch {
            var failed = 0
            for (uri in accepted) {
                val file = try {
                    imageStore.compressUri(uri, serverId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed++
                    null
                }
                if (file != null) enqueueLocalFileInternal(file.absolutePath, ImageRoles.EXAMPLE)
            }
            if (failed > 0) {
                _state.update { it.copy(notice = "$failed 张图片无法读取或压缩，已跳过") }
            }
            if (accepted.isNotEmpty()) scheduleDraftSave(0)
        }
    }

    /**
     * 把一个本地 WebP 文件加入待上传队列。供分享导入与单测直接调用，避免依赖 Android Uri。
     * 返回 false 表示已超过图片数量上限。
     */
    fun enqueueLocalFile(path: String, role: String = ImageRoles.EXAMPLE): Boolean {
        val added = enqueueLocalFileInternal(path, role)
        if (added) scheduleDraftSave(0)
        return added
    }

    private fun enqueueLocalFileInternal(path: String, role: String): Boolean {
        val current = _state.value
        if (current.totalImages >= MAX_PROMPT_IMAGES) {
            _state.update { it.copy(notice = "最多添加 $MAX_PROMPT_IMAGES 张图片") }
            return false
        }
        val item = PendingUpload(
            clientId = UUID.randomUUID().toString(),
            localPath = path,
            role = role,
            status = PendingUpload.STATUS_QUEUED,
        )
        _state.update { it.copy(pending = it.pending + item, dirty = true, error = null) }
        maybeStartUpload(item.clientId)
        return true
    }

    private fun maybeStartUpload(clientId: String) {
        val item = _state.value.pending.firstOrNull { it.clientId == clientId } ?: return
        if (item.status != PendingUpload.STATUS_QUEUED) return
        if (!_state.value.canWrite) {
            updatePending(clientId) { it.copy(status = PendingUpload.STATUS_FAILED, error = "请先登录后再上传图片", progress = 0f) }
            return
        }
        if (uploadJobs[clientId]?.isActive == true) return
        uploadJobs[clientId] = viewModelScope.launch { runUpload(clientId) }
    }

    private suspend fun runUpload(clientId: String) {
        val item = _state.value.pending.firstOrNull { it.clientId == clientId } ?: return
        val localFile = File(item.localPath)
        updatePending(clientId) { it.copy(status = PendingUpload.STATUS_UPLOADING, error = null, progress = 0f) }
        try {
            val uploaded: UploadedImage = repo.uploadImage(serverId, localFile, item.role) { progress ->
                updatePending(clientId) {
                    if (it.status == PendingUpload.STATUS_UPLOADING) it.copy(progress = progress.coerceIn(0f, 1f)) else it
                }
            }
            val stillPresent = _state.value.pending.any { it.clientId == clientId }
            if (stillPresent) {
                _state.update { st ->
                    st.copy(
                        pending = st.pending.filterNot { it.clientId == clientId },
                        images = st.images + uploaded.copy(role = item.role).toEditable(clientId),
                        dirty = true,
                    )
                }
            }
            imageStore.deleteFile(item.localPath)
            persistDraftNow()
        } catch (e: CancellationException) {
            // 用户主动取消上传：保留本地文件，队列项标记失败可重试。
            updatePending(clientId) { it.copy(status = PendingUpload.STATUS_FAILED, error = "已取消上传", progress = 0f) }
            persistDraftNow()
            throw e
        } catch (e: Exception) {
            updatePending(clientId) {
                it.copy(status = PendingUpload.STATUS_FAILED, error = ErrorMapper.userMessage(e), progress = 0f)
            }
            persistDraftNow()
        } finally {
            uploadJobs.remove(clientId)
        }
    }

    private fun UploadedImage.toEditable(clientId: String): EditableImage = EditableImage(
        clientId = clientId,
        role = role,
        url = url,
        thumbUrl = thumbUrl,
        filePath = filePath,
        thumbPath = thumbPath,
        uploadedLocally = true,
    )

    fun retryUpload(clientId: String) {
        val item = _state.value.pending.firstOrNull { it.clientId == clientId } ?: return
        if (item.status != PendingUpload.STATUS_FAILED) return
        updatePending(clientId) { it.copy(status = PendingUpload.STATUS_QUEUED, error = null, progress = 0f) }
        scheduleDraftSave(0)
        maybeStartUpload(clientId)
    }

    fun cancelUpload(clientId: String) {
        val item = _state.value.pending.firstOrNull { it.clientId == clientId } ?: return
        when (item.status) {
            PendingUpload.STATUS_UPLOADING -> uploadJobs[clientId]?.cancel()
            PendingUpload.STATUS_QUEUED -> {
                updatePending(clientId) { it.copy(status = PendingUpload.STATUS_FAILED, error = "已取消上传") }
                persistDraftNow()
            }
        }
    }

    fun removePending(clientId: String) {
        val item = _state.value.pending.firstOrNull { it.clientId == clientId } ?: return
        if (item.status == PendingUpload.STATUS_UPLOADING) {
            // 取消协程；回调里若发现队列已无此项则不会再改状态。
            uploadJobs[clientId]?.cancel()
            uploadJobs.remove(clientId)
        }
        _state.update { it.copy(pending = it.pending.filterNot { p -> p.clientId == clientId }, dirty = true) }
        imageStore.deleteFile(item.localPath)
        persistDraftNow()
    }

    fun cyclePendingRole(clientId: String) {
        val item = _state.value.pending.firstOrNull { it.clientId == clientId } ?: return
        if (item.status == PendingUpload.STATUS_UPLOADING) return
        updatePending(clientId) { it.copy(role = ImageRoles.next(it.role)) }
        scheduleDraftSave()
    }

    fun cycleImageRole(clientId: String) {
        val exists = _state.value.images.any { it.clientId == clientId }
        if (!exists) return
        _state.update { st ->
            st.copy(
                images = st.images.map { if (it.clientId == clientId) it.copy(role = ImageRoles.next(it.role)) else it },
                dirty = true,
            )
        }
        imagesChanged = true
        scheduleDraftSave()
    }

    fun removeImage(clientId: String) {
        val target = _state.value.images.firstOrNull { it.clientId == clientId } ?: return
        if (clientId in _state.value.removingImageIds) return
        if (!target.uploadedLocally) {
            // 服务端原有图片：仅从本次编辑列表移除，保存时通过 PATCH 生效。
            _state.update {
                it.copy(images = it.images.filterNot { img -> img.clientId == clientId }, dirty = true)
            }
            imagesChanged = true
            scheduleDraftSave()
            return
        }
        val filePath = target.filePath
        val thumbPath = target.thumbPath
        if (filePath.isNullOrBlank() || thumbPath.isNullOrBlank()) {
            detachImage(clientId)
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(removingImageIds = it.removingImageIds + clientId) }
            try {
                repo.deleteUpload(serverId, filePath, thumbPath)
                detachImage(clientId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.code == "NOT_FOUND") {
                    // 服务端文件已不存在：视为删除成功，避免列表里留下永远删不掉的项。
                    detachImage(clientId)
                } else {
                    _state.update {
                        it.copy(
                            removingImageIds = it.removingImageIds - clientId,
                            notice = "移出图片失败：${ErrorMapper.userMessage(e)}，图片已保留",
                        )
                    }
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        removingImageIds = it.removingImageIds - clientId,
                        notice = "移出图片失败：${ErrorMapper.userMessage(e)}，图片已保留",
                    )
                }
            }
        }
    }

    private fun detachImage(clientId: String) {
        _state.update {
            it.copy(
                images = it.images.filterNot { img -> img.clientId == clientId },
                removingImageIds = it.removingImageIds - clientId,
                dirty = true,
            )
        }
        imagesChanged = true
        persistDraftNow()
    }

    private fun updatePending(clientId: String, transform: (PendingUpload) -> PendingUpload) {
        _state.update { st ->
            st.copy(pending = st.pending.map { if (it.clientId == clientId) transform(it) else it })
        }
    }

    // ---------- 保存 / 删除 ----------

    fun save() {
        val current = _state.value
        if (current.submitting || current.deleting || current.saved) return
        if (!current.canWrite) {
            _state.update { it.copy(error = "请先登录后再保存", fieldErrors = emptyMap()) }
            return
        }
        if (current.pending.isNotEmpty()) {
            val uploading = current.pending.any {
                it.status == PendingUpload.STATUS_UPLOADING || it.status == PendingUpload.STATUS_QUEUED
            }
            val msg = if (uploading) "还有图片正在上传，请等待上传完成后再保存" else "有图片未上传成功，请重试或移除后再保存"
            _state.update { it.copy(error = msg) }
            return
        }
        val errors = PromptDraftValidator.validate(current.draft)
        if (errors.isNotEmpty()) {
            _state.update { it.copy(fieldErrors = errors, error = errors.values.first()) }
            return
        }
        val stableImages = current.images
        viewModelScope.launch {
            _state.update { it.copy(submitting = true, error = null, fieldErrors = emptyMap(), notice = null) }
            try {
                val detail = if (promptId == null) {
                    repo.createPrompt(serverId, current.draft, stableImages)
                } else {
                    repo.updatePrompt(serverId, promptId, current.draft, if (imagesChanged) stableImages else null)
                }
                saveDraftJob?.cancel()
                _state.update {
                    it.copy(
                        submitting = false,
                        saved = true,
                        savedId = detail.id,
                        dirty = false,
                        images = stableImages.map { img -> img.toSaved() },
                    )
                }
                // 只有保存成功才清除本地草稿。
                withContext(NonCancellable) {
                    draftMutex.withLock { runCatching { repo.deleteDraft(serverId, draftKey) } }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _state.update {
                    it.copy(
                        submitting = false,
                        error = ErrorMapper.userMessage(e),
                        fieldErrors = firstMessages(e.fields),
                    )
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(submitting = false, error = ErrorMapper.userMessage(e))
                }
            }
        }
    }

    fun delete() {
        val id = promptId ?: return
        val current = _state.value
        if (current.submitting || current.deleting) return
        if (!current.canWrite) {
            _state.update { it.copy(error = "请先登录后再删除") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(deleting = true, error = null, notice = null) }
            try {
                repo.deletePrompt(serverId, id)
                saveDraftJob?.cancel()
                val pendingFiles = _state.value.pending.map { it.localPath }
                uploadJobs.values.forEach { it.cancel() }
                uploadJobs.clear()
                _state.update { it.copy(deleting = false, deleted = true, saved = false, pending = emptyList(), dirty = false) }
                pendingFiles.forEach { imageStore.deleteFile(it) }
                withContext(NonCancellable) {
                    draftMutex.withLock { runCatching { repo.deleteDraft(serverId, draftKey) } }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _state.update { it.copy(deleting = false, error = ErrorMapper.userMessage(e)) }
            } catch (e: Exception) {
                _state.update { it.copy(deleting = false, error = ErrorMapper.userMessage(e)) }
            }
        }
    }

    // ---------- 草稿自动保存 ----------

    private fun scheduleDraftSave(delayMs: Long = 350) {
        saveDraftJob?.cancel()
        if (!initialized) return
        saveDraftJob = viewModelScope.launch {
            if (delayMs > 0) delay(delayMs)
            persistDraftNow()
        }
    }

    /** 立即把当前状态落入本地草稿（写入在独立 scope 中完成，页面退出也不会丢）。 */
    fun persistDraftNow() {
        val snapshot = _state.value
        if (snapshot.saved || snapshot.deleted) return
        persistScope.launch {
            draftMutex.withLock {
                val current = _state.value
                if (current.saved || current.deleted) return@withLock
                val hasContent = current.dirty || current.pending.isNotEmpty() ||
                    current.draft != PromptDraft() || current.images.isNotEmpty()
                if (!hasContent) return@withLock
                val pendingSaved = current.pending.map {
                    if (it.status == PendingUpload.STATUS_UPLOADING || it.status == PendingUpload.STATUS_QUEUED) {
                        it.copy(status = PendingUpload.STATUS_FAILED, error = "上次上传未完成，请重试", progress = 0f)
                    } else {
                        it
                    }
                }
                runCatching {
                    repo.saveDraft(
                        serverId,
                        draftKey,
                        SavedEditorState(
                            draft = current.draft,
                            images = current.images,
                            pending = pendingSaved,
                            dirty = true,
                        ),
                    )
                }
            }
        }
    }

    override fun onCleared() {
        // 页面关闭时补一次落盘，避免用户输入后立刻返回时丢失最后几个字。
        if (initialized) persistDraftNow()
    }

    private fun firstMessages(fields: Map<String, List<String>>): Map<String, String> =
        fields.mapNotNull { (key, messages) -> messages.firstOrNull()?.let { key to it } }.toMap()
}
