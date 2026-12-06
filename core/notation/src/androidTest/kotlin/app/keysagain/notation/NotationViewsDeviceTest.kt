package app.keysagain.notation

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.activity.ComponentActivity
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.keysagain.model.HandsSetting
import app.keysagain.model.Verdict
import app.keysagain.ui.KeysAgainTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Renders the real Canvas paths on a device and saves screenshots for inspection. */
class NotationViewsDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val xml = InstrumentationRegistry.getInstrumentation().context.assets.open("grand_staff_chords.musicxml").use { it.readBytes().decodeToString() }

    private fun save(name: String): Bitmap {
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null)!!
        val f = File(dir, "$name.png")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("cp ${f.absolutePath} /data/local/tmp/notation-$name.png").close()
        return bmp
    }

    /** The views poll positionTick every frame (by contract), so drive the clock by hand. */
    private fun pump() {
        repeat(40) { rule.mainClock.advanceTimeByFrame(); Thread.sleep(25) }
    }

    private fun inkPixels(b: Bitmap): Int {
        var n = 0
        val bg = b.getPixel(1, 1)
        for (y in 0 until b.height step 3) for (x in 0 until b.width step 3) if (b.getPixel(x, y) != bg) n++
        return n
    }

    @Test
    fun sheetMusicRendersWithCursorAndVerdicts() {
        val score = ScoreImport.fromMusicXml(xml, "dev")
        val state = NoteDisplayState(
            score, results = mapOf(0 to emptySet(), 1 to setOf(Verdict.WRONG_NOTE)), nextExpected = setOf(4),
            heatmap = mapOf(0 to 0.7f), loopStartTick = 1920, loopEndTick = 3840,
        )
        rule.mainClock.autoAdvance = false
        rule.setContent { KeysAgainTheme(dark = false) { Box(Modifier.size(700.dp, 300.dp)) { SheetMusicView(state, { 600L }, linesVisible = 1) } } }
        pump()
        val b = save("sheet")
        assertTrue("sheet looks empty", inkPixels(b) > 500)
    }

    @Test
    fun fallingNotesRender() {
        val score = ScoreImport.fromMusicXml(xml, "dev")
        val state = NoteDisplayState(score, hands = HandsSetting.RIGHT, results = mapOf(0 to setOf(Verdict.LATE)), nextExpected = setOf(4), heldNotes = setOf(60))
        rule.mainClock.autoAdvance = false
        rule.setContent { KeysAgainTheme(dark = true) { Box(Modifier.size(360.dp, 640.dp)) { FallingNotesView(state, { 240L }, 36, 96) } } }
        pump()
        val b = save("falling")
        assertTrue(inkPixels(b) > 500)
    }

    @Test
    fun keyboardTouchPlaysNotes() {
        val downs = ArrayList<Int>()
        val ups = ArrayList<Int>()
        rule.setContent {
            KeysAgainTheme { Box(Modifier.size(420.dp, 120.dp)) { PianoKeyboardView(60, 71, labels = true, onKeyDown = { downs += it }, onKeyUp = { ups += it }) } }
        }
        rule.waitForIdle()
        val bounds = rule.onNodeWithContentDescription("Piano keyboard").fetchSemanticsNode().boundsInRoot
        val w = bounds.width / 7f
        val y = bounds.top + bounds.height * 0.9f
        // Dispatch straight to the ComposeView so nothing else can intercept the gesture.
        val start = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float, t: Long) {
            rule.runOnUiThread {
                val root = rule.activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
                val e = MotionEvent.obtain(start, start + t, action, bounds.left + x, y, 0)
                root.dispatchTouchEvent(e)
                e.recycle()
            }
            rule.waitForIdle()
        }
        send(MotionEvent.ACTION_DOWN, w * 0.5f, 0)   // C4
        send(MotionEvent.ACTION_MOVE, w * 1.5f, 50)  // slide to D4
        send(MotionEvent.ACTION_UP, w * 1.5f, 100)
        save("keyboard")
        assertEquals("bounds=$bounds", listOf(60, 62), downs)
        assertEquals(listOf(60, 62), ups)
    }
}
