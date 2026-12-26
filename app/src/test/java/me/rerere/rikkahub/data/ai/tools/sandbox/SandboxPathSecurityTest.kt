package me.rerere.rikkahub.data.ai.tools.sandbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 统一安全路径校验测试（纯 JVM）。
 *
 * 覆盖：../ 遍历、绝对路径、路径规范化、根目录自身、前缀混淆
 * （assistant_1 vs assistant_10）、跨沙盒访问。
 */
class SandboxPathSecurityTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `normal relative path resolves inside`() {
        val root = tmp.newFolder("assistant_1")
        val resolved = SandboxPathSecurity.resolve(root, "chapters/chapter_001.md")
        assertTrue(resolved.canonicalPath.startsWith(root.canonicalPath))
        assertEquals("chapter_001.md", resolved.name)
    }

    @Test
    fun `dot and double slash are normalized`() {
        val root = tmp.newFolder("assistant_1")
        // `..` 在本设计中被直接拒绝（无合法场景），规范化只处理 . 与重复分隔符
        val resolved = SandboxPathSecurity.resolve(root, "./chapters//sub//a.md")
        assertTrue(resolved.canonicalPath.startsWith(root.canonicalPath))
    }

    @Test
    fun `dotdot traversal is rejected`() {
        val root = tmp.newFolder("assistant_1")
        listOf("../escape.md", "chapters/../../outside.md", "..\\windows.md").forEach { p ->
            runCatching { SandboxPathSecurity.resolve(root, p) }
                .onSuccess { throw AssertionError("应拒绝 .. 路径：$p") }
        }
    }

    @Test
    fun `chroot-style slash prefix is interpreted as sandbox root`() {
        val root = tmp.newFolder("assistant_1")
        // 模型按 Unix 直觉写的 /a/b.md → root/a/b.md（chroot 语义）
        val resolved = SandboxPathSecurity.resolve(root, "/chapters/chapter_001.md")
        assertTrue(resolved.canonicalPath.startsWith(root.canonicalPath))
        assertEquals("chapter_001.md", resolved.name)
        // 纯 "/" 直接回到沙盒根
        val rootOnly = SandboxPathSecurity.resolve(root, "/")
        assertEquals(root.canonicalFile, rootOnly.canonicalFile)
    }

    @Test
    fun `absolute-looking input is rebased under the virtual root`() {
        val root = tmp.newFolder("assistant_1")
        val outside = tmp.newFolder("assistant_2")
        // 和 ls / 一样，前导 / 表示虚拟根。既要核对精确映射，也要排除访问外部目录。
        val mapped = SandboxPathSecurity.resolve(root, outside.canonicalPath).canonicalFile
        val expected = File(root, outside.canonicalPath.trimStart('/')).canonicalFile
        assertEquals(expected, mapped)
        assertTrue(mapped.toPath().startsWith(root.canonicalFile.toPath()))
        assertTrue(mapped != outside.canonicalFile)
        // Windows 盘符 / UNC 显式拒绝（这些不是 chroot 语义下的 / 开头）
        runCatching { SandboxPathSecurity.resolve(root, "C:\\Users\\x\\a.md") }
            .onSuccess { throw AssertionError("应拒绝盘符路径") }
    }

    @Test
    fun `empty path is rejected`() {
        val root = tmp.newFolder("assistant_1")
        runCatching { SandboxPathSecurity.resolve(root, "  ") }
            .onSuccess { throw AssertionError("应拒绝空路径") }
    }

    @Test
    fun `prefix confusion assistant_1 vs assistant_10 is blocked`() {
        val root1 = tmp.newFolder("assistant_1")
        tmp.newFolder("assistant_10")
        // 用 assistant_10 的真实路径冒充 assistant_1 的子路径：
        // 字符串前缀 "/x/assistant_10".startsWith("/x/assistant_1") 为真，
        // canonical + separator 边界判断必须拦下
        val siblingFile = tmp.newFile("assistant_10/secret.md")
        runCatching { SandboxPathSecurity.ensureInside(root1, siblingFile) }
            .onSuccess { throw AssertionError("前缀混淆路径应被拒绝") }
    }

    @Test
    fun `root itself passes ensureInside but rm guard rejects it`() {
        val root = tmp.newFolder("assistant_1")
        val canonical = SandboxPathSecurity.ensureInside(root, root)
        assertEquals(root.canonicalFile, canonical)
        runCatching { SandboxPathSecurity.ensureNotRoot(root, canonical) }
            .onSuccess { throw AssertionError("根目录删除应被拒绝") }
    }

    /** 符号链接能力检测：Windows 无开发者模式/管理员权限时跳过相关用例。 */
    private fun assumeSymlinkSupported() {
        val probeSrc = tmp.newFile("symlink_probe_target").toPath()
        val probeLink = tmp.root.toPath().resolve("symlink_probe_link")
        val supported = runCatching {
            java.nio.file.Files.createSymbolicLink(probeLink, probeSrc)
            java.nio.file.Files.deleteIfExists(probeLink)
            true
        }.getOrDefault(false)
        org.junit.Assume.assumeTrue("环境不支持符号链接，跳过", supported)
    }

    @Test
    fun `symlink escaping sandbox is rejected`() {
        assumeSymlinkSupported()
        val root = tmp.newFolder("assistant_1")
        val outside = tmp.newFolder("outside")
        val link = java.nio.file.Files.createSymbolicLink(
            java.nio.file.Path.of(root.canonicalPath, "evil_link"),
            java.nio.file.Path.of(outside.canonicalPath),
        ).toFile()
        runCatching { SandboxPathSecurity.ensureInside(root, link) }
            .onSuccess { throw AssertionError("符号链接逃逸应被拒绝") }
    }

    @Test
    fun `symlink to inside sandbox is allowed`() {
        assumeSymlinkSupported()
        val root = tmp.newFolder("assistant_1")
        val target = tmp.newFile("assistant_1/real.md")
        val link = java.nio.file.Files.createSymbolicLink(
            java.nio.file.Path.of(root.canonicalPath, "alias.md"),
            java.nio.file.Path.of(target.canonicalPath),
        ).toFile()
        SandboxPathSecurity.ensureInside(root, link)
    }

    @Test
    fun `file under symlinked parent is rejected`() {
        assumeSymlinkSupported()
        val root = tmp.newFolder("assistant_1")
        val outside = tmp.newFolder("outside")
        java.nio.file.Files.createSymbolicLink(
            java.nio.file.Path.of(root.canonicalPath, "dirlink"),
            java.nio.file.Path.of(outside.canonicalPath),
        )
        // 尚未创建的目标文件：父目录是指向沙盒外的符号链接
        runCatching { SandboxPathSecurity.resolve(root, "dirlink/evil.md") }
            .onSuccess { throw AssertionError("符号链接父目录逃逸应被拒绝") }
    }
}
