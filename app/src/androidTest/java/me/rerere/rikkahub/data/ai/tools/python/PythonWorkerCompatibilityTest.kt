package me.rerere.rikkahub.data.ai.tools.python

import android.graphics.BitmapFactory
import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import me.rerere.rikkahub.data.ai.tools.LocalTools
import me.rerere.rikkahub.data.ai.tools.PythonSandbox
import me.rerere.rikkahub.data.extensions.runtime.DraftNetwork
import org.koin.core.context.GlobalContext
import org.junit.Assert.*
import org.junit.Test

class PythonWorkerCompatibilityTest {
    private val host = InstrumentationRegistry.getInstrumentation().targetContext

    private fun worker(): PythonWorkerClient {
        val client = PythonWorkerClient(host)
        assertTrue("Missing isolated Python service", client.available())
        return client
    }

    @Test fun dataAnalysisPlotOfficeAndHostIsolation() = runBlocking(Dispatchers.IO) {
        val client = worker()
        val root = File(host.noBackupFilesDir, "worker-test-" + UUID.randomUUID())
        val work = File(root, "work")
        try {
            val csv = File(work, "输入/amounts.csv")
            assertTrue(csv.parentFile!!.mkdirs())
            csv.writeText("n\n12.5\n7.5\n")
            val privateMarker = File(root, "private-marker")
            privateMarker.writeText("synthetic")
            assertEquals("synthetic", privateMarker.readText())
            val script = """
                import os, numpy, pandas, requests, docx, pptx, pypdf, openpyxl
                from PIL import Image
                from pathlib import Path
                assert os.getuid() != ${Process.myUid()}
                marker = Path(${JsonPrimitive(privateMarker.absolutePath)})
                try:
                    os.open(marker, os.O_RDONLY)
                    raise AssertionError("host readable")
                except (PermissionError, FileNotFoundError):
                    pass
                frame = pandas.read_csv('输入/amounts.csv')
                assert frame.n.sum() == 20
                frame.to_excel('test.xlsx', index=False)
                assert pandas.read_excel('test.xlsx').n.sum() == 20
                frame.to_excel('second.xlsx', engine='openpyxl', index=False)
                assert pandas.read_excel('second.xlsx').n.sum() == 20
                document = docx.Document()
                document.add_paragraph("午餐")
                document.save("结果.docx")
                assert docx.Document("结果.docx").paragraphs[-1].text == "午餐"
                slides = pptx.Presentation()
                slides.slides.add_slide(slides.slide_layouts[0])
                slides.save("slides.pptx")
                assert len(pptx.Presentation("slides.pptx").slides) == 1
                pdf = pypdf.PdfWriter()
                pdf.add_blank_page(width=100, height=100)
                with open("example.pdf", "wb") as f:
                    pdf.write(f)
                assert len(pypdf.PdfReader("example.pdf").pages) == 1
                Image.new('RGB', (3,4)).save('small.png')
                plt.plot(frame.n)
                plt.title("合计")
                Path('输入/out.bin').write_bytes(bytes(range(256))*2048)
                try:
                    Path('../outside-work').write_text('synthetic')
                    raise AssertionError("unexpected write")
                except (PermissionError, FileNotFoundError):
                    pass
                import requests, socket
                try:
                    socket.socket(socket.AF_INET, socket.SOCK_STREAM)
                    raise AssertionError("unexpected raw socket")
                except OSError:
                    pass
                try:
                    requests.get("https://fixture.invalid/")
                    raise AssertionError("network not disabled")
                except requests.ConnectionError as error:
                    assert "PYTHON_NETWORK_DISABLED" in str(error), str(error)
                print('worker-ok')
            """.trimIndent()
            client.execute(script, work) { response ->
                val json = Json.parseToJsonElement(response.text).jsonObject
                assertEquals(response.text.take(450), "worker-ok\n", json["stdout"]?.jsonPrimitive?.content)
                assertNotNull(BitmapFactory.decodeFile(File(response.dir, "figure.png").path))
                assertEquals(4, BitmapFactory.decodeFile(File(response.dir, "small.png").path).height)
                assertTrue(File(response.dir, "test.xlsx").length() > 1024)
                assertEquals(524288L, File(response.dir, "输入/out.bin").length())
                assertEquals(response.before["输入/amounts.csv"], response.after["输入/amounts.csv"])
                assertFalse("outside-work" in response.after)
            }
            assertEquals("synthetic", privateMarker.readText())
            assertFalse(File(work, "figure.png").exists())
            client.execute("(not os.path.exists('../outside-work'), not os.path.exists('test.xlsx'), 6*7)", work) {
                assertEquals(it.text.take(300), "(True, True, 42)",
                    Json.parseToJsonElement(it.text).jsonObject["result"]?.jsonPrimitive?.content)
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun originalToolRouteWritesBackOnlyToSelectedSandbox() = runBlocking(Dispatchers.IO) {
        worker()
        val root = File(host.noBackupFilesDir, "route-" + UUID.randomUUID()).apply { mkdir() }
        val sandbox = me.rerere.rikkahub.data.ai.tools.PythonSandbox(object : android.content.ContextWrapper(host) {
            override fun getFilesDir() = root
            override fun getNoBackupFilesDir() = root
        })
        try {
            val assistant = kotlin.uuid.Uuid.random()
            val work = sandbox.getWorkDir(assistant)
            File(work, "a.txt").writeText("input")
            File(work, "same.txt").writeText("untouched")
            val engine = PythonExecution(host, sandbox)
            val output = engine.run(assistant, """
                assert os.getuid() != ${Process.myUid()}
                os.rename("a.txt","b.txt")
                os.mkdir("nested")
                from pathlib import Path
                import tempfile
                with tempfile.TemporaryDirectory() as temp:
                    Path(temp, "scratch").write_text("temporary")
                path = Path("nested/📂.txt")
                path.write_text("save")
                with path.open("a") as f:
                    f.write("d")
                assert [x.name for x in path.parent.glob("*.txt")] == [path.name]
                os.replace(path, "nested/文件.txt")
                assert "nested" in next(os.walk("."))[1]
                os.makedirs("empty/child")
                Path("/tmp/discard").write_text("unpublished")
            """.trimIndent())
            assertEquals(output.response.toString(), setOf("b.txt", "nested/文件.txt"), output.changed)
            assertFalse(File(work, "a.txt").exists())
            assertEquals("input", File(work, "b.txt").readText())
            assertEquals("untouched", File(work, "same.txt").readText())
            assertTrue(File(work, "empty/child").isDirectory)
            assertFalse(File(work, "discard").exists())
            val bad = engine.run(assistant, """
                os.remove("nested/文件.txt")
                open("partial", "w").write("incomplete")
                raise ValueError("fixture")
            """.trimIndent())
            assertTrue("error" in bad.response && bad.changed.isEmpty())
            assertFalse(File(work, "partial").exists())
            assertEquals("saved", engine.run(assistant, "open('nested/文件.txt').read()")
                .response.getValue("result").jsonPrimitive.content)
        } finally { root.deleteRecursively() }
    }

    @Test fun binarySeekQuotaAndConflictingHostChanges() = runBlocking(Dispatchers.IO) {
        val client = worker()
        val work = File(host.noBackupFilesDir, "io-" + UUID.randomUUID()).apply { mkdir() }
        val file = File(work, "raw.bin")
        try {
            file.writeBytes(ByteArray(2 * 1024 * 1024) { it.toByte() })
            client.execute("""
                import errno, io
                fd = os.open('raw.bin', os.O_RDONLY)
                assert os.read(fd, 256) == bytes(range(256))
                try:
                    os.write(fd, b'no')
                    raise AssertionError('read-only descriptor')
                except io.UnsupportedOperation:
                    pass
                os.close(fd)
                with open('raw.bin', 'r+b') as f:
                    f.seek(-2, 2)
                    assert f.read() == bytes([254, 255])
                    f.seek(1024)
                    f.write(b'ab')
                    f.truncate(1026)
                    try:
                        f.truncate(129 * 1024 * 1024)
                        raise AssertionError('quota')
                    except OSError as err:
                        assert err.errno == errno.ENOSPC
            """.trimIndent(), work) {
                assertFalse(it.text, "error" in Json.parseToJsonElement(it.text).jsonObject)
                val bytes = File(it.dir, file.name).readBytes()
                assertEquals(1026, bytes.size)
                assertArrayEquals("ab".encodeToByteArray(), bytes.copyOfRange(1024, 1026))
            }
            val network = PythonNetwork({ true }) { _, _, _ ->
                file.writeText("newer")
                DraftNetwork.Download(200, null, ByteArray(0))
            }
            val error = runCatching {
                client.execute("import requests\nrequests.get('https://fixture.invalid/')", work, network) {
                    fail("stale output")
                }
            }.exceptionOrNull()
            assertEquals("PYTHON_INPUT_CHANGED", error?.message)
            assertEquals("newer", file.readText())
        } finally { work.deleteRecursively() }
    }

    @Test fun networkFramesAreBoundToTheOriginalGrant() = runBlocking(Dispatchers.IO) {
        val work = File(host.noBackupFilesDir, "network-" + UUID.randomUUID()).apply { mkdir() }
        var enabled = true
        var calls = 0
        val proxy = PythonNetwork({ enabled }) { request, _, authorize ->
            authorize()
            assertEquals("fixture.invalid", request.url.host)
            calls++
            if (request.url.encodedPath == "/revoke") enabled = false
            DraftNetwork.Download(200, "application/octet-stream", byteArrayOf(0, 1, -1))
        }
        try {
            val script = """
                import requests, urllib.request
                url = "https://fixture.invalid/"
                assert requests.get(url).content == bytes([0, 1, 255])
                with urllib.request.urlopen(url) as response:
                    assert response.read() == bytes([0, 1, 255])
                for path in ["revoke", "disabled"]:
                    try:
                        requests.get(url + path)
                        raise AssertionError("unexpected response")
                    except requests.ConnectionError as error:
                        assert "PYTHON_NETWORK_DISABLED" in str(error)
                print("proxy-ok")
            """.trimIndent()
            worker().execute(script, work, proxy) {
                assertEquals(it.text, "proxy-ok\n", Json.parseToJsonElement(it.text).jsonObject["stdout"]?.jsonPrimitive?.content)
            }
            assertEquals(3, calls)
        } finally { work.deleteRecursively() }
    }

    @Test fun realEvalRouteReturnsOnlyChangedFileLinks() = runBlocking(Dispatchers.IO) {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("phase1Fixture") == "true")
        val sandbox = PythonSandbox(host)
        val assistant = kotlin.uuid.Uuid.random()
        val dir = sandbox.getWorkDir(assistant)
        val output = File(dir, UUID.randomUUID().toString() + "-📁.txt")
        try {
            val eval = GlobalContext.get().get<LocalTools>().getPythonTools(assistant).single { it.name == "eval_python" }
            val result = eval.execute(buildJsonObject {
                put("code", "from pathlib import Path\nPath('${output.name}').write_text('new')")
            }).jsonObject
            val files = result["generated_files"]?.jsonArray
            assertEquals(result.toString(), output.name, files?.single()?.jsonObject?.get("name")?.jsonPrimitive?.content)
            assertEquals("new", output.readText())
            assertTrue("markdown_link" in files!!.single().jsonObject)
        } finally {
            output.delete()
            dir.delete()
        }
    }

    @Test fun cancellationDuringProxyAndRepeatedJobsStayIsolated() = runBlocking(Dispatchers.IO) {
        val client = worker()
        val work = File(host.noBackupFilesDir, "cancel-" + UUID.randomUUID()).apply { mkdir() }
        try {
            val started = CompletableDeferred<Unit>()
            val pending = PythonNetwork({ true }) { _, _, _ ->
                started.complete(Unit)
                awaitCancellation()
            }
            val task = launch {
                client.execute("import requests\nrequests.get('https://fixture.invalid/')", work, pending) {
                    fail("cancelled job published")
                }
            }
            withTimeout(20000) { started.await() }
            withTimeout(10000) { task.cancelAndJoin() }
            val times = mutableListOf<Long>()
            val processes = mutableSetOf<String>()
            repeat(4) {
                val start = android.os.SystemClock.elapsedRealtime()
                client.execute("(os.getpid(), os.getuid(), 'matplotlib.pyplot' in sys.modules)", work) {
                    val result = Json.parseToJsonElement(it.text).jsonObject["result"]?.jsonPrimitive?.content
                    assertTrue(it.text, result?.endsWith("False)") == true)
                    assertTrue(processes.add(checkNotNull(result)))
                }
                times.add(android.os.SystemClock.elapsedRealtime() - start)
            }
            android.util.Log.i("PythonFixture", "isolated jobs elapsed ms $times")
            Unit
        } finally { work.deleteRecursively() }
    }

    @Test fun timeoutRetainsHostFilesAndNextRunWorks() = runBlocking(Dispatchers.IO) {
        val client = worker()
        val root = File(host.noBackupFilesDir, "worker-timeout-" + UUID.randomUUID())
        assertTrue(root.mkdir())
        try {
            val source = File(root, "sample")
            source.writeText("before")
            val failure = runCatching {
                PythonWorkerClient(host, 3500).execute("open('sample','w').write('after')\nimport time\nend = time.monotonic() + 30\nwhile time.monotonic() < end: pass", root) {
                    fail("late response")
                }
            }.exceptionOrNull()
            assertNotNull(failure)
            assertTrue(failure.toString(), failure is java.io.IOException || failure?.message == "PYTHON_TIMEOUT")
            assertEquals("before", source.readText())
            client.execute("open('sample').read()", root) {
                assertEquals("before", Json.parseToJsonElement(it.text).jsonObject["result"]?.jsonPrimitive?.content)
            }
        } finally { root.deleteRecursively() }
    }
}
