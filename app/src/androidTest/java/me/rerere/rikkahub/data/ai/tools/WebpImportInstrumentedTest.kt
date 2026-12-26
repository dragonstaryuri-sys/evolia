package me.rerere.rikkahub.data.ai.tools

import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.rikkahub.data.ai.tools.sandbox.SandboxCommandExecutor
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

/** 导入只保留原文件。经实际 sandbox_command convert 链路验证显式转换与失败处理。 */
@RunWith(AndroidJUnit4::class)
class WebpImportInstrumentedTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var sandbox: PythonSandbox
    private lateinit var assistantId: Uuid
    private lateinit var sourceDir: File

    @Before
    fun setup() {
        assistantId = Uuid.random()
        sourceDir = File(context.cacheDir, "webp-test-$assistantId").apply { check(mkdir()) }
        // 使用独立 filesDir，避免随机短 ID 与用户沙箱碰撞。
        sandbox = PythonSandbox(object : ContextWrapper(context) {
            override fun getFilesDir() = sourceDir
        })
    }

    private fun convert(name: String) = SandboxCommandExecutor(
        sandbox.getWorkDir(assistantId),
        imageConverter = sandbox::convertImageToPng,
    ).execute("convert $name")

    @After
    fun teardown() {
        if (::sourceDir.isInitialized) sourceDir.deleteRecursively()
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
        assertEquals(sandbox.getWorkDir(assistantId), workDir)
        val code = """
            from PIL import Image
            img = Image.open(r'''$filename''')
            img.load()
            print(img.size[0], img.size[1])
        """.trimIndent()
        val result = kotlinx.coroutines.runBlocking {
            me.rerere.rikkahub.data.ai.tools.python.PythonExecution(context, sandbox).run(assistantId, code).response
        }
        val error = result["error"]?.jsonPrimitive?.contentOrNull
        assertNull("Pillow open failed: $error", error)
        return result["stdout"]?.jsonPrimitive?.contentOrNull?.trim()
    }

    // ------------------------------------------------------------------
    // 显式转换与 Pillow 实读
    // ------------------------------------------------------------------

    @Test
    fun webpImportKeepsOriginalAndExplicitCommandGeneratesPng() {
        val width = 120
        val height = 90
        val source = writeWebpSource("cat.webp", width, height)

        val result = sandbox.importFile(assistantId, Uri.fromFile(source), "cat.webp")

        assertEquals("cat.webp", result.relativePath)
        assertEquals(listOf("cat.webp"), sandbox.getWorkDir(assistantId).list()!!.toList())
        val command = convert(result.relativePath)
        assertTrue(command.output, command.success)
        assertEquals("cat_converted.png", command.writtenPath)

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
        val converted = sandboxFile(command.writtenPath!!)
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
        val command = convert(result.relativePath)
        assertTrue(command.output, command.success)
        val size = pillowImageSize(sandbox.getWorkDir(assistantId), command.writtenPath!!)
        assertEquals("150 60", size)
    }

    // ------------------------------------------------------------------
    // 导入不依赖后缀或内容推断，不擅自重编码。
    @Test
    fun mislabeledWebpIsImportedByteForByte() {
        val source = writeWebpSource("mislabeled.png")
        val result = sandbox.importFile(assistantId, Uri.fromFile(source), "attachment_0.png")
        assertEquals("attachment_0.png", result.relativePath)
        assertTrue(sandboxFile(result.relativePath).readBytes().contentEquals(source.readBytes()))
        assertEquals(listOf(result.relativePath), sandbox.getWorkDir(assistantId).list()!!.toList())
    }

    @Test
    fun repeatedConversionDoesNotOverwritePreviousCopy() {
        val source = writeWebpSource("dup.webp")
        val input = sandbox.importFile(assistantId, Uri.fromFile(source), "dup.webp").relativePath
        val first = convert(input)
        assertEquals("dup_converted.png", first.writtenPath)
        val before = sandboxFile(first.writtenPath!!).readBytes()
        val second = convert(input)
        assertEquals("dup_converted-1.png", second.writtenPath)
        assertTrue(before.contentEquals(sandboxFile(first.writtenPath!!).readBytes()))
        assertPngHeader(sandboxFile(second.writtenPath!!))
    }

    // PNG / JPG 导入不触发转换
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
        assertEquals("plain.png", pngResult.relativePath)

        val jpgResult = sandbox.importFile(assistantId, Uri.fromFile(jpgFile), "plain.jpg")
        assertEquals("plain.jpg", jpgResult.relativePath)

        // 只应存在两个原始文件，无转换副本
        val workDirFiles = sandbox.getWorkDir(assistantId).listFiles().orEmpty().map { it.name }
        assertEquals(setOf("plain.png", "plain.jpg"), workDirFiles.toSet())
    }

    // ------------------------------------------------------------------
    // 损坏和空 WebP
    // ------------------------------------------------------------------

    @Test
    fun corruptWebpKeepsOriginalWithoutBrokenCopy() {
        val corrupt = File(sourceDir, "corrupt.webp")
        corrupt.writeBytes(ByteArray(256) { (it % 251).toByte() }) // 非 WebP 内容 + .webp 命名

        val result = sandbox.importFile(assistantId, Uri.fromFile(corrupt), "corrupt.webp")

        assertFalse(convert(result.relativePath).success)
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

        assertFalse(convert(result.relativePath).success)
        assertTrue(sandboxFile("empty.webp").isFile)
        assertEquals(0L, sandboxFile("empty.webp").length())
        assertEquals(listOf("empty.webp"), sandbox.getWorkDir(assistantId).list()!!.toList())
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
