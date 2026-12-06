package app.keysagain.coach

import app.keysagain.coach.plan.PlanJsonParser
import app.keysagain.coach.plan.PlanParseResult
import app.keysagain.coach.plan.PlanRefs
import app.keysagain.coach.plan.PlanValidation
import app.keysagain.model.CoachSource
import app.keysagain.model.PlanBlockKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PlanJsonParserTest {
    private val v = PlanValidation(epochDay = 20_000, targetMinutes = 15, knownRefs = setOf("ode", "rev-1", "lesson-3"), generators = null)

    private val clean = """{"note":"Left hand timing today.","blocks":[
        {"kind":"WARM_UP","minutes":2,"title":"Five-finger in G","ref":null,"exercise":{"generator":"fivefinger","params":{"key":"G","hands":"both"}}},
        {"kind":"TECHNIQUE","minutes":3,"title":"G major scale LH alone","ref":null},
        {"kind":"READING","minutes":3,"title":"Sight-read 8 bars","ref":null},
        {"kind":"PIECE","minutes":5,"title":"Ode to Joy bars 9–12","ref":"ode"},
        {"kind":"REVIEW","minutes":2,"title":"Minuet","ref":"rev-1"}]}"""

    private fun ok(raw: String, validation: PlanValidation = v): PlanParseResult.Ok =
        when (val r = PlanJsonParser.parse(raw, validation)) {
            is PlanParseResult.Ok -> r
            is PlanParseResult.Invalid -> { fail("expected Ok, got Invalid: ${r.reason}"); throw AssertionError() }
        }

    @Test
    fun `parses a clean plan`() {
        val r = ok(clean)
        val p = r.plan
        assertEquals(20_000L, p.epochDay)
        assertEquals(CoachSource.IN_APP, p.source)
        assertEquals(listOf(PlanBlockKind.WARM_UP, PlanBlockKind.TECHNIQUE, PlanBlockKind.READING, PlanBlockKind.PIECE, PlanBlockKind.REVIEW), p.blocks.map { it.kind })
        assertEquals(15, p.blocks.sumOf { it.minutes })
        assertEquals("ode", p.blocks[3].ref)
        assertEquals("rev-1", p.blocks[4].ref)
        assertEquals("Left hand timing today.", p.note)
        val spec = PlanRefs.exerciseOrNull(p.blocks[0].ref)!!
        assertEquals("fivefinger", spec.generator)
        assertEquals("G", spec.params["key"])
        assertTrue(r.repairs.isEmpty())
    }

    @Test
    fun `extracts JSON from prose and code fences`() {
        val r = ok("Here's tomorrow's plan:\n```json\n$clean\n```\nEnjoy!")
        assertEquals(5, r.plan.blocks.size)
    }

    @Test
    fun `repairs trailing commas and keeps apostrophes`() {
        val raw = """{"note":"Today’s focus: don’t rush,","blocks":[{"kind":"PIECE","minutes":10,"title":"Ode",},{"kind":"REVIEW","minutes":5,"title":"Minuet",},],}"""
        val p = ok(raw).plan
        assertEquals(2, p.blocks.size)
        assertEquals("Today’s focus: don’t rush,", p.note)
    }

    @Test
    fun `repairs a truncated reply and rescales minutes`() {
        val raw = """{"note":"x","blocks":[{"kind":"WARM_UP","minutes":2,"title":"Scales"},{"kind":"PIECE","minutes":5,"title":"Ode to Joy, bars 9"""
        val r = ok(raw)
        assertEquals(2, r.plan.blocks.size)
        assertEquals("Ode to Joy, bars 9", r.plan.blocks[1].title)
        assertEquals(15, r.plan.blocks.sumOf { it.minutes })
        assertTrue(r.repairs.any { it.startsWith("minutes rescaled") })
    }

    @Test
    fun `repairs a reply truncated after a key`() {
        val raw = """{"blocks":[{"kind":"PIECE","minutes":15,"title":"Ode"},{"kind":"REVIEW","minu"""
        val r = ok(raw)
        assertEquals(PlanBlockKind.PIECE, r.plan.blocks[0].kind)
    }

    @Test
    fun `maps loose kinds and minutes`() {
        val raw = """{"blocks":[{"kind":"warm-up","minutes":"2 min","title":"a"},{"kind":"Sight Reading","minutes":3.0,"title":"b"},{"type":"scales","duration":"3","title":"c"},{"kind":"repertoire","minutes":5,"title":"d"},{"kind":"revision","minutes":2,"title":"e"}]}"""
        val p = ok(raw).plan
        assertEquals(listOf(PlanBlockKind.WARM_UP, PlanBlockKind.READING, PlanBlockKind.TECHNIQUE, PlanBlockKind.PIECE, PlanBlockKind.REVIEW), p.blocks.map { it.kind })
        assertEquals(listOf(2, 3, 3, 5, 2), p.blocks.map { it.minutes })
    }

    @Test
    fun `drops unknown refs and unavailable generators`() {
        val raw = """{"blocks":[{"kind":"PIECE","minutes":10,"title":"Made up","ref":"no-such-piece"},{"kind":"TECHNIQUE","minutes":5,"title":"x","exercise":{"generator":"teleport","params":{}}}]}"""
        val r = ok(raw)
        assertNull(r.plan.blocks[0].ref)
        assertNull(r.plan.blocks[1].ref)
        assertTrue(r.repairs.any { it.contains("unknown ref") })
        assertTrue(r.repairs.any { it.contains("teleport") })
    }

    @Test
    fun `respects the generator set when one is bound`() {
        val raw = """{"blocks":[{"kind":"TECHNIQUE","minutes":15,"title":"x","exercise":{"generator":"scale","params":{"key":"D"}}}]}"""
        assertNull(ok(raw, v.copy(generators = setOf("sightread"))).plan.blocks[0].ref)
        assertEquals("scale", PlanRefs.exerciseOrNull(ok(raw, v.copy(generators = setOf("scale"))).plan.blocks[0].ref)!!.generator)
    }

    @Test
    fun `accepts a bare array of blocks`() {
        val p = ok("""[{"kind":"PIECE","minutes":15,"title":"Ode"}]""").plan
        assertEquals(1, p.blocks.size)
    }

    @Test
    fun `rejects replies with no usable plan`() {
        assertTrue(PlanJsonParser.parse("Sorry, I can't help with that.", v) is PlanParseResult.Invalid)
        assertTrue(PlanJsonParser.parse("""{"blocks":[]}""", v) is PlanParseResult.Invalid)
        assertTrue(PlanJsonParser.parse("""{"plan":"practise"}""", v) is PlanParseResult.Invalid)
        val r = PlanJsonParser.parse("""{"blocks":[{"kind":"DANCE","minutes":5},{"kind":"SING","minutes":5},{"kind":"PIECE","minutes":5}]}""", v)
        assertTrue(r is PlanParseResult.Invalid && r.reason.contains("unknown"))
    }

    @Test
    fun `repair closes open structures`() {
        assertEquals("""{"a":[1,2]}""", PlanJsonParser.repair("""{"a":[1,2,"""))
        assertEquals("""{"a":"b"}""", PlanJsonParser.repair("""{"a":"b"""))
        assertEquals("""{"a":1}""", PlanJsonParser.repair("""{"a":1,"b":"""))
    }
}
