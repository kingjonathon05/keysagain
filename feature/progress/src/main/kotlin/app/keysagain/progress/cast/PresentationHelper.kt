package app.keysagain.progress.cast

import android.app.Presentation
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import app.keysagain.notation.FallingNotesView
import app.keysagain.notation.NoteDisplayState
import app.keysagain.ui.KeysAgainTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** An external display that can show a [Presentation] (HDMI, DeX monitor, Miracast/Chromecast screen mirroring). */
data class PresentationDisplay(val displayId: Int, val name: String, val widthPx: Int, val heightPx: Int)

/**
 * Shows Compose content on a secondary display (a TV or monitor) while the phone keeps its own UI.
 *
 * Typical use from the practice studio (workstream 5 / integration):
 * ```
 * val cast = rememberPresentationHelper()                 // registers/unregisters with the lifecycle
 * val displays by cast.displays.collectAsState()
 * if (displays.isNotEmpty()) IconButton(onClick = {
 *     cast.show { FallingNotesPresentation(displayState, positionTick = { run.position.value }, lowest, highest) }
 * }) { Icon(Icons.Default.Cast, "Show on TV") }
 * ```
 * - [displays] lists presentation-capable displays (`DisplayManager.DISPLAY_CATEGORY_PRESENTATION`) and updates
 *   live as screens are connected/removed.
 * - [show] puts content on the given (or first) display, replacing anything already shown. The content runs in its
 *   own composition but can read the same state objects as the phone UI (StateFlows, `positionTick` lambdas), so the
 *   TV mirrors the run without extra plumbing. Returns false when no display is available.
 * - [dismiss] removes it; it is also dismissed automatically when the display goes away or [stop] is called.
 * - Must be used from a [ComponentActivity] on the main thread.
 *
 * On Samsung DeX the app itself runs on the monitor (resizable window), so a presentation isn't needed there;
 * this helper is for "phone at the keyboard, big falling notes on the TV".
 */
class PresentationHelper(private val activity: ComponentActivity) : DisplayManager.DisplayListener {
    private val displayManager = activity.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val handler = Handler(Looper.getMainLooper())
    private val _displays = MutableStateFlow<List<PresentationDisplay>>(emptyList())
    val displays: StateFlow<List<PresentationDisplay>> = _displays.asStateFlow()
    private val _showingOn = MutableStateFlow<Int?>(null)
    /** Display id currently showing content, or null. */
    val showingOn: StateFlow<Int?> = _showingOn.asStateFlow()

    private var presentation: ComposePresentation? = null
    private var started = false

    fun start() {
        if (started) return
        started = true
        displayManager.registerDisplayListener(this, handler)
        refresh()
    }

    fun stop() {
        if (!started) return
        started = false
        displayManager.unregisterDisplayListener(this)
        dismiss()
    }

    fun show(displayId: Int? = null, content: @Composable () -> Unit): Boolean {
        val target = presentationDisplays().let { list -> if (displayId == null) list.firstOrNull() else list.firstOrNull { it.displayId == displayId } }
            ?: return false
        dismiss()
        val p = ComposePresentation(activity, target, content)
        return try {
            p.show()
            presentation = p
            _showingOn.value = target.displayId
            p.setOnDismissListener { if (presentation === p) { presentation = null; _showingOn.value = null } }
            true
        } catch (e: WindowManager.InvalidDisplayException) {
            false
        }
    }

    fun dismiss() {
        presentation?.let { it.setOnDismissListener(null); it.dismiss() }
        presentation = null
        _showingOn.value = null
    }

    override fun onDisplayAdded(displayId: Int) = refresh()
    override fun onDisplayChanged(displayId: Int) = refresh()
    override fun onDisplayRemoved(displayId: Int) {
        if (_showingOn.value == displayId) dismiss()
        refresh()
    }

    private fun presentationDisplays(): List<Display> =
        displayManager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).filter { it.displayId != Display.DEFAULT_DISPLAY && it.isValid }

    @Suppress("DEPRECATION")
    private fun refresh() {
        _displays.value = presentationDisplays().map { d ->
            val size = android.graphics.Point().also { d.getRealSize(it) }
            PresentationDisplay(d.displayId, d.name ?: "External display", size.x, size.y)
        }
    }

    private class ComposePresentation(
        private val owner: ComponentActivity,
        display: Display,
        private val content: @Composable () -> Unit,
    ) : Presentation(owner, display) {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            val view = ComposeView(context).apply {
                setViewTreeLifecycleOwner(owner)
                setViewTreeSavedStateRegistryOwner(owner)
                setViewTreeViewModelStoreOwner(owner)
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                setContent { KeysAgainTheme(dark = true) { content() } }
            }
            // Dialog windows have no tree owners of their own; Compose looks them up from the decor view.
            window?.decorView?.let {
                it.setViewTreeLifecycleOwner(owner)
                it.setViewTreeSavedStateRegistryOwner(owner)
                it.setViewTreeViewModelStoreOwner(owner)
            }
            setContentView(view)
        }
    }
}

/** Remembers a [PresentationHelper] for the hosting activity, started while in composition. Null outside a ComponentActivity. */
@Composable
fun rememberPresentationHelper(): PresentationHelper? {
    val activity = LocalContext.current.findComponentActivity() ?: return null
    val helper = remember(activity) { PresentationHelper(activity) }
    DisposableEffect(helper) {
        helper.start()
        onDispose { helper.stop() }
    }
    return helper
}

/** Full-screen falling notes for a TV: dark background, the whole keyboard range of the active profile. */
@Composable
fun FallingNotesPresentation(state: NoteDisplayState, positionTick: () -> Long, lowestNote: Int, highestNote: Int, lookaheadMs: Double = 4000.0) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        FallingNotesView(state, positionTick, lowestNote, highestNote, Modifier.fillMaxSize(), lookaheadMs)
    }
}

internal tailrec fun Context.findComponentActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is android.content.ContextWrapper -> baseContext.findComponentActivity()
    else -> null
}
