package me.rerere.tts.text

/**
 * TTS 朗读文本的机器信息 Token 识别（纯 Kotlin，供 tts / app 两个模块共享）。
 *
 * 职责：识别不应被句点/标点切分的机器信息片段（URL、文件路径、文件名、裸域名、
 * UUID、版本号、日期），输出「保护区间」。
 *
 * 使用方：
 * - [TextChunker]：保护区间内部的标点不再触发分块，避免把 config.json / URL 拆碎；
 * - app 模块 TtsStreamingTextProcessor：流式自动朗读的安全分句边界判断；
 * - [TtsMachineTextFilter]：基于同一套识别结果做朗读前过滤。
 *
 * 全部为本地正则识别，不调用 AI、不发起网络请求。
 */
object TtsTokens {

    /**
     * 文件扩展名白名单（文件名识别用）。
     * 仅作为初始识别范围，按需维护，避免无限扩大。
     */
    val FILE_EXTENSIONS: Set<String> = setOf(
        // 文档
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "csv", "epub", "log",
        // 图片
        "png", "jpg", "jpeg", "webp", "gif", "svg", "ico", "bmp", "heic",
        // 音视频
        "mp3", "wav", "m4a", "flac", "aac", "ogg", "opus", "mp4", "mov", "avi", "mkv", "webm",
        // 代码与配置
        "kt", "kts", "java", "py", "js", "jsx", "ts", "tsx", "c", "h", "cpp", "hpp", "cs",
        "go", "rs", "rb", "php", "swift", "sh", "bat", "ps1", "lua", "sql", "dart", "gradle",
        "json", "xml", "yaml", "yml", "toml", "properties", "ini", "cfg", "conf",
        "html", "htm", "css", "scss", "vue",
        // 压缩与安装包
        "zip", "rar", "7z", "tar", "gz", "apk", "aab", "jar"
    )

    // —— 常量字符类片段（避免各正则重复书写） ——

    /**
     * Token 主体禁止出现的字符：空白、中文标点、引号与括号。
     * 注意：半角的 . , ; : ? ! & = 允许出现在主体中（域名点分、URL 查询串等），
     * 仅在尾部字符类中排除，避免吞掉句尾标点。
     */
    private const val TOKEN_BODY_EXCLUDE = "，。、；：！？；\\s\\u3000<>\"'`()\\[\\]{}【】《》|"

    /** Token 尾部额外禁止的字符（句尾的英文标点不得被吞进 Token）。 */
    private const val TOKEN_TAIL_EXCLUDE = "$TOKEN_BODY_EXCLUDE.,;:!?"

    /**
     * URL：scheme:// 或 www. 开头。
     * - 主体禁止空格/中文标点/常见括号，天然在「尾部中文句号」前停下；
     * - 末字符不得是半角句点/逗号等标点，避免吞掉句子结束符。
     */
    val URL_REGEX = Regex(
        "(?:[A-Za-z][A-Za-z0-9+.-]{1,31}://|www\\.)" +
            "[^$TOKEN_BODY_EXCLUDE]+" +
            "[^$TOKEN_TAIL_EXCLUDE]"
    )

    /** Windows 绝对路径：C:\\xxx 或 C:/xxx。 */
    val WIN_PATH_REGEX = Regex("[A-Za-z]:[\\\\/][^$TOKEN_BODY_EXCLUDE]+")

    /** UNC 路径：\\\\server\\share\\file。 */
    val UNC_PATH_REGEX = Regex("\\\\\\\\[^$TOKEN_BODY_EXCLUDE]+")

    /**
     * Unix 绝对路径：/segment/segment[/file]。
     * 首段限定 ASCII 文件名字符，避免把「和/或」「3/4」之类的普通斜杠误判为路径。
     */
    val UNIX_PATH_REGEX = Regex("/(?:[A-Za-z0-9._~@%+-]+/)+[A-Za-z0-9._~@%+-]+")

    /** 标准 UUID（不校验版本位）。 */
    val UUID_REGEX = Regex(
        "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
    )

    /**
     * 文件名：word[.word]*.ext（ext 在白名单内），支持中文名与多级点（report.final.v2.pdf）。
     * ext 后不得紧跟字母数字，避免 "config.jsonx" 之类被部分匹配。
     */
    private val FILENAME_EXT_PATTERN: String =
        FILE_EXTENSIONS.sortedByDescending { it.length }.joinToString("|")

    private val FILENAME_REGEX = Regex(
        "[A-Za-z0-9_\\-\\u4e00-\\u9fff]{1,80}" +
            "(?:\\.[A-Za-z0-9_\\-\\u4e00-\\u9fff]{1,24})*" +
            "\\.($FILENAME_EXT_PATTERN)(?![A-Za-z0-9])"
    )

    /**
     * 裸域名：example.com、api.example.com（仅用于「分句保护」，不用于过滤）。
     * 前向/后向断言避免吃进 email 或更大单词。
     */
    private val DOMAIN_REGEX = Regex(
        "(?<![A-Za-z0-9_@.\\-])" +
            "[A-Za-z0-9][A-Za-z0-9\\-]*(?:\\.[A-Za-z0-9\\-]+)*" +
            "\\.[A-Za-z]{2,24}" +
            "(?![A-Za-z0-9\\-])"
    )

    /**
     * 版本号 / 数字日期：v1.2.3、1.2.3、2026.12.25。
     * 仅用于「分句保护」，这些内容有语义，不做过滤。
     */
    private val VERSION_REGEX = Regex(
        "(?<![A-Za-z0-9])(?:[vV]\\d+|\\d+)(?:\\.\\d+)+(?![A-Za-z0-9])"
    )

    /** 全部保护性正则。 */
    private val PROTECT_REGEXES = listOf(
        URL_REGEX, WIN_PATH_REGEX, UNC_PATH_REGEX, UNIX_PATH_REGEX,
        UUID_REGEX, FILENAME_REGEX, DOMAIN_REGEX, VERSION_REGEX
    )

    /**
     * 计算文本中所有「受保护区间」的并集（已排序、已合并重叠区间）。
     * 区间内部出现的标点（如 config.json 中的句点、URL 中的 ? & /）不得触发分句。
     */
    fun findProtectedRanges(text: String): List<IntRange> {
        if (text.isEmpty()) return emptyList()
        val raw = mutableListOf<IntRange>()
        for (regex in PROTECT_REGEXES) {
            for (m in regex.findAll(text)) raw.add(m.range)
        }
        if (raw.isEmpty()) return emptyList()
        raw.sortBy { it.first }
        val merged = mutableListOf<IntRange>()
        var current = raw[0]
        for (i in 1 until raw.size) {
            val next = raw[i]
            current = if (next.first <= current.last + 1) {
                IntRange(current.first, maxOf(current.last, next.last))
            } else {
                merged.add(current)
                next
            }
        }
        merged.add(current)
        return merged
    }

    /** 判断区间列表中是否覆盖指定下标。 */
    fun isIndexProtected(ranges: List<IntRange>, index: Int): Boolean {
        for (r in ranges) {
            if (index >= r.first && index <= r.last) return true
            if (r.first > index) break
        }
        return false
    }

    /** 文件名匹配（含扩展名捕获组 1），供传输语境判断使用。 */
    fun findFilenameMatches(text: String): List<MatchResult> = FILENAME_REGEX.findAll(text).toList()
}
