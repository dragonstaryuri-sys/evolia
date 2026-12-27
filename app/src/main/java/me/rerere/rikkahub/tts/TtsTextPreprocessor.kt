package me.rerere.rikkahub.tts

import me.rerere.rikkahub.data.datastore.TtsFilterMode
import me.rerere.rikkahub.data.datastore.TtsTextFilterRule
import me.rerere.rikkahub.utils.stripMarkdown
import me.rerere.tts.text.TtsMachineTextFilter

// 只匹配 emoji 实际所在的 Unicode 区块。
// 注意：不要写成 [\uD83C-\uDBFF\uDC00-\uDFFF]——JDK/Android 正则会把该字符类解析成
// [\uD83C-\uFFFF]，从而误删全角标点（U+FF00–FFEF）、全角字母数字与生僻字。
// （自 ui/hooks/TTS.kt 迁移而来，行为不变，见 TtsEmojiFilterTest。）
internal val EMOJI_REGEX = Regex(
    "[\\x{1F000}-\\x{1FAFF}]|[\\u2600-\\u27BF]|[\\u2B00-\\u2BFF]|[\\uFE0F\\u20E3]|[\\x{E0020}-\\x{E007F}]"
)

/**
 * TTS 统一文本预处理层。
 *
 * 对「已经取得的完整文本」做一次性清洗，输出最终适合朗读的文本。职责边界：
 * - 不负责流式状态管理（那是 TtsStreamingTextProcessor 的事）；
 * - 不修改原始消息 / 数据库存储 / 聊天 UI 展示 / Agent 上下文，仅影响传入 TTS 的文本；
 * - 自动朗读与手动朗读共用本层，保证清洗规则一致。
 *
 * 处理顺序（前两步沿用 CustomTtsStateImpl.speak 的既有顺序，行为不变）：
 * 1. 用户自定义 ONLY_READ / SKIP 规则（在 Markdown 剥壳前匹配括号）；
 * 2. Emoji 过滤（设置开启时）；
 * 3. Markdown 剥壳（stripMarkdown：链接保留可读文字、代码块不朗读等）；
 * 4. 机器信息过滤（URL / 绝对路径 / UUID / 传输语境文件名）；
 * 5. 标点与空白收尾清理。
 *
 * 最终文本为空或仅剩无意义标点时返回空串，调用方据此跳过 TTS 合成。
 */
object TtsTextPreprocessor {

    /** 预处理配置（来自 DisplaySetting，测试可自由构造）。 */
    data class Config(
        val filterRules: List<TtsTextFilterRule> = emptyList(),
        val filterEmojis: Boolean = false
    )

    fun preprocess(text: String, config: Config = Config()): String {
        if (text.isBlank()) return ""

        // Step 1+2: 用户自定义规则 + Emoji（保持原有实现与顺序）
        var result = applyUserRules(text, config.filterRules)
        if (config.filterEmojis) {
            result = result.replace(EMOJI_REGEX, "")
        }
        if (result.isBlank()) return ""

        // Step 3: Markdown 剥壳
        result = result.stripMarkdown()
        if (result.isBlank()) return ""

        // Step 4+5: 机器信息过滤 + 收尾清理（幂等）。纯函数层不打日志（JVM 单测环境无
        // android.util.Log），调用前后的日志由 CustomTtsStateImpl.speak 负责。
        return TtsMachineTextFilter.filterForSpeech(result).trim()
    }

    /**
     * 用户自定义 TTS 过滤规则（原 CustomTtsStateImpl.applyTtsTextFilters 的规则部分，
     * 逻辑原样迁移：ONLY_READ 先抽取、SKIP 循环删除、括号字符做全半角柔性匹配）。
     */
    internal fun applyUserRules(text: String, rules: List<TtsTextFilterRule>): String {
        val enabledRules = rules.filter { it.enabled }
        if (enabledRules.isEmpty()) return text

        var result = text

        // Helper to get flexible regex pattern for single char or escaped string
        fun toFlex(s: String): String {
            return when (val trimmed = s.trim()) {
                "(", "（" -> "[\\(\\（]"
                ")", "）" -> "[\\)\\）]"
                "[", "【" -> "[\\[\\【]"
                "]", "】" -> "[\\]\\】]"
                "{", "｛" -> "[\\{\\｛]"
                "}", "｝" -> "[\\}\\｝]"
                "<", "《" -> "[\\<\\《]"
                ">", "》" -> "[\\>\\》]"
                else -> Regex.escape(trimmed)
            }
        }

        // Helper to resolve start/end patterns intelligently
        fun resolvePatterns(rule: TtsTextFilterRule): Pair<String, String> {
            val p = rule.pattern.trim()
            val ep = rule.endPattern?.trim()?.takeIf { it.isNotBlank() }

            var startPart = p
            var endPart = ep ?: p

            if (ep == null) {
                // If single bracket char, find its pair
                if (p.length == 1) {
                    endPart = when (p) {
                        "(" -> ")"; "（" -> "）"; "[" -> "]"; "【" -> "】"
                        "{" -> "}"; "｛" -> "｝"; "<" -> ">"; "《" -> "》"
                        else -> p
                    }
                }
                // If pair string like "()" or "（ ）" or "( )"
                else if (p.contains(" ") || p.length == 2) {
                    val parts = if (p.contains(" ")) p.split(Regex("\\s+")) else listOf(p[0].toString(), p[1].toString())
                    if (parts.size == 2) {
                        startPart = parts[0]
                        endPart = parts[1]
                    }
                }
            }

            return toFlex(startPart) to toFlex(endPart)
        }

        // 1. Apply ONLY_READ rules first (while brackets are still present)
        val onlyReadRules = enabledRules.filter { it.mode == TtsFilterMode.ONLY_READ }
        if (onlyReadRules.isNotEmpty()) {
            val extracted = StringBuilder()
            for (rule in onlyReadRules) {
                val (s, e) = resolvePatterns(rule)
                val regex = Regex("$s(.*?)$e", RegexOption.DOT_MATCHES_ALL)
                val matches = regex.findAll(result).toList()
                matches.forEach { match ->
                    if (extracted.isNotEmpty()) extracted.append(" ")
                    extracted.append(match.groupValues[1])
                }
            }
            if (extracted.isNotEmpty()) {
                result = extracted.toString()
            } else {
                result = ""
            }
        }

        // 2. Apply SKIP rules (while brackets are still present)
        val skipRules = enabledRules.filter { it.mode == TtsFilterMode.SKIP }
        for (rule in skipRules) {
            val (s, e) = resolvePatterns(rule)
            val regex = Regex("$s.*?$e", RegexOption.DOT_MATCHES_ALL)
            var lastResult: String
            do {
                lastResult = result
                result = result.replace(regex, "")
            } while (result != lastResult)
        }

        return result
    }
}
