package me.rerere.rikkahub.data.ai.tools.sandbox

import java.io.File

/**
 * 沙盒新建文件 / 目录命名规范（纯 JVM，可单测）。
 *
 * 背景：中文文件名经 URI 编码后产生大量 %E4.. 形式字符，模型向用户输出链接时
 * 无法准确复制这些编码字符，导致链接失效。因此 Agent 新建的文件与目录名统一限制
 * 为 ASCII 字符。
 *
 * 规则：
 * - 单段名称仅允许：英文字母、数字、下划线、连字符、点号、括号与空格
 *   （空格在命令中需引号包裹，建议优先用下划线；推荐英文语义命名，其次拼音）；
 * - 禁止中文及其他非 ASCII 字符、控制字符、URL 编码字符（%）等；
 * - 只校验「新建」的路径段：已存在的段（历史中文文件/目录）不受影响，
 *   读取 / 搜索 / 删除 / 移动等管理操作照常可用；
 * - 不自动转换拼音；名称不合法时返回明确错误（[SandboxCommandException]）。
 */
object SandboxFileNameRule {

    /** 允许的字符集：字母 / 数字 / _ - . ( ) 和空格。 */
    private val ALLOWED_SEGMENT = Regex("[A-Za-z0-9._()\\- ]+")

    /** 统一错误提示（面向模型，含修正示例）。 */
    const val ERROR_HINT =
        "文件名不支持中文及其他非 ASCII 字符，请使用英文或拼音命名。示例：今日收藏.md → jinri_shoucang.md"

    /**
     * 单段名称是否合法。空段、首尾带空白、含不允许字符（非 ASCII / 控制字符 /
     * URL 编码字符等）均不合法；"." 与 ".." 段直接拒绝。
     */
    fun isValidSegment(name: String): Boolean {
        if (name.isEmpty()) return false
        if (name == "." || name == "..") return false
        if (name != name.trim()) return false
        return ALLOWED_SEGMENT.matchEntire(name) != null
    }

    /**
     * 校验单段名称，不合法时抛出带修正示例的 [SandboxCommandException]。
     */
    fun validateSegment(name: String) {
        if (isValidSegment(name)) return
        throw SandboxCommandException("路径段「${name.take(40)}」不符合命名规范。$ERROR_HINT")
    }

    /**
     * 校验 [target] 中「尚不存在」的路径段（从沙盒根逐段向磁盘检查）：
     * 已存在的段（历史中文目录/文件）跳过；第一个不存在的段及其后所有段均为
     * 新建路径段，逐一按命名规范校验。
     *
     * @throws SandboxCommandException 存在不符合命名规范的新路径段
     */
    fun validateNewSegments(rootDir: File, target: File) {
        val rootCanon = rootDir.canonicalFile
        val targetCanon = target.canonicalFile
        val relPath = runCatching { targetCanon.relativeToOrNull(rootCanon)?.path }.getOrNull() ?: return
        if (relPath == "." || relPath.isEmpty()) return
        var cursor = rootCanon
        for (seg in relPath.split(File.separatorChar, '/')) {
            if (seg.isEmpty() || seg == ".") continue
            cursor = File(cursor, seg)
            if (!cursor.exists()) {
                validateSegment(seg)
            }
        }
    }

    /**
     * 校验完整相对路径（用于 import_attachment 等按文件名参数创建的入口）：
     * 按 / 拆分逐段校验，同时拒绝 "." / ".." 段。
     *
     * @throws SandboxCommandException 任一路径段不符合命名规范
     */
    fun validatePath(path: String) {
        path.split('/').filter { it.isNotEmpty() }.forEach { seg ->
            if (seg == "." || seg == "..") {
                throw SandboxCommandException("路径不允许包含「$seg」段。$ERROR_HINT")
            }
            validateSegment(seg)
        }
    }
}
