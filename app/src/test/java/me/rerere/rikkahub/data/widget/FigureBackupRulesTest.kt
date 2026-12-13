package me.rerere.rikkahub.data.widget

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 形象文件可备份判断（WebDAV FILES 项）的纯函数单测。 */
class FigureBackupRulesTest {

    @Test
    fun `managed png files are backupable`() {
        assertTrue(IslandFigureStorage.isBackupableFigure("island_figure_1733900000000.png"))
        assertTrue(IslandFigureStorage.isBackupableFigure("island_figure_1733900000000.png"))
    }

    @Test
    fun `tmp leftovers and stray files are skipped`() {
        // 写了一半的临时文件不进备份
        assertFalse(IslandFigureStorage.isBackupableFigure("island_figure_1733900000000.png.tmp"))
        // 目录里混入的其它文件不进备份
        assertFalse(IslandFigureStorage.isBackupableFigure("random.jpg"))
        assertFalse(IslandFigureStorage.isBackupableFigure(".DS_Store"))
    }

    @Test
    fun `non png extensions are skipped even with managed prefix`() {
        // 只认 png 后缀，防止改了命名但格式不对的文件被打包
        assertFalse(IslandFigureStorage.isBackupableFigure("island_figure_1733900000000.webp"))
        assertFalse(IslandFigureStorage.isBackupableFigure("island_figure_1733900000000"))
    }

    @Test
    fun `empty or injected names are skipped`() {
        assertFalse(IslandFigureStorage.isBackupableFigure(""))
        assertFalse(IslandFigureStorage.isBackupableFigure("island_figure_.png"))
        // 路径穿越类文件名不进备份
        assertFalse(IslandFigureStorage.isBackupableFigure("island_figure_1.png/../../evil"))
    }
}
