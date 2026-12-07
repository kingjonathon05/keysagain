package app.keysagain.backend

import app.keysagain.backend.notes.HostRateLimiter
import app.keysagain.backend.notes.MuseScore
import app.keysagain.backend.notes.NotesQuery
import app.keysagain.backend.notes.PageCache
import app.keysagain.backend.notes.RobotsTxt
import app.keysagain.backend.notes.SourceException
import app.keysagain.backend.notes.USER_AGENT
import app.keysagain.backend.notes.sources.BitMidiConnector
import app.keysagain.backend.notes.sources.FreeMidiConnector
import app.keysagain.backend.notes.sources.MidiWorldConnector
import app.keysagain.backend.notes.sources.Midis101Connector
import app.keysagain.backend.notes.sources.MutopiaConnector
import app.keysagain.backend.notes.sources.VgMusicConnector
import app.keysagain.model.NotesSource
import app.keysagain.model.remote.NotesSearchEvent
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

class NotesSourcesTest {
    private fun fixture(name: String) = javaClass.getResource("/notes/$name")!!.readText()

    // ---------- robots.txt ----------

    @Test
    fun `robots parser follows groups, longest match and wildcards`() {
        val bitmidi = RobotsTxt.parse("User-agent: *\nDisallow: /uploads/\n\nUser-agent: AhrefsBot\nCrawl-Delay: 300\n")
        assertTrue(bitmidi.isAllowed(USER_AGENT, "/search?q=clocks"))
        assertFalse(bitmidi.isAllowed(USER_AGENT, "/uploads/24955.mid"))

        val r = RobotsTxt.parse(
            """
            User-agent: *
            Disallow: /private
            Allow: /private/ok
            Disallow: /*.php$

            User-agent: KeysAgainPersonal
            User-agent: OtherBot
            Disallow: /no-keys
            """.trimIndent(),
        )
        // Our own group replaces the * group.
        assertTrue(r.isAllowed(USER_AGENT, "/private"))
        assertFalse(r.isAllowed(USER_AGENT, "/no-keys/x"))
        assertFalse(r.isAllowed("SomeBot/1.0", "/private/x"))
        assertTrue(r.isAllowed("SomeBot/1.0", "/private/ok/1"))
        assertFalse(r.isAllowed("SomeBot/1.0", "/a/b.php"))
        assertTrue(r.isAllowed("SomeBot/1.0", "/a/b.php?x=1"))
        assertTrue(RobotsTxt.parse("User-agent: *\nDisallow:\n").isAllowed(USER_AGENT, "/anything"))
        assertFalse(RobotsTxt.parse("User-agent: *\nDisallow: /\n").isAllowed(USER_AGENT, "/"))
    }

    // ---------- Rate limiter ----------

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `one request at a time per host with a polite gap`() = runTest {
        val limiter = HostRateLimiter(1500, now = { testScheduler.currentTime })
        val log = Collections.synchronizedList(ArrayList<Pair<String, Long>>())
        val inFlight = HashMap<String, Int>()
        fun req(host: String) = async {
            limiter.run(host) {
                synchronized(inFlight) { inFlight[host] = (inFlight[host] ?: 0) + 1; assertEquals(1, inFlight[host]) }
                log += host to testScheduler.currentTime
                delay(200)
                synchronized(inFlight) { inFlight[host] = inFlight[host]!! - 1 }
            }
        }
        listOf(req("a.test"), req("a.test"), req("b.test"), req("a.test")).awaitAll()
        val a = log.filter { it.first == "a.test" }.map { it.second }
        // Each request on a host starts at least 1.5 s after the previous one ended (200 ms each).
        assertEquals(listOf(0L, 1700L, 3400L), a)
        // Another host isn't held up.
        assertEquals(0L, log.single { it.first == "b.test" }.second)
    }

    // ---------- Parsers against saved pages ----------

    @Test
    fun `bitmidi search page`() {
        val c = BitMidiConnector.parseSearch(fixture("bitmidi_search.html"))
        assertEquals(15, c.size)
        assertEquals("coldplay-clocks", c[0].title)
        assertEquals("https://bitmidi.com/uploads/24955.mid", c[0].fileUrl)
        assertEquals("https://bitmidi.com/coldplay-clocks-mid", c[0].pageUrl)
        assertEquals("Coldplay - The Scientist.mid", c[2].fileName)
        assertTrue(c.all { it.source == NotesSource.BITMIDI && it.fileUrl.endsWith(".mid") })
    }

    @Test
    fun `freemidi search and song pages`() {
        val c = FreeMidiConnector.parseSearch(fixture("freemidi_search.html"))
        assertEquals(listOf("Clocks", "Clocks (2)", "Clocks (3)"), c.map { it.title })
        assertTrue(c.all { it.artist == "Coldplay" })
        assertEquals("https://freemidi.org/getter-2477", c[0].fileUrl)
        assertEquals("https://freemidi.org/download3-2477-clocks-coldplay", c[0].pageUrl)
        assertEquals("https://freemidi.org/getter-2477", FreeMidiConnector.parseGetter(fixture("freemidi_detail.html")))
        // Seen live: some titles are stored double-encoded.
        assertEquals("Get Back (Let It Be Naked… Ver.)", FreeMidiConnector.demojibake("Get Back (Let It Be Nakedâ€¦ Ver.)"))
        assertEquals("Für Elise", FreeMidiConnector.demojibake("Für Elise"))
    }

    @Test
    fun `midiworld search page`() {
        val c = MidiWorldConnector.parseSearch(fixture("midiworld_search.html"))
        assertEquals(7, c.size)
        assertEquals("Yesterday", c[0].title); assertEquals("Boyz 2 Men", c[0].artist)
        assertEquals("https://www.midiworld.com/download/202", c[0].fileUrl)
        val beatles = c.single { it.artist == "The Beatles" }
        assertEquals("https://www.midiworld.com/download/2433", beatles.fileUrl)
        val single = MidiWorldConnector.parseSearch(fixture("midiworld_search_single.html")).single()
        assertEquals("coldplay clocks", single.title); assertNull(single.artist)
    }

    @Test
    fun `mutopia results page`() {
        val c = MutopiaConnector.parseSearch(fixture("mutopia_search.html"))
        assertEquals(3, c.size)
        val first = c[0]
        assertEquals("Minuet in B-flat major (for Piano)", first.title)
        assertEquals("J. S. Bach", first.artist)
        assertEquals("https://www.mutopiaproject.org/ftp/BachJS/BWVAnh118/BWV-118/BWV-118.mid", first.fileUrl)
        assertEquals("https://www.mutopiaproject.org/ftp/BachJS/BWVAnh118/BWV-118/BWV-118-a4.pdf", first.sheetMusicUrl)
        assertEquals("https://www.mutopiaproject.org/cgibin/piece-info.cgi?id=1014", first.pageUrl)
        assertEquals("Public Domain", first.licence)
        assertTrue(MutopiaConnector.parseSearch(fixture("mutopia_search_empty.html")).isEmpty())
    }

    @Test
    fun `vgmusic console page`() {
        val url = "https://www.vgmusic.com/music/console/nintendo/switch/"
        val e = VgMusicConnector.parseConsole(fixture("vgmusic_switch.html"), url)
        assertTrue(e.size >= 10)
        val g = e.first { it.song == "Green Hill Zone: Act 2" }
        assertEquals("Sonic Mania", g.game)
        assertEquals("https://www.vgmusic.com/music/console/nintendo/switch/SM_GreenHillZoneAct2.mid", g.fileUrl)
    }

    @Test
    fun `midis101 search page`() {
        val c = Midis101Connector.parseSearch(fixture("midis101_search.html"))
        assertEquals(22, c.size)
        assertEquals("Beatlesletitbe", c[0].title)
        assertEquals("https://midis101.com/download/63818-beatlesletitbe", c[0].fileUrl)
        assertEquals("https://midis101.com/free-midi/63818-beatlesletitbe", c[0].pageUrl)
        val single = c.single { it.fileUrl.endsWith("/29919-letitbe-beatles") }
        assertEquals("letitbe beatles", single.fileName)
        assertTrue(c.all { it.source == NotesSource.MIDIS101 && it.artist == null })
        assertTrue(Midis101Connector.parseSearch(fixture("midis101_search_empty.html")).isEmpty())
        assertEquals("let%20it%20be", Midis101Connector.pathSegment(" let it be "))
    }

    @Test
    fun `a changed layout is an error, not an empty result`() {
        val junk = "<html><body><p>We moved!</p></body></html>"
        for (parse in listOf<(String) -> Any>({ BitMidiConnector.parseSearch(it) }, { FreeMidiConnector.parseSearch(it) }, { MidiWorldConnector.parseSearch(it) }, { MutopiaConnector.parseSearch(it) }, { Midis101Connector.parseSearch(it) })) {
            try {
                parse(junk); throw AssertionError("expected a SourceException")
            } catch (_: SourceException) {
            }
        }
        assertEquals("https://musescore.com/sheetmusic?text=Clocks+Coldplay", MuseScore.searchUrl(" Clocks Coldplay "))
    }

    @Test
    fun `search text drops remaster suffixes`() {
        assertEquals("Clocks", NotesQuery("Clocks - Remastered 2008").cleanTitle)
        assertEquals("Clocks Coldplay", NotesQuery("Clocks (Live)", "Coldplay, Rihanna").titleAndArtist)
        // The sites match literally: no apostrophes or accents (seen live on FreeMidi, MidiWorld and Mutopia).
        assertEquals("Dont Stop Believin", NotesQuery("Don't Stop Believin'").cleanTitle)
        assertEquals("Fur Elise", NotesQuery("Für Elise").cleanTitle)
        assertEquals("Zeldas Lullaby", NotesQuery("Zelda’s Lullaby").cleanTitle)
    }

    @Test
    fun `fallback queries for free text, title plus artist and accents`() {
        // Free text with the artist at the end or the start: drop words from either side.
        assertEquals(
            listOf("let it be beatles", "let it be", "it be beatles", "let it", "be beatles"),
            NotesQuery("let it be beatles").variants().map { it.title },
        )
        assertEquals(
            listOf("ed sheeran shape of you", "ed sheeran shape of", "sheeran shape of you", "ed sheeran shape", "shape of you"),
            NotesQuery("ed sheeran shape of you").variants().map { it.title },
        )
        // An explicit separator splits first.
        assertEquals(listOf("Queen - Bohemian Rhapsody", "Queen", "Bohemian Rhapsody"), NotesQuery("Queen - Bohemian Rhapsody").variants().map { it.title }.take(3))
        assertEquals("Queen Bohemian Rhapsody", NotesQuery("Queen - Bohemian Rhapsody").variants().first().cleanTitle)
        // One word: nothing to drop.
        assertEquals(listOf("hallelujah"), NotesQuery("hallelujah").variants().map { it.title })
        // Title + artist: the title, then the artist alone (composer search on Mutopia); the accent stem as well.
        assertEquals(listOf("Gymnopedie No. 1", "Gymnop", "Erik Satie"), NotesQuery("Gymnopédie No. 1", "Erik Satie").variants().map { it.cleanTitle })
        assertEquals(listOf("Clocks", "Coldplay"), NotesQuery("Clocks - Remastered 2009", "Coldplay").variants().map { it.cleanTitle })
        // Filler-only fallbacks ("of me", "me") are never sent.
        assertEquals(listOf("all of me", "all of", "all"), NotesQuery("all of me").variants().map { it.title })
    }

    // ---------- Real connectors through the polite fetcher, against a fake web ----------

    @Test
    fun `real connectors end to end - robots, cookies and politeness`() {
        val midi = TestMidi.song()
        val requests = Collections.synchronizedList(ArrayList<String>())
        val text = headersOf(HttpHeaders.ContentType, "text/html; charset=utf-8")
        val e = TestEnv(
            configure = { it },
            connectors = null, // the real five
        ) { req ->
            val u = req.url
            requests += "${u.host}${u.encodedPath}"
            assertEquals(USER_AGENT, req.headers[HttpHeaders.UserAgent])
            when {
                u.encodedPath == "/robots.txt" && u.host == "bitmidi.com" -> respond("User-agent: *\nDisallow: /uploads/\n", HttpStatusCode.OK, text)
                u.encodedPath == "/robots.txt" && u.host == "www.midiworld.com" -> respond("<html>404</html>", HttpStatusCode.NotFound, text)
                u.encodedPath == "/robots.txt" && u.host == "www.vgmusic.com" -> respond("<html><title>404 Not Found</title></html>", HttpStatusCode.NotFound, text)
                u.encodedPath == "/robots.txt" -> respond("User-agent: *\nAllow: /\n", HttpStatusCode.OK, text)
                u.host == "bitmidi.com" && u.encodedPath == "/search" -> respond(fixture("bitmidi_search.html"), HttpStatusCode.OK, text)
                u.host == "freemidi.org" && u.encodedPath == "/search" -> respond(fixture("freemidi_search.html"), HttpStatusCode.OK, text)
                u.host == "freemidi.org" && u.encodedPath.startsWith("/download3-") ->
                    respond(fixture("freemidi_detail.html"), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType to listOf("text/html"), HttpHeaders.SetCookie to listOf("PHPSESSID=abc123; path=/")))
                u.host == "freemidi.org" && u.encodedPath.startsWith("/getter-") -> {
                    // Only with the session cookie and the song page as referer.
                    if (req.headers[HttpHeaders.Cookie] == "PHPSESSID=abc123" && req.headers[HttpHeaders.Referrer]?.contains("download3-") == true) respond(midi, HttpStatusCode.OK)
                    else respond("<html>no</html>", HttpStatusCode.OK, text)
                }
                u.host == "www.midiworld.com" && u.encodedPath == "/search/" -> respond(fixture("midiworld_search_single.html"), HttpStatusCode.OK, text)
                u.host == "www.midiworld.com" && u.encodedPath.startsWith("/download/") -> respond(midi, HttpStatusCode.OK)
                u.host == "www.mutopiaproject.org" -> respond(fixture("mutopia_search_empty.html"), HttpStatusCode.OK, text)
                u.host == "www.vgmusic.com" -> respond(fixture("vgmusic_switch.html"), HttpStatusCode.OK, text)
                u.host == "midis101.com" && u.encodedPath.startsWith("/search/") -> respond(fixture("midis101_search_empty.html"), HttpStatusCode.OK, text)
                else -> respond("not found", HttpStatusCode.NotFound)
            }
        }
        val outcome = runBlocking { e.backend.notes.engine.searchAll(app.keysagain.backend.notes.NotesSearchRequest("Clocks", "Coldplay", 200_000)) }
        // BitMidi lists files but its robots.txt forbids /uploads/: that source fails, the rest carry on.
        assertEquals("robots.txt doesn't allow downloading files from BitMidi", outcome.sourceErrors[NotesSource.BITMIDI])
        assertTrue(requests.none { it.startsWith("bitmidi.com/uploads") })
        // FreeMidi and MidiWorld serve the same (fake) file: one merged result.
        assertEquals(1, outcome.results.size)
        val r = outcome.results.single()
        assertEquals(setOf(NotesSource.FREEMIDI, NotesSource.MIDIWORLD), (r.alsoOn + r.source).toSet())
        assertTrue(r.matchScore >= 85)
        // Mutopia found nothing; VGMusic's catalogue has no Clocks. Neither is an error.
        assertNull(outcome.sourceErrors[NotesSource.MUTOPIA])
        assertNull(outcome.sourceErrors[NotesSource.VGMUSIC])
        assertNull(outcome.sourceErrors[NotesSource.MIDIS101])
        // Mutopia found nothing for the title, so it tried the artist alone; FreeMidi found Clocks at once.
        assertEquals(2, requests.count { it.startsWith("www.mutopiaproject.org/cgibin") })
        assertEquals(1, requests.count { it == "freemidi.org/search" })
        assertTrue(requests.contains("midis101.com/search/Clocks"))
        // robots.txt is read once per site.
        assertEquals(1, requests.count { it == "freemidi.org/robots.txt" })

        val statuses = runBlocking { e.backend.notes.sourceStatus(refresh = false) }.associateBy { it.source }
        assertFalse(statuses.getValue(NotesSource.BITMIDI).robotsAllowed)
        assertTrue(statuses.getValue(NotesSource.FREEMIDI).robotsAllowed)
        assertTrue(statuses.getValue(NotesSource.MIDIWORLD).robotsAllowed)
        assertTrue(statuses.getValue(NotesSource.FREEMIDI).lastOkMs != null)
    }

    @Test
    fun `vgmusic searches its cached catalogue`() {
        val pages = object : PageCache {
            val m = HashMap<String, String>()
            override fun page(url: String, maxAgeMs: Long) = m[url]
            override fun putPage(url: String, body: String) { m[url] = body }
        }
        val c = VgMusicConnector(pages, consolePaths = listOf("/music/console/nintendo/switch/", "/music/console/nintendo/snes/"), maxNewPagesPerSearch = 1)
        var fetches = 0
        val fetch = app.keysagain.backend.notes.Fetcher { url, _ ->
            fetches++
            app.keysagain.backend.notes.FetchResponse(200, fixture("vgmusic_switch.html").toByteArray(), mapOf("Content-Type" to listOf("text/html")), url)
        }
        val found = runBlocking { c.search(NotesQuery("Green Hill Zone"), fetch) }
        assertEquals(1, fetches)
        // Song as the title, game in the artist slot.
        assertEquals("Green Hill Zone: Act 2", found.first().title)
        assertEquals("Sonic Mania", found.first().artist)
        assertEquals(1, c.missingPages())
        runBlocking { c.warmUp(fetch) }
        assertEquals(0, c.missingPages())
        runBlocking { c.search(NotesQuery("Green Hill Zone"), fetch) }
        assertEquals(2, fetches)
        // Free text naming the game too still finds it (local search tries every fallback query).
        assertEquals("Green Hill Zone: Act 2", runBlocking { c.search(NotesQuery("sonic mania green hill zone act 2"), fetch) }.first().title)
    }
}
