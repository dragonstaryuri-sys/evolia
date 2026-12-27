package me.rerere.rikkahub.tts

import me.rerere.tts.text.TtsTokens

/**
 * 流式自动朗读的「安全分句」处理器。
 *
 * 核心思想：区分三个概念——
 * 1. 已经生成的文本（Flow 全文）；
 * 2. 已经确认安全、可以提交朗读的文本（committedIndex 之前）；
 * 3. 尚未确认安全、需要继续等待的尾部文本（pending）。
 *
 * [committedIndex] 表示「已经确认安全并提交给朗读流程的原始文本位置」：
 * - 不完整 / 可能仍在增长的 Token（URL、文件名、路径、版本号等）绝不提前提交；
 * - 未确认内容不丢弃、不重复提交，保留到下一轮 Flow 更新继续分析；
 * - 每轮只从 committedIndex 起增量分析 pending 区域，不重扫整条消息。
 *
 * 状态由调用方按消息持有：切换消息 / 重新生成 / 关闭自动朗读时创建新实例或 reset，
 * 不同消息之间不会共享 pending 文本。
 */
class TtsStreamingTextProcessor {

    /** 已确认安全并提交朗读的原始文本位置（随提交推进）。 */
    var committedIndex: Int = 0
        private set

    /** 重置提交游标（消息切换 / 历史消息跳过 / 重新生成时使用）。 */
    fun reset(committedTo: Int = 0) {
        committedIndex = committedTo
    }

    /**
     * 处理一轮 Flow 更新。
     *
     * @param fullText 当前消息的完整原始文本（非增量）
     * @param generationDone 生成任务是否已结束（结束时允许对句点做最终判断，
     *        但尾部文本仍应交给 [flush] 做完整清洗后提交）
     * @return 本轮新确认安全、可提交朗读的句子列表（含终止符、已 trim、保持顺序）
     */
    fun process(fullText: String, generationDone: Boolean = false): List<String> {
        if (fullText.length < committedIndex) {
            // 同一消息 ID 文本缩短：视为重新生成，从头重读，避免漏读新内容
            committedIndex = 0
        }
        if (fullText.length == committedIndex) return emptyList()

        val region = fullText.substring(committedIndex)
        if (region.isEmpty()) return emptyList()

        val boundaries = findSafeBoundaries(region, generationDone)
        if (boundaries.isEmpty()) return emptyList()

        val last = boundaries.last()
        val committedText = region.substring(0, last + 1)
        committedIndex += last + 1

        val sentences = mutableListOf<String>()
        var start = 0
        for (b in boundaries) {
            val s = committedText.substring(start, b + 1).trim()
            if (s.isNotEmpty()) sentences.add(s)
            start = b + 1
        }
        return sentences
    }

    /**
     * 生成结束时的最终 Flush：把剩余 pending 文本整体交还调用方。
     * 返回文本仍需经过 TtsTextPreprocessor 完整清洗后才能进入 TTS，
     * 不能原样朗读。
     */
    fun flush(fullText: String): String {
        if (fullText.length < committedIndex) committedIndex = 0
        val remaining = fullText.substring(committedIndex)
        committedIndex = fullText.length
        return remaining.trim()
    }

    /**
     * 在 pending 区域内寻找「安全分句边界」。
     *
     * 规则：
     * - 终止符位于 URL / 路径 / 文件名 / 裸域名 / UUID / 版本号 / 日期等保护区间内部时，
     *   一律不作为边界（config.json 的句点、URL 查询串的 ? 等）；
     * - 英文句点后紧跟字母、数字、下划线或斜杠时不是边界（可能仍在 Token 内部）；
     * - 英文句点位于本轮更新末尾且生成未结束时不是边界（下一轮可能变成 v1.2、
     *   Hello.js 等），等待更多文本到达后再判断；
     * - 其余终止符（。！？；;\n 及句点+空白）视为候选边界。
     */
    private fun findSafeBoundaries(region: String, generationDone: Boolean): List<Int> {
        val protectedRanges = TtsTokens.findProtectedRanges(region)
        val boundaries = mutableListOf<Int>()
        var rangeIdx = 0
        for (i in region.indices) {
            while (rangeIdx < protectedRanges.size && protectedRanges[rangeIdx].last < i) rangeIdx++
            if (region[i] !in TERMINATORS) continue
            if (rangeIdx < protectedRanges.size && protectedRanges[rangeIdx].first <= i) continue // 区间内

            if (region[i] == '.') {
                val next = region.getOrNull(i + 1)
                if (next != null && (next.isLetterOrDigit() || next == '_' || next == '/')) continue
                if (next == null && !generationDone) continue // 流式边界：暂缓提交
            }
            boundaries.add(i)
        }
        return boundaries
    }

    companion object {
        /** 与历史自动朗读一致的终止符集合：。！？；\n . ! ? ; */
        private val TERMINATORS = charArrayOf('。', '！', '？', '；', '\n', '.', '!', '?', ';')
    }
}
