package me.rerere.rikkahub.data.sandboxfile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * 文件夹层级树（buildFileTree / buildFileTreeForGroup）与目录模型相关纯函数的单测。
 */
class SandboxFileTreeTest {

    private fun fileOf(
        id: String,
        relativePath: String,
        source: SandboxFileSource,
        lastModified: Long = 0L
    ): SandboxFileInfo {
        return SandboxFileInfo(
            id = id,
            name = relativePath.substringAfterLast('/'),
            relativePath = relativePath,
            size = 1L,
            lastModified = lastModified,
            mimeType = null,
            extension = null,
            topLevelDir = SandboxFileRules.deriveTopLevelDir(relativePath),
            source = source,
            category = SandboxFileCategory.OTHER
        )
    }

    private fun dirOf(
        id: String,
        relativePath: String,
        source: SandboxFileSource
    ): SandboxDirInfo {
        return SandboxDirInfo(
            id = SandboxFileRules.buildStableDirId(source, relativePath).let { "test:$id" },
            name = relativePath.substringAfterLast('/'),
            relativePath = relativePath,
            topLevelDir = SandboxFileRules.deriveTopLevelDirOfDir(relativePath),
            source = source
        )
    }

    // ------------------------------------------------------------------
    // buildStableDirId / deriveTopLevelDirOfDir / groupKeyOfDir
    // ------------------------------------------------------------------

    @Test
    fun `dir id differs from file id for same path`() {
        // 目录 ID 尾部带 '/'，与同名文件不撞号
        assertEquals(
            SandboxFileRules.buildStableFileId(SandboxFileSource.PYTHON_SANDBOX, "assistantA/chapters") + "/",
            SandboxFileRules.buildStableDirId(SandboxFileSource.PYTHON_SANDBOX, "assistantA/chapters")
        )
        assertNotEquals(
            SandboxFileRules.buildStableFileId(SandboxFileSource.PYTHON_SANDBOX, "assistantA/chapters"),
            SandboxFileRules.buildStableDirId(SandboxFileSource.PYTHON_SANDBOX, "assistantA/chapters")
        )
    }

    @Test
    fun `dir id stable and isolates sources`() {
        assertEquals(
            SandboxFileRules.buildStableDirId(SandboxFileSource.PYTHON_SANDBOX, "a/chapters"),
            SandboxFileRules.buildStableDirId(SandboxFileSource.PYTHON_SANDBOX, "a/chapters")
        )
        assertNotEquals(
            SandboxFileRules.buildStableDirId(SandboxFileSource.PYTHON_SANDBOX, "a/chapters"),
            SandboxFileRules.buildStableDirId(SandboxFileSource.GENERATED_IMAGE, "a/chapters")
        )
    }

    @Test
    fun `derive top level dir of dir`() {
        // 第一级目录（助手目录本身）→ 自身名字
        assertEquals("assistantA", SandboxFileRules.deriveTopLevelDirOfDir("assistantA"))
        // 更深层目录 → 助手目录名
        assertEquals("assistantA", SandboxFileRules.deriveTopLevelDirOfDir("assistantA/chapters"))
        assertEquals("assistantA", SandboxFileRules.deriveTopLevelDirOfDir("assistantA/chapters/arc1"))
    }

    @Test
    fun `group key of dir matches file key space`() {
        assertEquals(
            "sandbox:assistantA",
            SandboxFileRules.groupKeyOfDir(dirOf("d1", "assistantA/chapters", SandboxFileSource.PYTHON_SANDBOX))
        )
        assertEquals(
            "sandbox:assistantA",
            SandboxFileRules.groupKeyOfDir(dirOf("d2", "assistantA", SandboxFileSource.PYTHON_SANDBOX))
        )
        assertEquals(
            "genimg:assistantA",
            SandboxFileRules.groupKeyOfDir(dirOf("d3", "assistantA/art", SandboxFileSource.GENERATED_IMAGE))
        )
    }

    // ------------------------------------------------------------------
    // buildGroups：目录归组 / 目录-only 组
    // ------------------------------------------------------------------

    @Test
    fun `build groups attaches dirs to file groups`() {
        val groups = SandboxFileRules.buildGroups(
            files = listOf(
                fileOf("f1", "assistantA/out.png", SandboxFileSource.PYTHON_SANDBOX, lastModified = 100L)
            ),
            dirs = listOf(
                dirOf("d1", "assistantA/chapters", SandboxFileSource.PYTHON_SANDBOX),
                dirOf("d2", "assistantB/empty", SandboxFileSource.PYTHON_SANDBOX)
            )
        ) { it }
        val groupA = groups.first { it.key == "sandbox:assistantA" }
        assertEquals(listOf("test:d1"), groupA.dirs.map { it.id })
        // 仅有目录、没有文件的分组也会生成
        val groupB = groups.first { it.key == "sandbox:assistantB" }
        assertEquals(0, groupB.files.size)
        assertEquals(1, groupB.dirs.size)
    }

    @Test
    fun `build groups with empty files and dirs does not throw and sorts dir-only last`() {
        val groups = SandboxFileRules.buildGroups(
            files = listOf(
                fileOf("f1", "assistantA/new.png", SandboxFileSource.PYTHON_SANDBOX, lastModified = 900L),
                fileOf("f2", "assistantB/mid.txt", SandboxFileSource.PYTHON_SANDBOX, lastModified = 700L)
            ),
            dirs = listOf(dirOf("d1", "assistantC/empty", SandboxFileSource.PYTHON_SANDBOX))
        ) { it }
        // 有文件的组按最新时间排序，目录-only 组垫底（无时间戳）
        assertEquals(
            listOf("sandbox:assistantA", "sandbox:assistantB", "sandbox:assistantC"),
            groups.map { it.key }
        )
    }

    // ------------------------------------------------------------------
    // buildFileTree：层级挂树与排序
    // ------------------------------------------------------------------

    @Test
    fun `build file tree nests directories and keeps empty dirs`() {
        val files = listOf(
            fileOf("f1", "assistantA/chapters/arc1/ch1.md", SandboxFileSource.PYTHON_SANDBOX),
            fileOf("f2", "assistantA/chapters/ch0.md", SandboxFileSource.PYTHON_SANDBOX),
            fileOf("f3", "assistantA/index.md", SandboxFileSource.PYTHON_SANDBOX)
        )
        val dirs = listOf(
            dirOf("d1", "assistantA/chapters", SandboxFileSource.PYTHON_SANDBOX),
            // 空目录（没有任何文件）也必须出现在树中
            dirOf("d2", "assistantA/characters", SandboxFileSource.PYTHON_SANDBOX),
            dirOf("d3", "assistantA/chapters/arc1", SandboxFileSource.PYTHON_SANDBOX)
        )
        val tree = SandboxFileRules.buildFileTree(
            files, dirs, SandboxFileSource.PYTHON_SANDBOX, "assistantA"
        )
        // 顶层：chapters、characters（空目录）两个目录在前，根直属文件 index.md 在后
        val topDirs = tree.filterIsInstance<SandboxTreeNode.DirNode>()
        val topFiles = tree.filterIsInstance<SandboxTreeNode.FileNode>()
        assertEquals(listOf("chapters", "characters"), topDirs.map { it.name })
        assertEquals(listOf("index.md"), topFiles.map { it.file.name })

        // chapters 下：arc1 目录在前，ch0.md 文件在后
        val chapters = topDirs.first { it.name == "chapters" }
        assertEquals(listOf("arc1"), chapters.subDirs.map { it.name })
        assertEquals(listOf("ch0.md"), chapters.files.map { it.name })

        // arc1 下挂嵌套文件
        val arc1 = chapters.subDirs.first()
        assertEquals(listOf("ch1.md"), arc1.files.map { it.name })
        assertEquals(0, arc1.subDirs.size)
    }

    @Test
    fun `build file tree sorts dirs first then files by time`() {
        val files = listOf(
            fileOf("f1", "assistantA/zebra.txt", SandboxFileSource.PYTHON_SANDBOX, lastModified = 100L),
            fileOf("f2", "assistantA/alpha.txt", SandboxFileSource.PYTHON_SANDBOX, lastModified = 300L)
        )
        val dirs = listOf(
            dirOf("d1", "assistantA/beta", SandboxFileSource.PYTHON_SANDBOX),
            dirOf("d2", "assistantA/Alpha", SandboxFileSource.PYTHON_SANDBOX)
        )
        val tree = SandboxFileRules.buildFileTree(
            files, dirs, SandboxFileSource.PYTHON_SANDBOX, "assistantA"
        )
        // 目录在前（均无文件垫底，同时间按名称升序），文件在后（按最后修改时间倒序）
        val names = tree.map {
            when (it) {
                is SandboxTreeNode.DirNode -> it.name
                is SandboxTreeNode.FileNode -> it.file.name
            }
        }
        assertEquals(listOf("Alpha", "beta", "alpha.txt", "zebra.txt"), names)
    }

    @Test
    fun `build file tree sorts files by last modified descending`() {
        val files = listOf(
            fileOf("f1", "assistantA/old.txt", SandboxFileSource.PYTHON_SANDBOX, lastModified = 100L),
            fileOf("f2", "assistantA/new.txt", SandboxFileSource.PYTHON_SANDBOX, lastModified = 300L),
            fileOf("f3", "assistantA/mid.txt", SandboxFileSource.PYTHON_SANDBOX, lastModified = 200L)
        )
        val tree = SandboxFileRules.buildFileTree(
            files, emptyList(), SandboxFileSource.PYTHON_SANDBOX, "assistantA"
        )
        assertEquals(
            listOf("new.txt", "mid.txt", "old.txt"),
            tree.filterIsInstance<SandboxTreeNode.FileNode>().map { it.file.name }
        )
    }

    @Test
    fun `build file tree sorts dirs by latest file time descending`() {
        // Alpha 聚合子树最新时间：直接文件 100，子目录 sub 内 200 → 200；
        // beta 最新文件 300 排最前；empty 无文件垫底
        val files = listOf(
            fileOf("f1", "assistantA/Alpha/a.txt", SandboxFileSource.PYTHON_SANDBOX, lastModified = 100L),
            fileOf("f2", "assistantA/Alpha/sub/inner.txt", SandboxFileSource.PYTHON_SANDBOX, lastModified = 200L),
            fileOf("f3", "assistantA/beta/new.txt", SandboxFileSource.PYTHON_SANDBOX, lastModified = 300L)
        )
        val dirs = listOf(
            dirOf("d1", "assistantA/beta", SandboxFileSource.PYTHON_SANDBOX),
            dirOf("d2", "assistantA/Alpha", SandboxFileSource.PYTHON_SANDBOX),
            dirOf("d3", "assistantA/Alpha/sub", SandboxFileSource.PYTHON_SANDBOX),
            dirOf("d4", "assistantA/empty", SandboxFileSource.PYTHON_SANDBOX)
        )
        val tree = SandboxFileRules.buildFileTree(
            files, dirs, SandboxFileSource.PYTHON_SANDBOX, "assistantA"
        )
        assertEquals(
            listOf("beta", "Alpha", "empty"),
            tree.filterIsInstance<SandboxTreeNode.DirNode>().map { it.name }
        )
    }

    @Test
    fun `build file tree isolates groups by source and top level dir`() {
        val files = listOf(
            fileOf("f1", "assistantA/inside.md", SandboxFileSource.PYTHON_SANDBOX),
            fileOf("f2", "assistantB/other.md", SandboxFileSource.PYTHON_SANDBOX),
            fileOf("f3", "assistantA/cross.md", SandboxFileSource.GENERATED_IMAGE)
        )
        val dirs = listOf(
            dirOf("d1", "assistantA/chapters", SandboxFileSource.PYTHON_SANDBOX),
            dirOf("d2", "assistantB/chapters", SandboxFileSource.PYTHON_SANDBOX)
        )
        val tree = SandboxFileRules.buildFileTree(
            files, dirs, SandboxFileSource.PYTHON_SANDBOX, "assistantA"
        )
        val allFiles = tree.flatMap { node ->
            when (node) {
                is SandboxTreeNode.DirNode -> node.files.map { it.id }
                is SandboxTreeNode.FileNode -> listOf(node.file.id)
            }
        }
        val allDirs = tree.filterIsInstance<SandboxTreeNode.DirNode>().map { it.dir.id }
        // 其他助手/其他来源的文件与目录不得串入
        assertEquals(listOf("f1"), allFiles)
        assertEquals(1, allDirs.size)
    }

    @Test
    fun `build file tree for group handles root group`() {
        val files = listOf(
            fileOf("f1", "loose.txt", SandboxFileSource.PYTHON_SANDBOX)
        )
        // 根级目录（助手/会话 id 分组目录）不得挂进根组树：否则会以裸 id 文件夹行出现，
        // 计数为 0 且长按删除会递归清空整个助手目录
        val dirs = listOf(
            dirOf("d1", "assistantA", SandboxFileSource.PYTHON_SANDBOX),
            dirOf("d2", "assistantA/chapters", SandboxFileSource.PYTHON_SANDBOX)
        )
        val tree = SandboxFileRules.buildFileTreeForGroup(
            files, dirs, SandboxFileRules.GROUP_KEY_SANDBOX_ROOT
        )
        val topDirs = tree.filterIsInstance<SandboxTreeNode.DirNode>()
        val topFiles = tree.filterIsInstance<SandboxTreeNode.FileNode>()
        assertEquals(emptyList<SandboxTreeNode.DirNode>(), topDirs)
        assertEquals(listOf("loose.txt"), topFiles.map { it.file.name })
    }

    @Test
    fun `build file tree for root group keeps first level dir contents in their own group`() {
        // 根级目录的内容归属各自分组，不受根组排除目录影响
        val files = listOf(
            fileOf("f1", "assistantA/report.md", SandboxFileSource.PYTHON_SANDBOX)
        )
        val dirs = listOf(dirOf("d1", "assistantA", SandboxFileSource.PYTHON_SANDBOX))
        val tree = SandboxFileRules.buildFileTreeForGroup(
            files, dirs, "sandbox:assistantA"
        )
        val topFiles = tree.filterIsInstance<SandboxTreeNode.FileNode>()
        assertEquals(listOf("report.md"), topFiles.map { it.file.name })
        // 空的助手目录自身也不得作为文件夹行出现
        assertEquals(emptyList<SandboxTreeNode.DirNode>(), tree.filterIsInstance<SandboxTreeNode.DirNode>())
    }

    @Test
    fun `build file tree for group parses sandbox key`() {
        val files = listOf(
            fileOf("f1", "assistantA/chapters/ch1.md", SandboxFileSource.PYTHON_SANDBOX)
        )
        val tree = SandboxFileRules.buildFileTreeForGroup(files, emptyList(), "sandbox:assistantA")
        val chapters = tree.filterIsInstance<SandboxTreeNode.DirNode>().single()
        assertEquals("chapters", chapters.name)
        assertEquals(listOf("ch1.md"), chapters.files.map { it.name })
    }
}
