package app.keysagain.notation

import android.content.Context
import app.keysagain.notation.render.AnnotationStore

/**
 * Stylus annotations drawn on [SheetMusicView] are saved per score id in the app's private files.
 * Addition to the notation API (not part of the frozen contract): lets screens offer "clear ink".
 * Call from a background dispatcher; both functions touch the file system.
 */
object SheetAnnotations {
    fun hasAnnotations(context: Context, scoreId: String): Boolean = AnnotationStore(context).fileFor(scoreId).isFile

    /** Deletes the saved ink for [scoreId]. A [SheetMusicView] already showing it keeps its strokes until recomposed with another score. */
    fun clear(context: Context, scoreId: String) = AnnotationStore(context).clear(scoreId)
}
