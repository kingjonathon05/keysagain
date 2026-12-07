package app.keysagain.importer.findnotes

import app.keysagain.testing.TestScores
import org.junit.Assert.assertEquals
import org.junit.Test

class PreviewLogicTest {
    @Test fun `preview length is the last note end capped at 30 s`() {
        // 8 quarters at 100 bpm = 4.8 s.
        assertEquals(4_800L, PreviewLogic.lengthMs(TestScores.cMajorScale))
        val long = TestScores.fromPitches("long", List(200) { 60 + it % 12 })
        assertEquals(PreviewPlayer.PREVIEW_MS, PreviewLogic.lengthMs(long))
        assertEquals(1L, PreviewLogic.lengthMs(TestScores.fromPitches("empty", emptyList())))
    }

    @Test fun `progress and clock text`() {
        assertEquals(0.5f, PreviewLogic.progress(2_400, 4_800), 1e-6f)
        assertEquals(1f, PreviewLogic.progress(9_000, 4_800), 1e-6f)
        assertEquals(0f, PreviewLogic.progress(100, 0), 1e-6f)
        assertEquals("0:04", PreviewLogic.clock(4_800))
        assertEquals("1:05", PreviewLogic.clock(65_000))
    }

    @Test fun `studio listen mode string matches the learn feature`() {
        assertEquals("studio?pieceId=p1&mode=listen", app.keysagain.ui.Routes.studio(pieceId = "p1", mode = STUDIO_MODE_LISTEN))
    }
}
