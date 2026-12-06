package app.keysagain.backend

import app.keysagain.model.FindNotesSettings
import app.keysagain.model.NotesSource
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotesDefaultsTest {
    @Test fun bitMidiIsOffByDefaultOnThePhone() {
        val s = FindNotesSettings()
        assertFalse(NotesSource.BITMIDI in s.enabledSources)
        assertTrue(NotesSource.MUTOPIA in s.enabledSources)
    }
}
