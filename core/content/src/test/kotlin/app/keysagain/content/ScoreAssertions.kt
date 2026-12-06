package app.keysagain.content

import app.keysagain.model.Score
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

/** Structural checks every generated or built-in Score must pass. */
object ScoreAssertions {
    fun assertWellFormed(score: Score, checkXml: Boolean = true) {
        val label = score.id
        assertTrue("$label has notes", score.notes.isNotEmpty())
        score.notes.forEachIndexed { i, n ->
            assertEquals("$label ids are sequential", i, n.id)
            assertTrue("$label pitch range", n.pitch in 21..108)
            assertTrue("$label duration > 0", n.durationTicks > 0)
            assertTrue("$label finger 1..5", n.finger == null || n.finger in 1..5)
            val m = score.measures[n.measureIndex]
            assertTrue("$label note $i starts in its measure", n.startTick >= m.startTick && n.startTick < m.startTick + m.lengthTicks)
            if (i > 0) {
                val p = score.notes[i - 1]
                assertTrue("$label sorted", p.startTick < n.startTick || (p.startTick == n.startTick && p.pitch <= n.pitch))
            }
        }
        for (i in 1 until score.measures.size) {
            val a = score.measures[i - 1]
            assertEquals("$label measures contiguous", a.startTick + a.lengthTicks, score.measures[i].startTick)
        }
        assertTrue("$label ends after last note", score.endTick >= score.notes.maxOf { it.endTick } || score.measures.last().let { it.startTick + it.lengthTicks } >= score.notes.maxOf { it.startTick })
        if (checkXml) assertMusicXml(score)
    }

    /** Parses the MusicXML and checks each measure fills exactly its length (voice 1 per staff fills; backups return). */
    fun assertMusicXml(score: Score) {
        val xml = score.musicXml
        assertNotNull("${score.id} has MusicXML", xml)
        val f = DocumentBuilderFactory.newInstance()
        f.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        val doc = f.newDocumentBuilder().parse(xml!!.byteInputStream())
        val measures = doc.getElementsByTagName("measure")
        assertEquals("${score.id} measure count", score.measures.size, measures.length)
        var notesSeen = 0
        for (i in 0 until measures.length) {
            val m = measures.item(i) as Element
            var pos = 0L
            var max = 0L
            val children = m.childNodes
            for (c in 0 until children.length) {
                val e = children.item(c) as? Element ?: continue
                when (e.tagName) {
                    "note" -> {
                        val isChord = e.getElementsByTagName("chord").length > 0
                        val dur = e.getElementsByTagName("duration").item(0).textContent.toLong()
                        if (!isChord) pos += dur
                        if (e.getElementsByTagName("pitch").length > 0 && e.getElementsByTagName("tie").let { t -> (0 until t.length).none { (t.item(it) as Element).getAttribute("type") == "stop" } }) notesSeen++
                    }
                    "backup" -> pos -= e.getElementsByTagName("duration").item(0).textContent.toLong()
                    "forward" -> pos += e.getElementsByTagName("duration").item(0).textContent.toLong()
                }
                assertTrue("${score.id} measure $i position never negative", pos >= 0)
                max = maxOf(max, pos)
            }
            val expected = score.measures[i].lengthTicks
            if (i < measures.length - 1) assertEquals("${score.id} measure $i length", expected, max)
            else assertTrue("${score.id} last measure at least full", max >= expected)
        }
        // Each struck note appears once (tied continuations are not new notes); tiedFromPrevious notes are continuations.
        assertEquals("${score.id} struck notes in XML", score.notes.count { !it.tiedFromPrevious }, notesSeen)
    }
}
