package me.rerere.tts.controller

import me.rerere.tts.text.TtsTokens

/**
 * Split long text into speakable chunks with punctuation-aware grouping.
 *
 * Token-aware：URL、文件路径、文件名、UUID、版本号/日期等机器信息 Token 内部的
 * 标点（尤其是英文句点）不触发切分，避免把 config.json、example.com/docs 这类
 * 内容拆碎；正常中英文句子仍按标点切分，maxChunkLength 合并逻辑保持不变。
 */
class TextChunker(
    private val maxChunkLength: Int = 150
) {
    fun split(text: String): List<TtsChunk> {
        if (text.isBlank()) return emptyList()

        val paragraphs = text.split("\n\n")

        val chunks = paragraphs.flatMap { paragraph ->
            if (paragraph.isBlank()) emptyList() else {
                splitParagraphAtSafePunctuation(paragraph)
                    .asSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .fold(mutableListOf<StringBuilder>()) { acc, seg ->
                        if (acc.isEmpty() || acc.last().length + seg.length > maxChunkLength) {
                            acc.add(StringBuilder(seg))
                        } else {
                            acc.last().append(seg)
                        }
                        acc
                    }
                    .map { it.toString() }
            }
        }

        return chunks.mapIndexed { index, value ->
            TtsChunk(text = value, index = index)
        }
    }

    /**
     * 按标点切分段落，但保护区间（URL/路径/文件名/UUID/版本号/日期）内部的标点不切。
     * 语义与旧的 lookbehind 正则一致：在标点「之后」切开，标点保留在前一段末尾。
     */
    private fun splitParagraphAtSafePunctuation(paragraph: String): List<String> {
        val protectedRanges = TtsTokens.findProtectedRanges(paragraph)
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var rangeIdx = 0
        for ((i, ch) in paragraph.withIndex()) {
            // 区间按 first 升序且互不重叠；跳过已经全部位于 i 之前的区间
            while (rangeIdx < protectedRanges.size && protectedRanges[rangeIdx].last < i) rangeIdx++
            val protectedNow = rangeIdx < protectedRanges.size && protectedRanges[rangeIdx].first <= i
            sb.append(ch)
            if (ch in PUNCTUATION && !protectedNow) {
                out.add(sb.toString())
                sb.clear()
            }
        }
        if (sb.isNotEmpty()) out.add(sb.toString())
        return out
    }

    companion object {
        /** 与历史版本一致的分块标点集：。！？，、：;.!?:,\n */
        private val PUNCTUATION = charArrayOf('。', '！', '？', '，', '、', '：', ';', '.', '!', '?', ':', ',', '\n')
    }
}

data class TtsChunk(
    val id: java.util.UUID = java.util.UUID.randomUUID(),
    val index: Int,
    val text: String
)
