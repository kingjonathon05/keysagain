package app.keysagain.update.data

import app.keysagain.update.GitHubRepo
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GitHubReleaseSourceTest {
    private lateinit var server: MockWebServer
    private val now = 1_700_000_000_000L

    @Before fun setUp() { server = MockWebServer().apply { start() } }
    @After fun tearDown() { server.shutdown() }

    private fun source() = GitHubReleaseSource(OkHttpClient(), GitHubRepo.KEYS_AGAIN, "KeysAgain-Test/1", server.url("/"), clock = { now })

    @Test fun `200 returns body and etag, with the right request`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setHeader("ETag", "W/\"abc\"").setBody("[]"))
        val r = source().fetch(null)
        assertEquals(FetchResult.Fresh("[]", "W/\"abc\""), r)
        val req = server.takeRequest()
        assertEquals("/repos/kingjonathon05/keysagain/releases?per_page=50", req.path)
        assertEquals("application/vnd.github+json", req.getHeader("Accept"))
        assertEquals("KeysAgain-Test/1", req.getHeader("User-Agent"))
        assertNull(req.getHeader("If-None-Match"))
        assertNull(req.getHeader("Authorization"))
    }

    @Test fun `sends If-None-Match and maps 304`() = runTest {
        server.enqueue(MockResponse().setResponseCode(304))
        assertEquals(FetchResult.NotModified, source().fetch("W/\"abc\""))
        assertEquals("W/\"abc\"", server.takeRequest().getHeader("If-None-Match"))
    }

    @Test fun `primary rate limit uses x-ratelimit-reset`() = runTest {
        val reset = now / 1000 + 1800
        server.enqueue(MockResponse().setResponseCode(403).setHeader("x-ratelimit-remaining", "0").setHeader("x-ratelimit-reset", reset.toString()))
        assertEquals(FetchResult.RateLimited(reset * 1000), source().fetch(null))
    }

    @Test fun `secondary rate limit uses retry-after`() = runTest {
        server.enqueue(MockResponse().setResponseCode(429).setHeader("retry-after", "120"))
        assertEquals(FetchResult.RateLimited(now + 120_000), source().fetch(null))
    }

    @Test fun `other errors are failures`() = runTest {
        server.enqueue(MockResponse().setResponseCode(403))
        assertEquals(403, (source().fetch(null) as FetchResult.Failed).httpCode)
        server.enqueue(MockResponse().setResponseCode(500))
        assertEquals(500, (source().fetch(null) as FetchResult.Failed).httpCode)
    }

    @Test fun `network errors are failures without a code`() = runTest {
        server.shutdown()
        val r = source().fetch(null)
        assertTrue(r is FetchResult.Failed && r.httpCode == null)
    }
}
