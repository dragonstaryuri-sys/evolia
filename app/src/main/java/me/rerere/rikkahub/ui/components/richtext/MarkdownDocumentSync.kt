package me.rerere.rikkahub.ui.components.richtext

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.text.SpanStyle

/**
 * Markdown 正文「阅读联动」挂载点：目录跳转 / 搜索高亮 / 当前章节同步都通过这里。
 *
 * 设计目标：对 [MarkdownBlock] 的现有渲染路径**零侵入默认行为**——
 * 当 [LocalDocumentSync] 未提供（聊天气泡等老路径），所有回调都是 no-op，
 * 不产生任何额外布局测量或高亮 span。
 *
 * 仅当 [MarkdownDocumentViewer] 等阅读组件提供了 sync 时：
 * - 顶层块（标题/段落/代码块/表格/引用/分割线）在 `onGloballyPositioned` 时上报
 *   自己的 `startOffset → 布局 Y`，供「按原文 offset 平滑滚动」使用；
 * - 段落文本在构建 AnnotatedString 时，若命中当前搜索关键词，叠一层高亮 SpanStyle。
 */
class MarkdownDocumentSync(
    /** 当前搜索关键词（preProcess 文本空间）。null/空 = 不高亮。 */
    val highlightQuery: String?,
    /** 搜索命中的偏移列表（preProcess 文本空间），用于在叶子文本里计算本地 span。 */
    val highlightRanges: List<IntRange>,
    /** 高亮背景样式。 */
    val highlightStyle: SpanStyle,
) {
    /** 顶层块 startOffset → 在正文滚动容器里的当前 Y（px，相对正文 Column 顶部）。 */
    val blockOffsets: SnapshotStateMap<Int, Float> = mutableStateMapOf()

    /**
     * 由正文渲染层（MarkdownBlock）在每个顶层块 onGloballyPositioned 时调用。
     * @param startOffset 顶层块在 preProcess 文本中的 startOffset
     * @param yOffset 该块顶部相对正文 Column 顶部的 y（px）
     */
    fun onBlockPositioned(startOffset: Int, yOffset: Float) {
        blockOffsets[startOffset] = yOffset
    }

    /** 文档内容变化后清空旧位置映射，避免 stale Y。 */
    fun clearPositions() {
        blockOffsets.clear()
    }
}

val LocalDocumentSync = compositionLocalOf<MarkdownDocumentSync?> { null }

/**
 * 段落文本构建高亮：如果当前 sync 提供了命中偏移列表，
 * 把「叶子文本 startOffset + 本地区间」映射回 preProcess 文本空间，
 * 判断该本地字符是否落在某个命中区间内。
 *
 * 返回 null 表示无需高亮（保持原有 AnnotatedString 不变）。
 */
fun MarkdownDocumentSync?.highlightRangesForLeaf(
    leafStartOffset: Int,
    leafTextLength: Int,
): List<IntRange>? {
    val sync = this ?: return null
    if (sync.highlightRanges.isEmpty()) return null
    val leafRange = leafStartOffset until (leafStartOffset + leafTextLength)
    val localRanges = sync.highlightRanges.mapNotNull { hit ->
        val intersected = hit.intersect(leafRange) ?: return@mapNotNull null
        // 转成叶子本地坐标
        (intersected.first - leafStartOffset) until (intersected.last - leafStartOffset + 1)
    }
    return localRanges.ifEmpty { null }
}

private fun IntRange.intersect(other: IntRange): IntRange? {
    val start = maxOf(this.first, other.first)
    val end = minOf(this.last, other.last)
    return if (start <= end) start..end else null
}
