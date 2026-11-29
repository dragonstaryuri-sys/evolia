package me.rerere.rikkahub.data.ai.tools

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.uuid.Uuid

/**
 * WebP 导入兼容转换（WebP → PNG）instrumented 测试：
 *
 * 1. 普通导出 WebP → 自动生成 PNG 副本，原始文件保留；
 * 2. 沙箱 Pillow 实读转换后的 PNG（Image.open / load / size，需求验收核心）；
 * 3. 预加载场景：WebP 内容 + 固定 .png 命名 → 内容嗅探触发转换；
 * 4. 重复导入 → 转换文件去重命名，不覆盖历史副本；
 * 5. PNG / JPG 导入不触发转换；
 * 6. 损坏 / 空 WebP → 转换失败返回 null，原始文件保留，不产生损坏副本。
 */
@RunWith(AndroidJUnit4::class)
class WebpImportInstrumentedTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var sandbox: PythonSandbox
    private lateinit var assistantId: Uuid
    private lateinit var sourceDir: File

    @Before
    fun setup() {
        sandbox = PythonSandbox(context)
        // 每次运行独立沙箱目录，互不污染；用后整体删除
        assistantId = Uuid.random()
        sourceDir = File(context.cacheDir, "webp_import_test_source").apply {
            deleteRecursively()
            mkdirs()
        }
    }

    @After
    fun teardown() {
        sandbox.getWorkDir(assistantId).deleteRecursively()
        sourceDir.deleteRecursively()
    }

    // ------------------------------------------------------------------
    // 构造测试源文件
    // ------------------------------------------------------------------

    /** 生成一张纯色 WebP 源图并返回其文件 */
    private fun writeWebpSource(name: String, width: Int = 120, height: Int = 90): File {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.rgb(0x3A, 0x6E, 0xA5))
        val file = File(sourceDir, name)
        file.outputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.WEBP, 90, out)
        }
        bitmap.recycle()
        assertTrue("webp source should exist: $name", file.exists() && file.length() > 0)
        return file
    }

    private fun sandboxFile(name: String): File = sandbox.getFile(assistantId, name)

    private fun assertPngHeader(file: File) {
        assertTrue(file.isFile)
        file.inputStream().use { input ->
            val magic = ByteArray(8)
            val read = input.read(magic)
            assertTrue(read >= 8)
            assertEquals(0x89.toByte(), magic[0])
            assertEquals(0x50.toByte(), magic[1]) // 'P'
            assertEquals(0x4E.toByte(), magic[2]) // 'N'
            assertEquals(0x47.toByte(), magic[3]) // 'G'
        }
    }

    /** 在沙箱工作目录内用 Pillow 打开并返回 "(width, height)" 文本（走与 Agent 相同的 executor 链路） */
    private fun pillowImageSize(workDir: File, filename: String): String? {
        val python = com.chaquo.python.Python.getInstance()
        val executor = python.getModule("executor")
        val code = """
            from PIL import Image
            img = Image.open(r'''$filename''')
            img.load()
            print(img.size[0], img.size[1])
        """.trimIndent()
        val resultJson = executor.callAttr("execute", code, workDir.absolutePath).toString()
        val result = Json.parseToJsonElement(resultJson).jsonObject
        val error = result["error"]?.jsonPrimitive?.contentOrNull
        assertNull("Pillow open failed: $error", error)
        return result["stdout"]?.jsonPrimitive?.contentOrNull?.trim()
    }

    // ------------------------------------------------------------------
    // 1 + 2. 基础转换与 Pillow 实读
    // ------------------------------------------------------------------

    @Test
    fun webpImportGeneratesPngCopyAndKeepsOriginal() {
        val width = 120
        val height = 90
        val source = writeWebpSource("cat.webp", width, height)

        val result = sandbox.importFile(assistantId, Uri.fromFile(source), "cat.webp")

        assertEquals("cat.webp", result.relativePath)
        assertEquals("cat_webp_converted.png", result.convertedRelativePath)

        // 原始 WebP 保留且内容仍是 WebP（RIFF....WEBP）
        val original = sandboxFile("cat.webp")
        assertTrue(original.isFile)
        original.inputStream().use { input ->
            val header = ByteArray(12)
            assertEquals(12, input.read(header))
            assertEquals('R'.code.toByte(), header[0])
            assertEquals('W'.code.toByte(), header[8])
            assertEquals('P'.code.toByte(), header[11])
        }

        // 转换副本是合法 PNG，尺寸与原图一致（未降采样）
        val converted = sandboxFile(result.convertedRelativePath!!)
        assertPngHeader(converted)
        val decoded = BitmapFactory.decodeFile(converted.absolutePath)
        assertNotNull(decoded)
        assertEquals(width, decoded.width)
        assertEquals(height, decoded.height)
        decoded.recycle()
    }

    @Test
    fun sandboxPillowCanReadConvertedPng() {
        val source = writeWebpSource("pillow_probe.webp", width = 150, height = 60)
        val result = sandbox.importFile(assistantId, Uri.fromFile(source), "pillow_probe.webp")
        val convertedName = result.convertedRelativePath
        assertNotNull(convertedName)

        val size = pillowImageSize(sandbox.getWorkDir(assistantId), convertedName!!)
        assertEquals("150 60", size)
    }

    // ------------------------------------------------------------------
    // 3. 预加载场景：WebP 内容 + .png 命名（内容嗅探触发）
    // ------------------------------------------------------------------

    @Test
    fun webpContentUnderPngNameIsConverted() {
        val source = writeWebpSource("mislabeled.png")

        val result = sandbox.importFile(assistantId, Uri.fromFile(source), "attachment_0.png")

        assertEquals("attachment_0.png", result.relativePath)
        assertEquals("attachment_0_webp_converted.png", result.convertedRelativePath)
        // 原样保留 + 副本均存在
        assertTrue(sandboxFile("attachment_0.png").isFile)
        assertTrue(sandboxFile("attachment_0_webp_converted.png").isFile)
    }

    // ------------------------------------------------------------------
    // 4. 重复导入：去重命名，不覆盖历史副本
    // ------------------------------------------------------------------

    @Test
    fun repeatedImportDoesNotOverwritePreviousCopy() {
        val source = writeWebpSource("dup.webp")

        val first = sandbox.importFile(assistantId, Uri.fromFile(source), "dup.webp")
        assertEquals("dup_webp_converted.png", first.convertedRelativePath)

        val second = sandbox.importFile(assistantId, Uri.fromFile(source), "dup.webp")
        assertEquals("dup_webp_converted_2.png", second.convertedRelativePath)

        // 历史副本未被覆盖
        assertTrue(sandboxFile("dup_webp_converted.png").isFile)
        assertTrue(sandboxFile("dup_webp_converted_2.png").isFile)
    }

    // ------------------------------------------------------------------
    // 5. PNG / JPG 导入不触发转换
    // ------------------------------------------------------------------

    @Test
    fun pngAndJpgImportStayUntouched() {
        val pngBitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
        pngBitmap.eraseColor(android.graphics.Color.WHITE)
        val pngFile = File(sourceDir, "plain.png")
        pngFile.outputStream().use { pngBitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val jpgFile = File(sourceDir, "plain.jpg")
        jpgFile.outputStream().use { pngBitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        pngBitmap.recycle()

        val pngResult = sandbox.importFile(assistantId, Uri.fromFile(pngFile), "plain.png")
        assertNull(pngResult.convertedRelativePath)

        val jpgResult = sandbox.importFile(assistantId, Uri.fromFile(jpgFile), "plain.jpg")
        assertNull(jpgResult.convertedRelativePath)

        // 只应存在两个原始文件，无转换副本
        val workDirFiles = sandbox.getWorkDir(assistantId).listFiles().orEmpty().map { it.name }
        assertEquals(setOf("plain.png", "plain.jpg"), workDirFiles.toSet())
    }

    // ------------------------------------------------------------------
    // 6. 异常场景：损坏 / 空 WebP
    // ------------------------------------------------------------------

    @Test
    fun corruptWebpKeepsOriginalWithoutBrokenCopy() {
        val corrupt = File(sourceDir, "corrupt.webp")
        corrupt.writeBytes(ByteArray(256) { (it % 251).toByte() }) // 非 WebP 内容 + .webp 命名

        val result = sandbox.importFile(assistantId, Uri.fromFile(corrupt), "corrupt.webp")

        assertNull(result.convertedRelativePath)
        assertTrue(sandboxFile("corrupt.webp").isFile)
        assertEquals(256L, sandboxFile("corrupt.webp").length())
        // 不产生损坏的转换副本
        val workDirFiles = sandbox.getWorkDir(assistantId).listFiles().orEmpty().map { it.name }
        assertEquals(setOf("corrupt.webp"), workDirFiles.toSet())
    }

    @Test
    fun emptyWebpKeepsOriginalWithoutBrokenCopy() {
        val empty = File(sourceDir, "empty.webp")
        empty.writeBytes(ByteArray(0))

        val result = sandbox.importFile(assistantId, Uri.fromFile(empty), "empty.webp")

        assertNull(result.convertedRelativePath)
        assertTrue(sandboxFile("empty.webp").isFile)
        assertEquals(0L, sandboxFile("empty.webp").length())
    }

    @Test
    fun webpHeaderValidationMatchesContent() {
        // 佐证测试：真 WebP 头命中、假内容不命中（对应 WebpConvertRules 内容嗅探）
        val source = writeWebpSource("probe.webp")
        val header = source.inputStream().use { input ->
            val buffer = ByteArray(12)
            assertEquals(12, input.read(buffer))
            buffer
        }
        assertTrue(WebpConvertRules.isWebpHeader(header))
        assertFalse(WebpConvertRules.isWebpHeader(ByteArray(12)))
    }
}
