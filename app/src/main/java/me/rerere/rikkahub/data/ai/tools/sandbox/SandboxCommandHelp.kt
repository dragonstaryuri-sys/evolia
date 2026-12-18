package me.rerere.rikkahub.data.ai.tools.sandbox

/**
 * sandbox_command 帮助文本（纯数据，供 help / help <command> 使用）。
 *
 * 帮助按需返回：无参 help 只返回命令总览；help <command> 返回单命令详细说明，
 * 不在每次工具调用时重复输出全部文档。
 */
object SandboxCommandHelp {

    data class CommandHelp(
        val name: String,
        val purpose: String,
        val usage: String,
        val options: String,
        val examples: List<String>,
        val notes: List<String>,
    )

    val commands: List<CommandHelp> = listOf(
        CommandHelp(
            name = "ls",
            purpose = "列出沙盒目录内容，帮助了解文件结构（不读取文件内容）。",
            usage = "ls [目录] [-R]",
            options = "-R 递归列出子目录",
            examples = listOf("ls", "ls chapters/", "ls -R ."),
            notes = listOf("输出按目录优先排序，条目过多时截断并提示。"),
        ),
        CommandHelp(
            name = "find",
            purpose = "按文件名模式 / 类型递归查找文件或目录。",
            usage = "find [路径] [-name 模式] [-type f|d] [-o ...]",
            options = "-name 文件名 Glob 模式（如 *.md）；-type f 只找文件，-type d 只找目录；" +
                "-o 分隔多个 -name 模式（逻辑或）",
            examples = listOf(
                "find .",
                "find . -name \"*.md\"",
                "find / -name \"*.md\"",
                "find . -name \"chapter_*.md\" -type f",
                "find . -name \"*radio*\" -o -name \"*topics*\"",
            ),
            notes = listOf(
                "结果最多 200 条，超出会截断提示。",
                "路径遵循 chroot 语义：/ 即沙盒根（等价于 .），/a/b.md 等价于 a/b.md。",
            ),
        ),
        CommandHelp(
            name = "rg",
            purpose = "在沙盒文本文件中做关键词 / 正则全文搜索（定位用，非语义搜索）。",
            usage = "rg [选项] <模式> [路径]",
            options = "-n 显示行号；-i 忽略英文大小写；-l 只列出命中的文件名（不列行内容）；" +
                "-C N 显示前后各 N 行上下文；-A N 后文；-B N 前文；-g \"Glob\" 过滤文件名。" +
                "带值短选项支持附值：-C3 / -A6 / -B2 / -g*.md 等价于 -C 3 / -A 6 / -B 2 / -g \"*.md\"；" +
                "布尔选项可连写（-ni）",
            examples = listOf(
                "rg \"关键词\" .",
                "rg -n -C 3 \"隐瞒身份\" chapters/",
                "rg -n -A6 \"关键词\" books/",
                "rg -i \"keyword\" . -g \"*.md\"",
                "rg -l \"关键词\" .",
                "rg \"关键词1|关键词2\" .",
            ),
            notes = listOf(
                "模式为 Java 正则；中文直接匹配。",
                "默认跳过二进制文件；命中数与输出总量有上限，超出会提示缩小范围。",
                "搜索结果只是定位信息，修改原文或理解完整情节前应再用 cat 精读。",
                "路径遵循 chroot 语义：/ 即沙盒根（等价于 .）。",
            ),
        ),
        CommandHelp(
            name = "cat",
            purpose = "读取文件：全文、指定行范围或 Markdown 章节。",
            usage = "cat <文件> [--lines 起始:结束] [--section \"标题\"]",
            options = "--lines a:b 读取第 a 到 b 行（1 开始，含端点）；--section 读取指定 Markdown 标题及其子标题内容",
            examples = listOf(
                "cat story_summary.md",
                "cat timeline.md --lines 20:50",
                "cat story.md --section \"人物关系\"",
            ),
            notes = listOf(
                "全文超过输出上限时截断并明确提示，可用 --lines / --section 继续读取。",
                "--lines 支持空格与等号两种写法（--lines 20:50 / --lines=20:50）；不支持 --lines20:50（缺分隔符会直接报错）。",
                "--section 在标题重名时返回全部命中行号，可结合上下文进一步指定。",
            ),
        ),
        CommandHelp(
            name = "mkdir",
            purpose = "创建目录（自动创建父目录），支持一次创建多个。",
            usage = "mkdir <目录1> [目录2] ...",
            options = "无",
            examples = listOf(
                "mkdir characters/",
                "mkdir novels/characters/ chapters/ outlines/",
            ),
            notes = listOf("目录已存在时返回明确结果，不视为失败；某个目录失败不影响其余目录继续创建。新建目录名仅支持 ASCII 字符（英文/数字/_-.()），不支持中文，请用英文或拼音命名。"),
        ),
        CommandHelp(
            name = "mv",
            purpose = "移动或重命名文件；目标为目录时并入，支持通配符批量移动。",
            usage = "mv <源文件...> <目标路径>",
            options = "无",
            examples = listOf(
                "mv draft.md chapters/draft.md",
                "mv draft.md chapters/",
                "mv cover*.png covers/",
                "mv a.png b.png c.png covers/",
            ),
            notes = listOf(
                "仅支持文件，不支持移动目录。",
                "目标为已存在的目录时并入该目录（如 mv draft.md chapters/ 等价于 mv draft.md chapters/draft.md）；目标是已存在的文件时拒绝覆盖。",
                "源参数支持 * 与 ? 通配符（仅匹配所在目录一层，不支持 ** 递归）；多源与通配移动要求目标为已存在的目录。",
                "通配单参数最多匹配 200 个文件；单个文件移动失败不影响其余文件继续移动。",
            ),
        ),
        CommandHelp(
            name = "rm",
            purpose = "删除文件。",
            usage = "rm <文件>",
            options = "无",
            examples = listOf("rm draft.md"),
            notes = listOf("第一阶段仅支持删除文件，不支持递归删除目录。"),
        ),
        CommandHelp(
            name = "write",
            purpose = "覆盖写入文件（不存在则创建，自动创建父目录）。",
            usage = "write <文件> --content=正文",
            options = "--content= 之后到命令末尾的全部文本作为内容（支持多行、引号、Markdown）",
            examples = listOf(
                "write story_summary.md --content=当前剧情已经推进到第三章。",
                "write chapters/chapter_001.md --content=第一章正文",
            ),
            notes = listOf(
                "内容原样写入，不会被解析为选项；写入成功返回文件路径。",
                "新建文件名仅支持 ASCII 字符（英文/数字/_-.()），不支持中文，请用英文或拼音命名；覆盖已有历史中文文件不受影响。",
            ),
        ),
        CommandHelp(
            name = "append",
            purpose = "追加内容到文件末尾（不存在则创建）。",
            usage = "append <文件> --content=正文",
            options = "同 write",
            examples = listOf("append story_summary.md --content=新增剧情内容。"),
            notes = listOf("不覆盖原有内容；内容直接接续在文件末尾。"),
        ),
        CommandHelp(
            name = "convert",
            purpose = "图片格式转换（当前支持 webp → png）。沙箱内 Pillow 无法直接解码 webp，需要处理 webp 图片时先用本命令转出 png。",
            usage = "convert <源文件> [--format png]",
            options = "--format 目标格式（默认 png，目前仅支持 png）",
            examples = listOf(
                "convert user_img_01.webp",
                "convert user_img_01.webp --format png",
            ),
            notes = listOf(
                "源文件必须在沙盒内；源为 png 时返回提示、不重复转换。",
                "输出为 <原名>_converted.png，重名自动追加序号；源文件保留不删除。",
                "输出文件名仅支持 ASCII 字符：源文件名含中文或非 ASCII 时会拒绝转换，可先用 mv 将源文件重命名为英文/拼音。",
                "转换由内置图像解码器完成，失败只报错、不产生半成品文件。",
            ),
        ),
        CommandHelp(
            name = "stat",
            purpose = "查看文件或目录的元信息（类型、大小、修改时间）。",
            usage = "stat [路径]",
            options = "无",
            examples = listOf("stat story_summary.md", "stat chapters/"),
            notes = listOf(
                "目录不递归统计总大小（第一版）。",
                "修改时间以本地时区显示。",
                "路径遵循 chroot 语义：/ 即沙盒根。",
            ),
        ),
        CommandHelp(
            name = "tree",
            purpose = "以树状结构展示沙箱目录（├── / └── 缩进）。",
            usage = "tree [路径] [-L N] [--dirs-only]",
            options = "-L N 限制最大深度；--dirs-only 仅展示目录",
            examples = listOf(
                "tree",
                "tree novel/ -L 2",
                "tree --dirs-only",
            ),
            notes = listOf(
                "默认递归展示，节点数超过 500 时截断并提示。",
                "tree 用于整体结构浏览；find 用于按名检索；ls -R 用于平铺列表。",
                "路径遵循 chroot 语义：/ 即沙盒根。",
            ),
        ),
        CommandHelp(
            name = "cp",
            purpose = "复制普通文件（不支持目录递归复制）。",
            usage = "cp <源文件> <目标路径>",
            options = "无",
            examples = listOf(
                "cp template.md chapter_001.md",
                "cp template.md chapters/",
            ),
            notes = listOf(
                "目标是已存在目录时并入 dst/src.name（与 mv 一致）。",
                "目标是已存在文件时拒绝覆盖。",
                "自动创建目标父目录；源文件保留不删除。",
                "路径遵循 chroot 语义：/ 即沙盒根。",
            ),
        ),
        CommandHelp(
            name = "replace",
            purpose = "精确替换文件中唯一匹配的文本。",
            usage = "replace <文件> --old=旧内容 --new=新内容",
            options = "--old= 旧文本（字面匹配，支持多行、空格、特殊字符）；--new= 新文本",
            examples = listOf(
                "replace a.md --old=苹果 --new=梨",
                "replace a.md --old=旧段落第一行\n第二行 --new=新段落",
            ),
            notes = listOf(
                "默认只允许唯一匹配：0 次返回未找到，多次匹配不修改并提示。",
                "不修改二进制文件；过大文件请先 --lines 分段读取。",
                "路径遵循 chroot 语义：/ 即沙盒根。",
            ),
        ),
        CommandHelp(
            name = "batch",
            purpose = "顺序执行多条白名单子命令（受约束批处理，非真实 Shell）。",
            usage = "batch\\n  <子命令1>\\n  <子命令2>\\n...",
            options = "无",
            examples = listOf(
                """batch
  mkdir novel/chapters
  cp template.md novel/chapters/chapter_001.md""",
            ),
            notes = listOf(
                "白名单：mkdir / cp / mv / rm / find / stat（不允许 write/append/replace/convert）。",
                "最多 20 条子命令；任一条失败立即停止后续，已成功操作保留不回滚。",
                "每条子命令输出截断到 500 字符，超长提示单独执行查看。",
                "不支持管道、重定向、&&、||、嵌套 batch。",
            ),
        ),
    )

    private val byName = commands.associateBy { it.name }

    /** 命令总览（help 无参时）。 */
    fun overview(): String = buildString {
        appendLine("sandbox_command 支持的命令（受控沙盒文件管理，非真实 Shell）：")
        commands.forEach { appendLine("  ${it.usage.padEnd(42)} # ${it.purpose}") }
        appendLine()
        appendLine("通用规则：")
        appendLine("  - 新建文件/目录名仅支持 ASCII 字符（英文字母、数字、_ - . ( ) 与空格），不支持中文，请用英文或拼音命名；历史已有的中文文件可正常读取、搜索、删除、移动")
        appendLine("  - 路径遵循 chroot 语义：/ 即沙盒根（等价于 .），/a/b.md 等价于 a/b.md；")
        appendLine("  - 不允许 Windows 盘符、UNC 路径与 .. 段")
        appendLine("  - 不支持管道 | 、重定向 > < 、命令串联 ; && 、反引号、$()")
        appendLine("  - write/append 正文用 --content= 传递，边界后的文本原样作为内容")
        appendLine("  - 短选项支持组合与附值：-ni 等价 -n -i；-A6 / -C3 / -g*.md 等价 -A 6 / -C 3 / -g \"*.md\"")
        appendLine("  - 长选项与值之间需要空格或等号：--lines 20:50 或 --lines=20:50，不支持 --lines20:50")
        appendLine("  - 输入 help <命令名> 查看该命令的详细用法")
    }

    /** 单命令详细帮助；未知命令返回 null。 */
    fun forCommand(name: String): String? {
        val help = byName[name.lowercase()] ?: return null
        return buildString {
            appendLine("命令：${help.name}")
            appendLine("用途：${help.purpose}")
            appendLine("用法：${help.usage}")
            appendLine("选项：${help.options}")
            appendLine("示例：")
            help.examples.forEach { appendLine("  $it") }
            appendLine("注意：")
            help.notes.forEach { appendLine("  - $it") }
        }.trimEnd()
    }
}
