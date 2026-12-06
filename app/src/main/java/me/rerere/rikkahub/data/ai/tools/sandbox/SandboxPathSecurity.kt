package me.rerere.rikkahub.data.ai.tools.sandbox

import java.io.File

/**
 * sandbox_command 统一安全路径校验层（纯 JVM，可单测）。
 *
 * 所有命令的路径参数必须经过本层解析，禁止各命令自行做字符串拼接或简单前缀比较。
 *
 * 校验规则（chroot 语义）：
 * - `/` 视为沙盒根（chroot），`/a/b.md` 等价于沙盒内 `a/b.md`；模型按 Unix 直觉
 *   写 `find /` / `cat /a/b.md` 都能直接用，无需在 prompt 中特殊约束；
 * - 拒绝 Windows 盘符（`C:\...` / `C:/...`）与 UNC（`\\server\...`）路径——
 *   这些不是模型在沙盒上下文中的合法写法，且不是 chroot 语义下的「/开头」；
 * - 拒绝任何 `..` 段（沙盒内没有使用 `..` 的合法场景，直接拒绝比规范化更安全）；
 * - 以 [File.getCanonicalPath] 解析符号链接后再做边界判断，避免「字符串前缀相同但
 *   实际指向外部」（如 assistant_1 与 assistant_10 的前缀混淆）与符号链接逃逸；
 * - 边界判断使用 `root + File.separator` 前缀比较而非裸前缀比较；
 * - 已存在路径若经符号链接解析后落在沙盒外，一律拒绝（明确的拒绝策略，不放行）。
 */
object SandboxPathSecurity {

    /**
     * 解析沙盒内路径并校验边界，返回规范化后的 [File]。
     *
     * @param rootDir 当前 Assistant 的沙盒根目录
     * @param rawPath 模型提供的路径（支持 "a/b.md"、"./a/b.md"、"a//b.md"、
     *   "/a/b.md"、"/" 等 Unix 写法；`/` 即沙盒根）
     * @throws SandboxCommandException 路径为空 / 盘符或 UNC 路径 / 含 `..`
     * @throws SecurityException 规范化后越出沙盒边界（含符号链接逃逸）
     */
    fun resolve(rootDir: File, rawPath: String): File {
        val trimmed = rawPath.replace('\\', '/').trim()
        if (trimmed.isEmpty()) {
            throw SandboxCommandException("路径不能为空，请提供沙盒内的相对路径。")
        }
        if (Regex("^[A-Za-z]:(/|$)").containsMatchIn(trimmed) || rawPath.startsWith("\\\\")) {
            throw SandboxCommandException("不允许 Windows 盘符或 UNC 路径，路径应相对于沙盒根。")
        }
        // chroot：剥掉前导 /，剩余部分与沙盒根拼接；纯 "/" 直接落到 root
        val cleaned = trimmed.trimStart('/')
        if (cleaned.split('/').any { it == ".." }) {
            throw SandboxCommandException("路径不允许包含「..」，请使用沙盒内的相对路径。")
        }
        val resolved = if (cleaned.isEmpty()) {
            rootDir
        } else {
            File(rootDir, cleaned)
        }
        return ensureInside(rootDir, resolved)
    }

    /**
     * 校验目标路径（含尚未创建的文件）规范化后确实处于沙盒边界内。
     *
     * canonicalPath 会解析路径中已存在的符号链接段；若任何已存在段是指向沙盒外的
     * 符号链接，规范化结果必然越界，此处直接拒绝。
     *
     * @return 规范化后的目标路径
     */
    fun ensureInside(rootDir: File, target: File): File {
        val rootCanonical = rootDir.canonicalFile
        val targetCanonical = target.canonicalFile
        val rootPath = rootCanonical.path
        val targetPath = targetCanonical.path
        if (targetPath == rootPath) return targetCanonical
        if (!targetPath.startsWith(rootPath + File.separator)) {
            throw SecurityException("路径越界：目标不在当前 Assistant 的沙盒内。")
        }
        return targetCanonical
    }

    /**
     * rm 专用：额外拒绝删除沙盒根目录本身。
     */
    fun ensureNotRoot(rootDir: File, target: File) {
        if (target.canonicalPath == rootDir.canonicalFile.path) {
            throw SecurityException("不允许删除沙盒根目录。")
        }
    }
}
