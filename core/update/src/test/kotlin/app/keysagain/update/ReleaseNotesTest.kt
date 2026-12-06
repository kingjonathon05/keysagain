package app.keysagain.update

import app.keysagain.update.ReleaseNotes.Block
import app.keysagain.update.ReleaseNotes.Span
import org.junit.Assert.assertEquals
import org.junit.Test

class ReleaseNotesTest {
    @Test fun `parses headings bullets and paragraphs`() {
        val md = """
            ## What's changed
            - **Practice**: wait mode fixed
              - nested detail
            * Uses `Oboe` now
            1. numbered

            Full changelog: [v1.2.0...v1.3.0](https://github.com/x/y/compare/v1.2.0...v1.3.0)
            continues here
            <!-- keysagain:versionCode=1 -->
        """.trimIndent()
        val blocks = ReleaseNotes.parse(md)
        assertEquals(
            listOf(
                Block.Heading(2, listOf(Span("What's changed"))),
                Block.Bullet(0, listOf(Span("Practice", bold = true), Span(": wait mode fixed"))),
                Block.Bullet(1, listOf(Span("nested detail"))),
                Block.Bullet(0, listOf(Span("Uses "), Span("Oboe", code = true), Span(" now"))),
                Block.Bullet(0, listOf(Span("numbered"))),
                Block.Paragraph(listOf(Span("Full changelog: v1.2.0...v1.3.0 continues here"))),
            ),
            blocks,
        )
    }

    @Test fun `unclosed markers stay literal`() {
        assertEquals(listOf(Span("a ** b ` c")), ReleaseNotes.spans("a ** b ` c"))
    }

    @Test fun `plain text truncates`() {
        assertEquals("• one\n• two", ReleaseNotes.plainText("- one\n- two"))
        assertEquals("• on…", ReleaseNotes.plainText("- one\n- two", maxChars = 5))
    }
}
