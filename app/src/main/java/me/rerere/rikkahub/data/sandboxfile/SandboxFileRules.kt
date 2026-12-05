package me.rerere.rikkahub.data.sandboxfile

/**
 * 沙箱文件管理的纯决策函数集合。
 *
 * 不依赖任何 Android API（android.util.Log 未 mock，单测跑纯 JVM），全部逻辑可单测固化。
 */
object SandboxFileRules {

    /** 图片类扩展名白名单（作为 MIME 之外的辅助判断） */
    private val IMAGE_EXTENSIONS = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif"
    )

    /** 稳定文件 ID 的来源前缀（buildStableFileId / parseStableFileId 共用） */
    private const val ID_PREFIX_SANDBOX = "sandbox:"
    private const val ID_PREFIX_IMAGE = "image:"
    private const val ID_PREFIX_UPLOAD = "upload:"

    /**
     * 扫描时应跳过的条目名：隐藏文件、Python 缓存与明显的临时/中间产物。
     */
    fun shouldSkipEntry(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed.startsWith(".")) return true
        if (trimmed.equals("__pycache__", ignoreCase = true)) return true
        val lower = trimmed.lowercase()
        if (lower.endsWith(".pyc")) return true
        if (lower.endsWith(".pyo")) return true
        if (lower.endsWith(".tmp")) return true
        if (lower.endsWith(".part")) return true
        return false
    }

    /**
     * 规范化相对路径：统一 '/' 分隔、去首尾分隔符、折叠连续分隔符。
     */
    fun normalizeRelativePath(relativePath: String): String {
        return relativePath.replace('\\', '/').trim('/').replace(Regex("/{2,}"), "/")
    }

    /**
     * 稳定文件 ID = 来源前缀 + 规范化后的相对路径。
     * 同一文件在多次扫描间保持稳定；不同文件（大小写敏感文件系统）不会撞号；
     * 来源前缀保证两个来源目录的同名相对路径不冲突。
     */
    fun buildStableFileId(source: SandboxFileSource, relativePath: String): String {
        val prefix = when (source) {
            SandboxFileSource.PYTHON_SANDBOX -> ID_PREFIX_SANDBOX
            SandboxFileSource.GENERATED_IMAGE -> ID_PREFIX_IMAGE
            SandboxFileSource.USER_UPLOAD -> ID_PREFIX_UPLOAD
        }
        return "$prefix${normalizeRelativePath(relativePath)}"
    }

    /**
     * 逆向解析 [buildStableFileId] 生成的稳定文件 ID。
     * @return (来源, 相对路径)；格式非法（无前缀 / 前缀后为空）返回 null
     */
    fun parseStableFileId(fileId: String): Pair<SandboxFileSource, String>? {
        val prefix = when {
            fileId.startsWith(ID_PREFIX_SANDBOX) -> ID_PREFIX_SANDBOX
            fileId.startsWith(ID_PREFIX_IMAGE) -> ID_PREFIX_IMAGE
            fileId.startsWith(ID_PREFIX_UPLOAD) -> ID_PREFIX_UPLOAD
            else -> return null
        }
        val source = when (prefix) {
            ID_PREFIX_SANDBOX -> SandboxFileSource.PYTHON_SANDBOX
            ID_PREFIX_UPLOAD -> SandboxFileSource.USER_UPLOAD
            else -> SandboxFileSource.GENERATED_IMAGE
        }
        val relativePath = fileId.removePrefix(prefix)
        if (relativePath.isEmpty()) return null
        return source to relativePath
    }

    /**
     * 从来源根目录下相对路径推导第一级子目录名。
     * 文件直接位于根目录（无目录层级）时返回 null。
     * 子目录语义随布局演进：新沙箱布局为助手 id，旧布局为会话 id。
     */
    fun deriveTopLevelDir(relativePath: String): String? {
        val normalized = normalizeRelativePath(relativePath)
        val segments = normalized.split('/')
        return if (segments.size >= 2) segments.first() else null
    }

    /**
     * 稳定目录 ID = 来源前缀 + 规范化相对路径 + 尾部 '/'。
     * 尾部 '/' 与文件 ID 区分，保证目录与同名文件不撞号；多次扫描间保持稳定。
     */
    fun buildStableDirId(source: SandboxFileSource, relativePath: String): String {
        return buildStableFileId(source, normalizeRelativePath(relativePath)) + "/"
    }

    /**
     * 目录相对路径对应的第一级子目录名。
     * 目录必然位于来源根目录之内（扫描不收集根目录本身），故首段即分组目录：
     * 第一级目录（助手目录本身）返回自身名字，更深层目录返回助手目录名。
     */
    fun deriveTopLevelDirOfDir(relativePath: String): String {
        val normalized = normalizeRelativePath(relativePath)
        return normalized.substringBefore('/', missingDelimiterValue = normalized)
    }

    /**
     * 路径安全校验：目标路径必须位于沙箱根目录内部（严格内部，不允许等于根目录本身）。
     *
     * 传入的是规范化（canonical）路径；'/' 分隔。
     * 防御：
     * - "../" 路径穿越（canonical 化后表现为不在根内）
     * - 前缀相同的兄弟目录（如 /root2 与 /root：startsWith 命中但下一字符不是 '/'）
     * - 根目录本身
     */
    fun isPathInsideSandbox(rootCanonicalPath: String, targetCanonicalPath: String): Boolean {
        val root = normalizeAbsolutePath(rootCanonicalPath)
        val target = normalizeAbsolutePath(targetCanonicalPath)
        if (root.isEmpty() || target.isEmpty()) return false
        if (target == root) return false
        if (!target.startsWith(root)) return false
        // target 必须以 root + '/' 开头，排除 /sandbox2 这类前缀撞车的兄弟目录
        return target.length > root.length && target[root.length] == '/'
    }

    /**
     * 绝对路径规范化（纯字符串处理，canonical 化由调用方完成）。
     */
    private fun normalizeAbsolutePath(path: String): String {
        val normalized = path.replace('\\', '/')
        return normalized.trimEnd('/').ifEmpty { "/" }
    }

    /**
     * MIME 是否为图片类型。
     */
    fun isImageMime(mimeType: String?): Boolean {
        return mimeType != null && mimeType.lowercase().startsWith("image/")
    }

    /**
     * 扩展名是否为图片类扩展名。
     */
    fun isImageExtension(extension: String?): Boolean {
        if (extension.isNullOrBlank()) return false
        return extension.trimStart('.').lowercase() in IMAGE_EXTENSIONS
    }

    // ------------------------------------------------------------------
    // 文本编辑（md/markdown/txt）
    // ------------------------------------------------------------------

    /** 可在应用内编辑/预览的文本扩展名白名单（小写比对） */
    private val EDITABLE_TEXT_EXTENSIONS = setOf(
        "md", "markdown", "txt",
        "py", "csv", "json", "log", "xml", "yaml", "yml",
        "js", "ts", "java", "kt", "css", "sql", "sh"
    )

    /** 可编辑文本文件的大小上限（1 MB）：超限不整读，避免大文件拖垮编辑器 */
    const val MAX_EDITABLE_TEXT_BYTES: Long = 1L shl 20

    /** 扩展名是否属于可编辑的文本文件白名单 */
    fun isEditableTextFile(extension: String?): Boolean {
        if (extension.isNullOrBlank()) return false
        return extension.trimStart('.').lowercase() in EDITABLE_TEXT_EXTENSIONS
    }

    /**
     * 综合判定文件分类：
     * 1. 文件头可识别 → 以文件头为准（内容优先，防止伪装扩展名/伪装 MIME）；
     * 2. 文件头不可识别 → 按 MIME / 扩展名辅助判断；
     * 3. 都不可识别 → 归入其他文件（不忽略）。
     *
     * @param header 文件头字节（前若干字节，可为 null 表示无法读取）
     */
    fun decideCategory(extension: String?, mimeType: String?, header: ByteArray?): SandboxFileCategory {
        when (categoryFromHeader(header)) {
            SandboxFileCategory.IMAGE -> return SandboxFileCategory.IMAGE
            SandboxFileCategory.OTHER -> return SandboxFileCategory.OTHER
            null -> Unit // 文件头无法识别，继续走扩展名/MIME 辅助判断
        }
        if (isImageMime(mimeType) || isImageExtension(extension)) {
            return SandboxFileCategory.IMAGE
        }
        return SandboxFileCategory.OTHER
    }

    /**
     * 通过文件头字节识别内容类型。
     *
     * @return IMAGE / OTHER（明确识别出图片或明确的非图片内容），null 表示无法识别
     */
    fun categoryFromHeader(header: ByteArray?): SandboxFileCategory? {
        if (header == null || header.size < 2) return null

        fun startsWithBytes(vararg expected: Int): Boolean {
            if (header.size < expected.size) return false
            for (i in expected.indices) {
                if (header[i].toInt().and(0xFF) != expected[i]) return false
            }
            return true
        }

        fun asciiAt(index: Int): Char = (header[index].toInt().and(0xFF)).toChar()

        return when {
            // PNG: 89 50 4E 47
            startsWithBytes(0x89, 0x50, 0x4E, 0x47) -> SandboxFileCategory.IMAGE
            // JPEG: FF D8 FF
            startsWithBytes(0xFF, 0xD8, 0xFF) -> SandboxFileCategory.IMAGE
            // GIF: "GIF8"（GIF87a / GIF89a）
            asciiAt(0) == 'G' && asciiAt(1) == 'I' && asciiAt(2) == 'F' && asciiAt(3) == '8' ->
                SandboxFileCategory.IMAGE
            // BMP: "BM"
            asciiAt(0) == 'B' && asciiAt(1) == 'M' -> SandboxFileCategory.IMAGE
            // WEBP: "RIFF" + 4 字节长度 + "WEBP"
            header.size >= 12 &&
                asciiAt(0) == 'R' && asciiAt(1) == 'I' && asciiAt(2) == 'F' && asciiAt(3) == 'F' &&
                asciiAt(8) == 'W' && asciiAt(9) == 'E' && asciiAt(10) == 'B' && asciiAt(11) == 'P' ->
                SandboxFileCategory.IMAGE
            // HEIC / HEIF: offset 4..7 = "ftyp"，brand 以 heic/heix/heif/mif1 开头
            header.size >= 12 &&
                asciiAt(4) == 'f' && asciiAt(5) == 't' && asciiAt(6) == 'y' && asciiAt(7) == 'p' &&
                asciiAt(8) == 'h' && asciiAt(9) == 'e' -> SandboxFileCategory.IMAGE
            // PDF: "%PDF"
            startsWithBytes(0x25, 0x50, 0x44, 0x46) -> SandboxFileCategory.OTHER
            // ZIP 家族（zip/docx/xlsx/jar 等）: "PK\x03\x04" / "PK\x05\x06" / "PK\x07\x08"
            startsWithBytes(0x50, 0x4B, 0x03, 0x04) ||
                startsWithBytes(0x50, 0x4B, 0x05, 0x06) ||
                startsWithBytes(0x50, 0x4B, 0x07, 0x08) -> SandboxFileCategory.OTHER
            // 纯文本伪装（前 8 字节全部为可打印 ASCII 或常见控制符）→ 明确不是图片
            header.size >= 8 && header.take(8).all { b ->
                val v = b.toInt().and(0xFF)
                v in 0x20..0x7E || v == 0x0A || v == 0x0D || v == 0x09
            } -> SandboxFileCategory.OTHER
            else -> null
        }
    }

    // ------------------------------------------------------------------
    // 分组展示（按来源 + 第一级子目录聚簇）
    // ------------------------------------------------------------------

    /** 生图来源的分组键（平铺无子目录：历史图片与生图页产物，整源一组） */
    const val GROUP_KEY_GENERATED_IMAGES = "img"

    /** upload 来源的分组键（平铺无子目录：用户发送的聊天附件，整源一组） */
    const val GROUP_KEY_UPLOAD_ROOT = "upload-root"

    /** python_sandbox 根目录直属文件的分组键（罕见，兜底组） */
    const val GROUP_KEY_SANDBOX_ROOT = "sandbox-root"

    /**
     * 分组键：来源 + 第一级子目录。
     * - 生图来源（平铺）→ [GROUP_KEY_GENERATED_IMAGES]
     * - 生图来源（子目录，Agent 生图按助手归档）→ "genimg:<dirName>"（dirName=助手 id）
     * - 沙箱根目录直属文件 → [GROUP_KEY_SANDBOX_ROOT]
     * - 沙箱子目录文件 → "sandbox:<dirName>"（新布局 dirName=助手 id，旧布局=会话 id）
     */
    fun groupKeyOf(file: SandboxFileInfo): String {
        return when (file.source) {
            SandboxFileSource.GENERATED_IMAGE -> {
                val dir = file.topLevelDir
                if (dir.isNullOrBlank()) GROUP_KEY_GENERATED_IMAGES else "genimg:$dir"
            }
            SandboxFileSource.PYTHON_SANDBOX -> {
                val dir = file.topLevelDir
                if (dir.isNullOrBlank()) GROUP_KEY_SANDBOX_ROOT else "sandbox:$dir"
            }
            // upload 是平铺的，无第一级子目录，统一一组
            SandboxFileSource.USER_UPLOAD -> GROUP_KEY_UPLOAD_ROOT
        }
    }

    /**
     * 目录的分组键（与 [groupKeyOf] 同一套键空间，空目录也归入对应助手/会话组）。
     */
    fun groupKeyOfDir(dir: SandboxDirInfo): String {
        return when (dir.source) {
            SandboxFileSource.GENERATED_IMAGE -> "genimg:${dir.topLevelDir}"
            SandboxFileSource.PYTHON_SANDBOX -> "sandbox:${dir.topLevelDir}"
            SandboxFileSource.USER_UPLOAD -> GROUP_KEY_UPLOAD_ROOT
        }
    }

    /**
     * 构建分组列表（纯函数，标签由调用方注入）：
     * - 组内文件按最后修改时间倒序；
     * - 组间按组内最新文件时间倒序（最近活跃的组在前）；
     * - [dirs] 同时归组：目录挂到同键分组；仅有目录、没有文件的分组也会生成（目录-only 组排序垫底）。
     */
    fun buildGroups(
        files: List<SandboxFileInfo>,
        dirs: List<SandboxDirInfo> = emptyList(),
        labelOf: (groupKey: String) -> String
    ): List<SandboxFileGroup> {
        val fileGroups = files.groupBy { groupKeyOf(it) }
            .map { (key, groupFiles) ->
                SandboxFileGroup(
                    key = key,
                    label = labelOf(key),
                    files = groupFiles.sortedByDescending { it.lastModified },
                    dirs = dirs.filter { groupKeyOfDir(it) == key }
                )
            }
        // 仅目录无文件的分组（例如刚 mkdir 还没写文件）也要出现在列表里
        val dirOnlyGroups = dirs.groupBy { groupKeyOfDir(it) }
            .filterKeys { key -> fileGroups.none { it.key == key } }
            .map { (key, groupDirs) ->
                SandboxFileGroup(
                    key = key,
                    label = labelOf(key),
                    files = emptyList(),
                    dirs = groupDirs
                )
            }
        return (fileGroups + dirOnlyGroups)
            .sortedByDescending { group -> group.files.maxOfOrNull { it.lastModified } ?: Long.MIN_VALUE }
    }

    // ------------------------------------------------------------------
    // 文件夹层级树（组内按目录结构组织展示；SandboxTreeNode 定义见文件末尾）
    // ------------------------------------------------------------------

    /**
     * 构建组内文件夹层级树（纯函数）。
     *
     * @param files 全量文件（函数内部按来源与第一级子目录过滤）
     * @param dirs 全量目录（含空目录；函数内部同样过滤）
     * @param source 组的来源
     * @param topLevelDir 组的第一级子目录名；null 表示来源根目录直属（sandbox-root / 生图平铺）。
     * 一级分组目录自身不挂树（组头即代表该目录），只展示其嵌套子目录
     * @return 顶层节点列表（目录在前、按子树内最新文件时间倒序，空目录垫底；文件在后、按最后修改时间倒序；
     *         同时间的并列项按名称升序保持稳定）
     */
    fun buildFileTree(
        files: List<SandboxFileInfo>,
        dirs: List<SandboxDirInfo>,
        source: SandboxFileSource,
        topLevelDir: String?
    ): List<SandboxTreeNode> {
        // 一级分组目录（助手/会话 id 目录）一律不挂树：
        // - 根组（topLevelDir == null）不挂任何目录行——根级目录都是一级分组目录，
        //   各自已有独立分组展示；
        // - 助手组只挂嵌套子目录——目录自身的 relativePath 为单段，removePrefix 不命中
        //   会以裸 id 文件夹行出现在树顶，计数为 0 且长按删除会递归清空整个助手目录
        val scopedDirs = when {
            topLevelDir == null -> emptyList()
            else -> dirs.filter { dir ->
                dir.source == source && dir.topLevelDir == topLevelDir &&
                    '/' in dir.relativePath
            }
        }
        val scopedFiles = files.filter { it.source == source && it.topLevelDir == topLevelDir }
        val rootPrefix = if (topLevelDir == null) "" else "$topLevelDir/"

        // 按组内相对路径逐段挂树；目录段与文件分别登记
        class Node(val name: String) {
            var dir: SandboxDirInfo? = null
            val subDirs = LinkedHashMap<String, Node>()
            val files = mutableListOf<SandboxFileInfo>()

            /**
             * 子树内最新文件的最后修改时间（递归含子目录下的文件）。
             * 无任何文件时返回 Long.MIN_VALUE（排序垫底，与 buildGroups 组间排序口径一致）。
             */
            fun latestFileTimeMs(): Long {
                val self = this.files.maxOfOrNull { it.lastModified } ?: Long.MIN_VALUE
                val sub = this.subDirs.values.maxOfOrNull { it.latestFileTimeMs() } ?: Long.MIN_VALUE
                return maxOf(self, sub)
            }
        }
        val root = Node("")
        scopedDirs.forEach { dir ->
            val relative = dir.relativePath.removePrefix(rootPrefix)
            if (relative.isEmpty()) return@forEach
            var node = root
            relative.split('/').forEach { segment ->
                node = node.subDirs.getOrPut(segment) { Node(segment) }
            }
            node.dir = dir
        }
        scopedFiles.forEach { file ->
            val relative = file.relativePath.removePrefix(rootPrefix)
            if (relative.isEmpty()) return@forEach
            val segments = relative.split('/')
            var node = root
            segments.dropLast(1).forEach { segment ->
                node = node.subDirs.getOrPut(segment) { Node(segment) }
            }
            node.files += file
        }

        fun buildNodes(node: Node, nodeRelative: String): List<SandboxTreeNode> {
            // 文件夹之间：按子树内最新文件的最后修改时间倒序（空文件夹垫底），同时间的按名称升序
            val dirNodes = node.subDirs.values
                .sortedWith(
                    compareByDescending<Node> { it.latestFileTimeMs() }
                        .thenBy { it.name.lowercase() }
                        .thenBy { it.name }
                )
                .map { child ->
                    val childRelative = if (nodeRelative.isEmpty()) child.name else "$nodeRelative/${child.name}"
                    // 目录信息缺失（按路径挂树的中间节点）时合成展示模型，
                    // 保证其下文件不会从树中消失；ID 与扫描产出口径一致
                    val dirInfo = child.dir ?: SandboxDirInfo(
                        id = buildStableDirId(source, rootPrefix + childRelative),
                        name = child.name,
                        relativePath = rootPrefix + childRelative,
                        topLevelDir = deriveTopLevelDirOfDir(rootPrefix + childRelative),
                        source = source
                    )
                    SandboxTreeNode.DirNode(
                        dir = dirInfo,
                        name = child.name,
                        subDirs = buildNodes(child, childRelative).filterIsInstance<SandboxTreeNode.DirNode>(),
                        files = child.files.sortedWith(
                            compareByDescending<SandboxFileInfo> { it.lastModified }
                                .thenBy { it.name.lowercase() }
                                .thenBy { it.name }
                        )
                    )
                }
            // 文件按最后修改时间倒序（同时间的按名称升序），与文件夹内「新的在上面」同规则
            val fileNodes = node.files
                .sortedWith(
                    compareByDescending<SandboxFileInfo> { it.lastModified }
                        .thenBy { it.name.lowercase() }
                        .thenBy { it.name }
                )
                .map { SandboxTreeNode.FileNode(it) }
            return dirNodes + fileNodes
        }
        return buildNodes(root, "")
    }

    /**
     * 按分组键构建组内层级树（[buildFileTree] 的分组键入口，分组键解析集中在数据层）。
     */
    fun buildFileTreeForGroup(
        files: List<SandboxFileInfo>,
        dirs: List<SandboxDirInfo>,
        groupKey: String
    ): List<SandboxTreeNode> {
        return when {
            groupKey == GROUP_KEY_SANDBOX_ROOT ->
                buildFileTree(files, dirs, SandboxFileSource.PYTHON_SANDBOX, null)
            groupKey == GROUP_KEY_GENERATED_IMAGES ->
                buildFileTree(files, dirs, SandboxFileSource.GENERATED_IMAGE, null)
            groupKey == GROUP_KEY_UPLOAD_ROOT ->
                buildFileTree(files, dirs, SandboxFileSource.USER_UPLOAD, null)
            groupKey.startsWith("sandbox:") ->
                buildFileTree(files, dirs, SandboxFileSource.PYTHON_SANDBOX, groupKey.removePrefix("sandbox:"))
            groupKey.startsWith("genimg:") ->
                buildFileTree(files, dirs, SandboxFileSource.GENERATED_IMAGE, groupKey.removePrefix("genimg:"))
            else -> emptyList()
        }
    }
}

/**
 * 组内层级树节点：目录节点（可嵌套）或文件叶子。
 *
 * 独立于 [SandboxFileRules] 的顶层类型，UI 与测试两侧直接引用。
 */
sealed interface SandboxTreeNode {
    data class DirNode(
        val dir: SandboxDirInfo,
        val name: String,
        val subDirs: List<DirNode>,
        val files: List<SandboxFileInfo>
    ) : SandboxTreeNode

    data class FileNode(val file: SandboxFileInfo) : SandboxTreeNode
}
