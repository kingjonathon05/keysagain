package app.keysagain.update.install

import app.keysagain.update.SigningCertificates
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ApkDownloaderTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var server: MockWebServer
    private val payload = ByteArray(700_000) { (it * 31 % 251).toByte() }
    private val sha = SigningCertificates.sha256Hex(payload)

    @Before fun setUp() { server = MockWebServer().apply { start() } }
    @After fun tearDown() { server.shutdown() }

    private fun ok() = MockResponse().setResponseCode(200).setBody(Buffer().write(payload))

    @Test fun `downloads with progress and checksum`() = runTest {
        server.enqueue(ok())
        val dest = tmp.root.resolve("u/app.apk")
        var last = -1L
        var calls = 0
        val result = ApkDownloader(OkHttpClient()).download(server.url("/a.apk").toString(), dest, payload.size.toLong(), sha) { read, total ->
            assertTrue(read >= last); last = read; calls++
            assertEquals(payload.size.toLong(), total)
        }
        assertEquals(sha, result)
        assertEquals(payload.size.toLong(), last)
        assertTrue(calls in 2..210)
        assertTrue(dest.readBytes().contentEquals(payload))
        assertFalse(dest.resolveSibling("app.apk.part").exists())
    }

    @Test fun `reuses a complete matching file without the network`() = runTest {
        val dest = tmp.root.resolve("app.apk").apply { writeBytes(payload) }
        assertEquals(sha, ApkDownloader(OkHttpClient()).download(server.url("/a.apk").toString(), dest, payload.size.toLong(), sha) { _, _ -> })
        assertEquals(0, server.requestCount)
    }

    @Test fun `checksum mismatch fails and leaves nothing behind`() = runTest {
        server.enqueue(ok())
        val dest = tmp.root.resolve("app.apk")
        try {
            ApkDownloader(OkHttpClient()).download(server.url("/a.apk").toString(), dest, payload.size.toLong(), "00".repeat(32)) { _, _ -> }
            fail()
        } catch (e: DownloadException) {
            assertTrue(e.message!!.contains("Checksum"))
        }
        assertFalse(dest.exists())
        assertFalse(dest.resolveSibling("app.apk.part").exists())
    }

    @Test fun `size mismatch and http errors fail`() = runTest {
        server.enqueue(ok())
        server.enqueue(MockResponse().setResponseCode(404))
        val d = ApkDownloader(OkHttpClient())
        val dest = tmp.root.resolve("app.apk")
        runCatching { d.download(server.url("/a.apk").toString(), dest, payload.size + 1L, null) { _, _ -> } }
            .onSuccess { fail() }.onFailure { assertTrue(it is DownloadException) }
        runCatching { d.download(server.url("/a.apk").toString(), dest, 0, null) { _, _ -> } }
            .onSuccess { fail() }.onFailure { assertTrue(it.message!!.contains("404")) }
    }
}
