package me.rerere.rikkahub.data.ai.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 沙箱短哈希目录迁移纯函数单测（纯 JVM，TemporaryFolder 模拟 python_sandbox/）。
 *
 * 迁移规则：旧完整 UUID 目录 → 各自 UUID 前 4 位短哈希目录（不再平铺主助手）。
 */
class SandboxMigrationTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var baseDir: File    // 模拟 python_sandbox/

    private val legacyUuid = "a1b2c3d4-e5f6-7890-abcd-ef1234567890"
    private val anotherUuid = "09876543-21fe-dcba-9876-543210fedcba"

    private val legacyHash = "a1b2"       // legacyUuid 前 4 位
    private val anotherHash = "0987"       // anotherUuid 前 4 位

    @Before
    fun setUp() {
        baseDir = tmp.newFolder("python_sandbox")
    }

    @Test
    fun `legacy uuid dir is detected`() {
        assertTrue(isLegacyUuidDirName(legacyUuid))
        assertTrue(isLegacyUuidDirName(anotherUuid))
        assertFalse(isLegacyUuidDirName("a1b2"))           // 短哈希
        assertFalse(isLegacyUuidDirName("attachment_N"))   // 普通名
        assertFalse(isLegacyUuidDirName("a1b2c3d4"))      // 8 位但无连字符
    }

    @Test
    fun `migrate moves legacy uuid dir contents into own short hash dir`() {
        val oldDir = File(baseDir, legacyUuid)
        oldDir.mkdirs()
        File(oldDir, "report.md").writeText("hello")
        val ch1 = File(oldDir, "chapters/ch1.txt")
        ch1.parentFile?.mkdirs()
        ch1.writeText("ch1")

        val migrated = migrateLegacyDirsToOwnHash(baseDir)
        val target = File(baseDir, legacyHash)

        assertEquals(1, migrated)
        assertTrue(File(target, "report.md").exists())
        assertEquals("hello", File(target, "report.md").readText())
        assertTrue(File(target, "chapters/ch1.txt").exists())
        assertFalse(oldDir.exists())
    }

    @Test
    fun `two legacy uuid dirs go to their own separate hash dirs`() {
        val d1 = File(baseDir, legacyUuid).apply { mkdirs() }
        File(d1, "file1.txt").writeText("one")
        val d2 = File(baseDir, anotherUuid).apply { mkdirs() }
        File(d2, "file2.txt").writeText("two")

        val migrated = migrateLegacyDirsToOwnHash(baseDir)

        assertEquals(2, migrated)
        assertTrue(File(baseDir, "$legacyHash/file1.txt").exists())
        assertTrue(File(baseDir, "$anotherHash/file2.txt").exists())
        assertFalse(d1.exists())
        assertFalse(d2.exists())
    }

    @Test
    fun `colliding names across hash dirs do not conflict`() {
        val d1 = File(baseDir, legacyUuid).apply { mkdirs() }
        File(d1, "report.md").writeText("LEGACY_ONE")
        val d2 = File(baseDir, anotherUuid).apply { mkdirs() }
        File(d2, "report.md").writeText("LEGACY_TWO")

        migrateLegacyDirsToOwnHash(baseDir)

        // 各自进各自的短哈希目录，互不冲突，不追加序号
        assertEquals("LEGACY_ONE", File(baseDir, "$legacyHash/report.md").readText())
        assertEquals("LEGACY_TWO", File(baseDir, "$anotherHash/report.md").readText())
    }

    @Test
    fun `colliding names within a hash dir get numbered suffix`() {
        // 目标短哈希目录里已存在同名文件（历史遗留）
        val target = File(baseDir, legacyHash).apply { mkdirs() }
        File(target, "report.md").writeText("EXISTING")
        val oldDir = File(baseDir, legacyUuid).apply { mkdirs() }
        File(oldDir, "report.md").writeText("FROM_LEGACY")

        migrateLegacyDirsToOwnHash(baseDir)

        assertEquals("EXISTING", File(target, "report.md").readText())
        assertEquals("FROM_LEGACY", File(target, "report-1.md").readText())
    }

    @Test
    fun `short hash dirs are left untouched`() {
        val c3d4 = File(baseDir, "c3d4").apply { mkdirs() }
        File(c3d4, "mine.png").writeText("x")
        val oldDir = File(baseDir, legacyUuid).apply { mkdirs() }
        File(oldDir, "old.txt").writeText("old")

        migrateLegacyDirsToOwnHash(baseDir)

        assertTrue(File(c3d4, "mine.png").exists())
        assertTrue(File(baseDir, "$legacyHash/old.txt").exists())
    }

    @Test
    fun `migration is idempotent`() {
        val oldDir = File(baseDir, legacyUuid).apply { mkdirs() }
        File(oldDir, "only.txt").writeText("only")

        assertEquals(1, migrateLegacyDirsToOwnHash(baseDir))
        assertEquals(0, migrateLegacyDirsToOwnHash(baseDir))
        assertTrue(File(baseDir, "$legacyHash/only.txt").exists())
    }

    @Test
    fun `missing base dir returns zero`() {
        val missing = File(baseDir.parentFile, "does_not_exist")
        assertEquals(0, migrateLegacyDirsToOwnHash(missing))
    }
}
