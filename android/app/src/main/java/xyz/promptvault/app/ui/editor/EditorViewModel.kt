package xyz.promptvault.app.ui.editor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import xyz.promptvault.app.data.ApiException
import xyz.promptvault.app.data.PromptDraft
import xyz.promptvault.app.data.PromptRepository
import xyz.promptvault.app.data.toDraft

data class EditorUiState(
    val loading: Boolean = false,
    val draft: PromptDraft = PromptDraft(),
    val canWrite: Boolean = false,
    val submitting: Boolean = false,
    val deleting: Boolean = false,
    val error: String? = null,
    val fieldErrors: Map<String, String> = emptyMap(),
    val saved: Boolean = false,
    val deleted: Boolean = false,
)

/** promptId 为 null 表示新建。校验规则与服务端 promptSchema 对齐，客户端只是提前拦一层。 */
class EditorViewModel(
    private val repo: PromptRepository,
    private val promptId: Long?,
) : ViewModel() {

    private val _state = MutableStateFlow(EditorUiState(loading = promptId != null))
    val state: StateFlow<EditorUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            repo.activeServer.collect { server ->
                _state.update { it.copy(canWrite = server?.hasValidToken == true) }
            }
        }
        if (promptId != null) load(promptId)
    }

    fun update(transform: (PromptDraft) -> PromptDraft) {
        _state.update { it.copy(draft = transform(it.draft), fieldErrors = emptyMap(), error = null) }
    }

    fun save() {
        val current = _state.value
        if (current.submitting || current.deleting) return
        val errors = validate(current.draft)
        if (errors.isNotEmpty()) {
            _state.update { it.copy(fieldErrors = errors, error = errors.values.first()) }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(submitting = true, error = null, fieldErrors = emptyMap()) }
            try {
                if (promptId == null) {
                    repo.createPrompt(current.draft)
                } else {
                    repo.updatePrompt(promptId, current.draft)
                }
                _state.update { it.copy(submitting = false, saved = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _state.update {
                    it.copy(submitting = false, error = e.message, fieldErrors = firstMessages(e.fields))
                }
            } catch (e: Exception) {
                _state.update { it.copy(submitting = false, error = e.message ?: "保存失败") }
            }
        }
    }

    fun delete() {
        val id = promptId ?: return
        if (_state.value.submitting || _state.value.deleting) return
        viewModelScope.launch {
            _state.update { it.copy(deleting = true, error = null) }
            try {
                repo.deletePrompt(id)
                _state.update { it.copy(deleting = false, deleted = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(deleting = false, error = e.message ?: "删除失败") }
            }
        }
    }

    private fun load(id: Long) {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            try {
                val detail = repo.detail(id)
                _state.update { it.copy(loading = false, draft = detail.toDraft()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = e.message ?: "加载失败") }
            }
        }
    }

    private fun firstMessages(fields: Map<String, List<String>>): Map<String, String> =
        fields.mapNotNull { (key, messages) -> messages.firstOrNull()?.let { key to it } }.toMap()

    private fun validate(draft: PromptDraft): Map<String, String> {
        val errors = linkedMapOf<String, String>()
        val title = draft.title.trim()
        if (title.isEmpty()) errors["title"] = "标题必填"
        else if (title.length > 200) errors["title"] = "标题最多 200 字"
        if (draft.positive.isEmpty()) errors["positive_prompt"] = "正向提示词必填"
        else if (draft.positive.length > 20000) errors["positive_prompt"] = "正向提示词最多 20000 字"
        if (draft.negative.length > 20000) errors["negative_prompt"] = "负向提示词最多 20000 字"
        if (draft.sourceUrl.trim().length > 1000) errors["source_url"] = "来源链接最多 1000 字"
        if (draft.notes.length > 8000) errors["notes"] = "备注最多 8000 字"
        val tags = draft.tags()
        if (tags.size > 50) errors["tags"] = "标签最多 50 个"
        else if (tags.any { it.length > 60 }) errors["tags"] = "单个标签最多 60 字"
        return errors
    }
}
