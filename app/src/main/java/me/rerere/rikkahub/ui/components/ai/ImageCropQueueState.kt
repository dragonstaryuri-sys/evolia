package me.rerere.rikkahub.ui.components.ai

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.ui.components.crop.CropImageScreen
import me.rerere.rikkahub.utils.createChatAttachmentFiles

/**
 * 多图逐张编辑队列的纯状态机（不依赖 Android，便于单测）。
 *
 * 流转规则：
 * - [start]：整批选择结果入队，第一张进入编辑，其余按原始顺序等待
 * - [complete]：当前图片确认完成，自动进入下一张；队列清空即本批结束
 * - [cancel]：放弃当前及剩余未确认图片，仅保留已完成的结果
 */
internal data class ImageCropQueueSnapshot<T>(
    val current: T? = null,
    val pending: List<T> = emptyList(),
    val completed: List<T> = emptyList(),
) {
    val isBusy: Boolean get() = current != null

    fun start(items: List<T>): ImageCropQueueSnapshot<T> {
        if (items.isEmpty() || isBusy) return this
        return ImageCropQueueSnapshot(current = items.first(), pending = items.drop(1))
    }

    fun complete(cropped: T): ImageCropQueueSnapshot<T> {
        if (current == null) return this
        return ImageCropQueueSnapshot(
            current = pending.firstOrNull(),
            pending = pending.drop(1),
            completed = completed + cropped,
        )
    }

    fun cancel(): ImageCropQueueSnapshot<T> {
        if (current == null) return this
        return ImageCropQueueSnapshot(current = null, pending = emptyList(), completed = completed)
    }
}

/**
 * 聊天输入框的图片编辑队列（Compose 壳层）：
 * 串行驱动 [CropImageScreen]，全部完成后一次性把图片复制到应用私有目录并回调，
 * 保证异步复制完成前不清空队列、不发送。
 */
@Stable
class ImageCropQueueState internal constructor(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    private var snapshot by mutableStateOf(ImageCropQueueSnapshot<Uri>())
    private var onBatchReady: ((List<Uri>) -> Unit)? = null

    val currentImage: Uri? get() = snapshot.current

    fun start(uris: List<Uri>, onReady: (List<Uri>) -> Unit) {
        if (uris.isEmpty() || snapshot.isBusy) return
        onBatchReady = onReady
        snapshot = snapshot.start(uris)
    }

    fun onCropComplete(croppedUri: Uri) {
        val next = snapshot.complete(croppedUri)
        if (next.isBusy) {
            snapshot = next
            return
        }
        finish(next.completed)
    }

    fun onCancel() {
        if (!snapshot.isBusy) return
        finish(snapshot.completed)
    }

    private fun finish(completedUris: List<Uri>) {
        val callback = onBatchReady
        onBatchReady = null
        snapshot = ImageCropQueueSnapshot()
        if (completedUris.isEmpty() || callback == null) return
        scope.launch {
            val files = withContext(Dispatchers.IO) {
                context.createChatAttachmentFiles(completedUris)
            }
            callback(files)
        }
    }
}

@Composable
fun rememberImageCropQueueState(): ImageCropQueueState {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember(context, scope) { ImageCropQueueState(context, scope) }
}

/**
 * 渲染当前待编辑图片的裁剪界面。
 * 用 [key] 绑定当前 Uri，确保切换到下一张时裁剪界面内部状态（旋转、裁剪框）完全重置。
 */
@Composable
fun ImageCropQueueHost(state: ImageCropQueueState) {
    val current = state.currentImage ?: return
    key(current) {
        CropImageScreen(
            sourceUri = current,
            onCropComplete = state::onCropComplete,
            onCancel = state::onCancel,
        )
    }
}
