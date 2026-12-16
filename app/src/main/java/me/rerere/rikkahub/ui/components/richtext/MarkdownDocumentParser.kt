package me.rerere.rikkahub.ui.components.richtext

import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.LeafASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser

/**
 * 文档级阅读能力的纯解析层（章节目录 / 全文搜索）。
 *
 * 设计约束（与 AGENTS.md §11 文案/数据分离一致）：
 * - 本类**不产生任何面向用户的文案**，只输出结构化数据。
 * - 偏移量（[MarkdownHeading.startOffset] / [MarkdownSearchResult.startOffset]）一律
 *   对应「preProcess 后的文本」——这是 [MarkdownBlock] 真正渲染、滚动定位所用的文本，
 *   也是 AST 节点原生偏移量所在的空间。调用方（阅读组件）负责把滚动映射也建在同一文本空间。
 * - 标题识别严格基于 AST 节点（ATX_1..6 + SETEXT_1..2），不在原文上跑正则，
 *   因此代码块/行内代码/段落中的 `#` 天然不会被误识别。
 *
 * 单测入口：app/src/test/.../ui/components/richtext/MarkdownDocumentParserTest.kt
 */

/** 一个标题节点（目录树叶子） */
data class MarkdownHeading(
    val id: String,
    val title: String,
    val level: Int,
    val startOffset: Int,
    val endOffset: Int,
    val parentId: String? = null,
)

/** 一条搜索命中 */
data class MarkdownSearchResult(
    val startOffset: Int,
    val endOffset: Int,
    val blockStartOffset: Int,
    val headingId: String?,
    val snippet: String,
)

/** 一次完整解析产物：标题列表（带 parentId）+ 全文可搜索文本块列表 */
data class MarkdownDocument(
    val headings: List<MarkdownHeading>,
    /** 按文档顺序排列的「可搜索文本块」。每块携带自己在 preProcess 文本中的偏移。 */
    val searchBlocks: List<SearchTextBlock>,
)

/**
 * 一段可被搜索的有效文本（AST 叶子级正文）。
 *
 * @property text 该叶子节点的纯文本（不含 Markdown 语法符号）。
 * @property startOffset 该文本在 preProcess 文本中的起始偏移。
 * @property blockStartOffset 该叶子所属「顶层块」的起始偏移，用于定位滚动目标。
 * @property headingId 该叶子所属最近的祖先标题 id（可能为 null）。
 */
data class SearchTextBlock(
    val text: String,
    val startOffset: Int,
    val blockStartOffset: Int,
    val headingId: String?,
)

private val docFlavour by lazy { GFMFlavourDescriptor(makeHttpsAutoLinks = true, useSafeLinks = true) }
private val docParser by lazy { MarkdownParser(docFlavour) }

/** AST 块级标题类型 → 层级（1..6） */
private val HEADING_TYPE_TO_LEVEL: Map<IElementType, Int> = mapOf(
    MarkdownElementTypes.ATX_1 to 1,
    MarkdownElementTypes.ATX_2 to 2,
    MarkdownElementTypes.ATX_3 to 3,
    MarkdownElementTypes.ATX_4 to 4,
    MarkdownElementTypes.ATX_5 to 5,
    MarkdownElementTypes.ATX_6 to 6,
    MarkdownElementTypes.SETEXT_1 to 1,
    MarkdownElementTypes.SETEXT_2 to 2,
)

/** 顶层可滚动块类型（用于把任意叶子命中归并到「最近顶层块」作为滚动锚点） */
private val TOP_LEVEL_BLOCK_TYPES: Set<IElementType> = setOf(
    MarkdownElementTypes.PARAGRAPH,
    MarkdownElementTypes.CODE_BLOCK,
    MarkdownElementTypes.CODE_FENCE,
    GFMElementTypes.TABLE,
    MarkdownElementTypes.BLOCK_QUOTE,
    MarkdownElementTypes.HTML_BLOCK,
    MarkdownTokenTypes.HORIZONTAL_RULE,
    GFMElementTypes.BLOCK_MATH,
) + HEADING_TYPE_TO_LEVEL.keys

object MarkdownDocumentParser {

    /**
     * 解析一篇 Markdown 文档。
     *
     * @param preprocessedText 与 [MarkdownBlock] 渲染时一致的「preProcess 后文本」。
     *   调用方应传入 `preProcess(rawContent)` 的结果，保证偏移空间一致。
     */
    fun parse(preprocessedText: String): MarkdownDocument {
        val root = docParser.buildMarkdownTreeFromString(preprocessedText)

        // 1. 收集标题
        val headings = mutableListOf<MarkdownHeading>()
        val headingOrdinal = mutableMapOf<Int, Int>()

        root.children.forEach { child ->
            val level = HEADING_TYPE_TO_LEVEL[child.type] ?: return@forEach
            val titleText = extractHeadingText(child, preprocessedText)
            val seen = headingOrdinal.getOrDefault(level, 0)
            headingOrdinal[level] = seen + 1
            headings.add(
                MarkdownHeading(
                    id = "h${level}_$seen",
                    title = titleText.ifBlank { "(untitled)" },
                    level = level,
                    startOffset = child.startOffset,
                    endOffset = child.endOffset,
                    parentId = null,
                )
            )
        }

        // 2. 建立 parentId（最近一个 level 更小的标题）
        val levelStack = ArrayDeque<MarkdownHeading>()
        headings.forEachIndexed { index, h ->
            while (levelStack.isNotEmpty() && levelStack.last().level >= h.level) {
                levelStack.removeLast()
            }
            val parent = levelStack.lastOrNull()
            if (parent != null) {
                headings[index] = h.copy(parentId = parent.id)
            }
            levelStack.addLast(h)
        }

        // 3. 收集搜索文本块
        val blocks = mutableListOf<SearchTextBlock>()

        fun nearestHeadingFor(offset: Int): String? {
            var candidate: MarkdownHeading? = null
            for (h in headings) {
                if (h.startOffset <= offset) candidate = h else break
            }
            return candidate?.id
        }

        fun walk(node: ASTNode, topBlockStart: Int) {
            val newTopBlockStart = if (node.type in TOP_LEVEL_BLOCK_TYPES) node.startOffset else topBlockStart

            when {
                node.type in HEADING_TYPE_TO_LEVEL -> {
                    val leaf = extractHeadingLeaf(node, preprocessedText)
                    if (leaf != null && leaf.text.isNotEmpty()) {
                        blocks.add(
                            SearchTextBlock(
                                text = leaf.text,
                                startOffset = leaf.startOffset,
                                blockStartOffset = node.startOffset,
                                headingId = nearestHeadingFor(node.startOffset),
                            )
                        )
                    }
                }
                node.type == MarkdownElementTypes.CODE_BLOCK ||
                    node.type == MarkdownElementTypes.CODE_FENCE -> {
                    // 代码块整块原文参与搜索（AST 已保证其内部 `#` 不被识别为标题）
                    val raw = preprocessedText.substring(node.startOffset, node.endOffset)
                    blocks.add(
                        SearchTextBlock(
                            text = raw,
                            startOffset = node.startOffset,
                            blockStartOffset = node.startOffset,
                            headingId = nearestHeadingFor(node.startOffset),
                        )
                    )
                    // 不递归进代码块内部，避免重复收集
                }
                node is LeafASTNode -> {
                    if (node.type == MarkdownTokenTypes.TEXT || node.type == MarkdownTokenTypes.ATX_CONTENT) {
                        val text = node.getTextInNode(preprocessedText)
                        if (text.isNotEmpty()) {
                            blocks.add(
                                SearchTextBlock(
                                    text = text,
                                    startOffset = node.startOffset,
                                    blockStartOffset = newTopBlockStart,
                                    headingId = nearestHeadingFor(node.startOffset),
                                )
                            )
                        }
                    }
                }
                else -> {
                    node.children.forEach { walk(it, newTopBlockStart) }
                }
            }
        }

        root.children.forEach { child ->
            walk(child, child.startOffset)
        }

        return MarkdownDocument(headings = headings, searchBlocks = blocks)
    }

    /**
     * 在已解析的文档上执行大小写不敏感的子串搜索。
     * 返回按文档顺序排列的命中列表。
     */
    fun search(document: MarkdownDocument, query: String): List<MarkdownSearchResult> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val result = mutableListOf<MarkdownSearchResult>()
        document.searchBlocks.forEach { block ->
            val text = block.text
            var idx = text.indexOf(q, ignoreCase = true)
            while (idx >= 0) {
                val hitStart = block.startOffset + idx
                val hitEnd = hitStart + q.length
                result.add(
                    MarkdownSearchResult(
                        startOffset = hitStart,
                        endOffset = hitEnd,
                        blockStartOffset = block.blockStartOffset,
                        headingId = block.headingId,
                        snippet = buildSnippet(text, idx, q.length),
                    )
                )
                idx = text.indexOf(q, startIndex = idx + q.length, ignoreCase = true)
            }
        }
        return result
    }

    private fun buildSnippet(blockText: String, hitIndex: Int, hitLen: Int): String {
        val before = blockText.substring(maxOf(0, hitIndex - SNIPPET_RADIUS), hitIndex)
        val hit = blockText.substring(hitIndex, minOf(blockText.length, hitIndex + hitLen))
        val after = blockText.substring(
            minOf(blockText.length, hitIndex + hitLen),
            minOf(blockText.length, hitIndex + hitLen + SNIPPET_RADIUS),
        )
        return "...${before}${hit}${after}..."
    }

    private fun extractHeadingText(node: ASTNode, raw: String): String {
        val leaf = extractHeadingLeaf(node, raw) ?: return ""
        return leaf.text.trim()
    }

    /**
     * 拿到标题对应的「内容叶子」：
     * - ATX：取 ATX_CONTENT 叶子文本（已不含 `#`）
     * - Setext：标题文本本身就是节点内的 TEXT 叶子
     */
    private fun extractHeadingLeaf(node: ASTNode, raw: String): LeafSpan? {
        val atxContent = node.children.firstOrNull { it.type == MarkdownTokenTypes.ATX_CONTENT }
        if (atxContent != null) {
            return LeafSpan(atxContent.getTextInNode(raw), atxContent.startOffset)
        }
        // Setext 标题：标题文本可能是 TEXT 叶子，也可能嵌在子节点里（如链接/强调），
        // 递归收集所有 TEXT 叶子拼接，避免只取第一个导致 (untitled)。
        val textPieces = mutableListOf<Pair<String, Int>>()
        fun collect(n: ASTNode) {
            when {
                n is LeafASTNode && n.type == MarkdownTokenTypes.TEXT -> {
                    textPieces.add(n.getTextInNode(raw) to n.startOffset)
                }
                else -> n.children.forEach { collect(it) }
            }
        }
        collect(node)
        if (textPieces.isNotEmpty()) {
            val combined = textPieces.joinToString(separator = "") { it.first }
            return LeafSpan(combined, textPieces.first().second)
        }
        return null
    }

    private data class LeafSpan(val text: String, val startOffset: Int)

    private fun ASTNode.getTextInNode(text: String): String =
        text.substring(startOffset, endOffset)

    private const val SNIPPET_RADIUS = 24
}
