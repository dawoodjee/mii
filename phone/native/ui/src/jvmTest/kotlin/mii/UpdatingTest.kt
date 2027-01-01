package mii

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.*

/** What is believed of the server's answer, and the download itself, from a small server on this computer. */
class UpdatingTest {
    private val folder: File = Files.createTempDirectory("mii").toFile()
    private val content = ByteArray(300_000) { (it * 7).toByte() }
    private var status = 200
    private var sent = content
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/files/mii.apk") { it.responseHeaders["Location"] = "/files/other.apk"; it.sendResponseHeaders(status, sent.size.toLong()); it.responseBody.use { out -> out.write(sent) } }
        start()
    }
    private val to = File(folder, "mii-9.apk")
    private val update = Update(9, "0.14.0", "", "/files/mii.apk", content.size.toLong(), MessageDigest.getInstance("SHA-256").digest(content).toHexString())

    private fun get(progress: (Float) -> Unit = {}, stopped: () -> Boolean = { false }) = update.download("http://127.0.0.1:${server.address.port}${update.path}", to, stopped, progress)

    @AfterTest
    fun stop() { server.stop(0); folder.deleteRecursively() }

    @Test
    fun `a whole file arrives and is checked`() {
        val seen = mutableListOf<Float>()
        get(seen::add)
        assertContentEquals(content, to.readBytes())
        assertTrue(update.isIn(to))
        assertEquals(1f, seen.last())
        assertEquals(seen.sorted(), seen)
    }

    @Test
    fun `nothing wrong stays on the phone`() {
        for ((name, bytes) in listOf("damaged" to content.copyOf().also { it[5]++ }, "halfway" to content.copyOf(1000), "damaged" to content + 1)) {
            sent = bytes
            assertContains(assertFailsWith<NoUpdate> { get() }.message!!, name)
            assertEquals(emptyList(), folder.list()!!.toList())
        }
        sent = content
        for (code in listOf(404, 302, 500)) { status = code; assertFailsWith<NoUpdate> { get() } }
        status = 200
        get(stopped = { true })
        server.stop(0)
        assertFailsWith<NoUpdate> { get() }
        assertEquals(emptyList(), folder.list()!!.toList())
    }

    @Test
    fun `only something newer from this server counts`() {
        val good = mapOf("code" to 9L, "name" to "0.14.0", "notes" to null, "path" to "/files/mii%20test-9.apk", "size" to 7_000_000L, "sha256" to "0f".repeat(32))
        assertEquals("0.14.0", updateFrom(good, 8)!!.name)
        assertNull(updateFrom(good, 9))
        assertNull(updateFrom(emptyMap(), 8))
        for ((field, wrong) in listOf(
            "path" to "https://example.com/mii.apk", "path" to "/files/../mii.apk", "path" to "//example.com/mii.apk", "path" to "/files/a@b/c", "path" to null,
            "code" to "9", "size" to 0L, "size" to 200_000_000L, "sha256" to "abc", "name" to "a\nb", "name" to null,
        )) assertNull(updateFrom(good + (field to wrong), 8), "$field $wrong")
        assertTrue(SERVER.startsWith("https://"))
    }
}
