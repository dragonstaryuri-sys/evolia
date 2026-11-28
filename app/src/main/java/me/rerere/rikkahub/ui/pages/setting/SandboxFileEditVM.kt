package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.text.input.TextFieldState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.sandboxfile.SandboxFileInfo
import me.rerere.rikkahub.data.sandboxfile.SandboxFileRepository

/**
 * 沙箱文本文件编辑页 UI 状态（md/markdown/txt）。
 */
data class SandboxFileEditUiState(
    /** 文件内容加载中 */
    val loading: Boolean = true,
    /** 加载失败（过大 / 非 UTF-8 / 不存在等），null 表示未失败；失败时不可编辑 */
    val loadError: SandboxFileRepository.TextReadResult? = null,
    /** 文件元数据（加载成功后非空，保存时取 id 写回） */
    val file: SandboxFileInfo? = null,
    /**
     * 编辑文本状态（加载成功后非空）。
     * 由 VM 持有而非 rememberSaveable：旋转屏幕与预览/编辑切换时对象不销毁，
     * 也避免把大文本塞进 savedInstanceState 触发 TransactionTooLarge。
     */
    val textFieldState: TextFieldState? = null,
    /** 有未保存修改（首次输入后置位；撤销回原文不复位，代价低且更保守） */
    val dirty: Boolean = false,
    /** 保存写回进行中 */
    val saving: Boolean = false,
)

/**
 * 沙箱文本文件编辑 VM：加载可编辑文本、保存写回、dirty 标记。
 * 文件读写全部经 [SandboxFileRepository]（含路径校验与白名单）。
 */
class SandboxFileEditVM(
    private val repository: SandboxFileRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(SandboxFileEditUiState())
    val state: StateFlow<SandboxFileEditUiState> = _state.asStateFlow()

    /** 页面进入时调用（幂等，仅加载一次）：读取文件内容并构建编辑状态 */
    fun init(fileId: String) {
        if (_state.value.textFieldState != null || _state.value.loadError != null) return
        viewModelScope.launch {
            when (val result = repository.readTextFile(fileId)) {
                is SandboxFileRepository.TextReadResult.Success -> _state.update {
                    it.copy(
                        loading = false,
                        file = result.file,
                        textFieldState = TextFieldState(initialText = result.content)
                    )
                }
                else -> _state.update {
                    it.copy(loading = false, loadError = result)
                }
            }
        }
    }

    /** 首次编辑置 dirty（UI 经 snapshotFlow 观察文本变化后调用） */
    fun markDirty() {
        _state.update { it.copy(dirty = true) }
    }

    /**
     * 保存写回。结果经 [onResult] 回调给页面（toast + 退出/停留）。
     * dirty 与 file 非空时才会真正发起。
     */
    fun save(onResult: (SandboxFileRepository.TextWriteResult) -> Unit) {
        val current = _state.value
        val file = current.file ?: return
        val textState = current.textFieldState ?: return
        if (current.saving) return
        _state.update { it.copy(saving = true) }
        viewModelScope.launch {
            val result = repository.writeTextFile(file.id, textState.text.toString())
            _state.update {
                it.copy(
                    saving = false,
                    dirty = if (result is SandboxFileRepository.TextWriteResult.Success) false else it.dirty
                )
            }
            onResult(result)
        }
    }
}
