@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.keysagain.importer.scan

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.keysagain.importer.common.AdaptivePanes
import app.keysagain.importer.common.CameraPermissionCard
import app.keysagain.importer.common.CameraPreview
import app.keysagain.importer.common.MessageCard
import app.keysagain.importer.common.PrimaryButton
import app.keysagain.importer.common.ProgressPanel
import app.keysagain.importer.common.SecondaryButton
import app.keysagain.importer.common.capture
import app.keysagain.importer.common.rememberCameraPermission
import app.keysagain.importer.common.rememberKeyNavActions
import app.keysagain.importer.importing.DraftController
import app.keysagain.importer.importing.DraftState
import app.keysagain.importer.importing.FailedPanel
import app.keysagain.importer.importing.ImportService
import app.keysagain.importer.importing.ReviewPanel
import app.keysagain.importer.importing.SavedPanel
import app.keysagain.ui.AppNavigator
import app.keysagain.ui.AppScreen
import app.keysagain.ui.Routes
import app.keysagain.ui.Spacing
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.abs

data class PageUi(val key: Long, val page: ScannedPage, val preview: Bitmap)

@HiltViewModel
class ScanViewModel @Inject constructor(
    private val service: ImportService,
    private val backend: BackendConfig,
) : ViewModel() {
    val draft = DraftController(viewModelScope, service)
    val backendUrl: StateFlow<String?> = backend.baseUrl
    private val _pages = MutableStateFlow<List<PageUi>>(emptyList())
    val pages = _pages.asStateFlow()
    private val _selected = MutableStateFlow(0)
    val selected = _selected.asStateFlow()
    private val _busy = MutableStateFlow<String?>(null)
    val busy = _busy.asStateFlow()
    private var nextKey = 0L

    fun setBackendUrl(url: String) = backend.setBaseUrl(url)

    fun addPage(bitmap: Bitmap) = viewModelScope.launch {
        _busy.value = "Straightening the page…"
        try {
            val page = PageProcessor.analyse(bitmap)
            val preview = PageProcessor.preview(page)
            _pages.value = _pages.value + PageUi(nextKey++, page, preview)
            _selected.value = _pages.value.size - 1
        } catch (e: Exception) {
            draft.fail("Couldn't process that photo: ${e.message}")
        } finally { _busy.value = null }
    }

    fun addFromUri(context: android.content.Context, uri: Uri) = viewModelScope.launch {
        _busy.value = "Loading image…"
        val bitmap = try { PageProcessor.decode(context, uri) } catch (e: Exception) {
            _busy.value = null
            draft.fail("Couldn't open that image: ${e.message}")
            return@launch
        }
        addPage(bitmap)
    }

    fun select(i: Int) { _selected.value = i.coerceIn(0, (_pages.value.size - 1).coerceAtLeast(0)) }

    fun remove(i: Int) {
        _pages.value = _pages.value.filterIndexed { idx, _ -> idx != i }
        select(_selected.value.coerceAtMost(_pages.value.size - 1))
    }

    fun setCrop(i: Int, crop: CropRect) = update(i) { it.copy(page = it.page.copy(crop = crop)) }

    fun toggleStraighten(i: Int) = viewModelScope.launch {
        val p = _pages.value.getOrNull(i) ?: return@launch
        val on = !p.page.straighten
        val page = p.page.copy(straighten = on, crop = if (on) p.page.autoCrop else CropRect.FULL)
        val preview = PageProcessor.preview(page)
        update(i) { PageUi(it.key, page, preview) }
    }

    fun rotate(i: Int) = viewModelScope.launch {
        val p = _pages.value.getOrNull(i) ?: return@launch
        _busy.value = "Rotating…"
        try {
            val rotated = PageProcessor.rotate(p.page.original, 90.0, 4000)
            val page = PageProcessor.analyse(rotated)
            val preview = PageProcessor.preview(page)
            update(i) { PageUi(it.key, page, preview) }
        } finally { _busy.value = null }
    }

    private fun update(i: Int, f: (PageUi) -> PageUi) {
        _pages.value = _pages.value.mapIndexed { idx, p -> if (idx == i) f(p) else p }
    }

    fun recognise() {
        val pages = _pages.value.map { it.page }
        if (pages.isEmpty()) { draft.reset(); return }
        draft.run("Preparing pages") { progress ->
            val omrPages = pages.mapIndexed { i, p ->
                progress("Preparing pages", i.toFloat() / pages.size * 0.2f)
                OmrPage(PageProcessor.render(p), "image/jpeg", "page-${i + 1}.jpg")
            }
            progress("Recognising the music (this can take a minute)", 0.25f)
            service.recognise(omrPages, "Scanned music")
        }
    }

    fun startOver() { draft.reset(); _pages.value = emptyList(); _selected.value = 0 }
}

@Composable
fun ScanScreen(nav: AppNavigator, vm: ScanViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val permission = rememberCameraPermission()
    val state by vm.draft.state.collectAsStateWithLifecycle()
    val pages by vm.pages.collectAsStateWithLifecycle()
    val selectedPage by vm.selected.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val backendUrl by vm.backendUrl.collectAsStateWithLifecycle()
    var cameraError by remember { mutableStateOf<String?>(null) }
    var showCamera by rememberSaveable { mutableStateOf(true) }
    val imageCapture = remember { ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build() }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let { vm.addFromUri(context, it) } }
    val takePhoto: () -> Unit = {
        scope.launch {
            try { vm.addPage(imageCapture.capture(context)); showCamera = false } catch (e: Exception) { cameraError = "Capture failed: ${e.message}" }
        }
    }
    val gallery: () -> Unit = { pickImage.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }

    val actions: List<() -> Unit> = when (val s = state) {
        DraftState.Idle -> when {
            !permission.granted && showCamera -> listOf(permission.request, gallery)
            showCamera -> listOf(takePhoto, gallery) + (if (pages.isNotEmpty()) listOf({ showCamera = false }) else emptyList())
            else -> listOf(vm::recognise, { showCamera = true }, { vm.rotate(selectedPage) }, { vm.toggleStraighten(selectedPage) })
        }
        is DraftState.Working -> listOf(vm.draft::cancel)
        is DraftState.Review -> listOf({ vm.draft.save() }, vm.draft::reset)
        is DraftState.Saving -> emptyList()
        is DraftState.Saved -> listOf({ nav.go(Routes.studio(pieceId = s.piece.id)) }, { nav.go(Routes.simplify(s.piece.id)) }, vm::startOver)
        is DraftState.Failed -> listOfNotNull(vm::recognise, if (s.offerMusicXml) ({ nav.go(Routes.IMPORT) }) else null)
    }
    val sel = rememberKeyNavActions(actions.size, onConfirm = { actions[it]() })

    AppScreen("Scan sheet music", onBack = nav::back) { pad ->
        AdaptivePanes(
            modifier = Modifier.padding(pad),
            primaryWeight = 0.55f,
            compactShowsSecondaryOnly = state !is DraftState.Idle,
            primary = {
                if (backendUrl == null) BackendMissingCard(onSave = vm::setBackendUrl, onConnections = { nav.go(Routes.CONNECTIONS) }, onImport = { nav.go(Routes.IMPORT) })
                when {
                    showCamera && !permission.granted -> {
                        CameraPermissionCard("Point the back camera at a printed page to turn it into notation. Photos stay on your phone until you send them for recognition.", permission, sel == 0)
                        SecondaryButton("Pick a photo instead", sel == 1, gallery)
                    }
                    showCamera -> {
                        Box(Modifier.fillMaxWidth().aspectRatio(3f / 4f)) {
                            CameraPreview(CameraSelector.LENS_FACING_BACK, listOf(imageCapture), Modifier.fillMaxSize(), onError = { cameraError = it })
                            PageGuide(Modifier.fillMaxSize())
                        }
                        cameraError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        Text("Lay the page flat in good light and fill the frame. Add one photo per page.", style = MaterialTheme.typography.bodySmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                            PrimaryButton("Take photo", sel == 0 && state is DraftState.Idle, takePhoto, enabled = busy == null)
                            SecondaryButton("From gallery", sel == 1 && state is DraftState.Idle, gallery)
                            if (pages.isNotEmpty()) SecondaryButton("Review ${pages.size}", sel == 2 && state is DraftState.Idle, { showCamera = false })
                        }
                    }
                    else -> PageEditor(pages, selectedPage, vm, sel.takeIf { state is DraftState.Idle } ?: -1, onAddPage = { showCamera = true })
                }
                busy?.let { ProgressPanel(it, null) }
            },
            secondary = {
                when (val s = state) {
                    DraftState.Idle -> MessageCard(
                        "How scanning works",
                        "Pages are straightened and cropped on your phone, then sent to your Keys Again server, which reads " +
                            "the notes. Clean printed music works best; handwriting won't.",
                    )
                    is DraftState.Working -> ProgressPanel(s.stage, s.progress, onCancel = vm.draft::cancel)
                    is DraftState.Review -> ReviewPanel(s.draft, vm.draft, sel, onSave = { vm.draft.save() }, onDiscard = vm.draft::reset)
                    is DraftState.Saving -> ReviewPanel(s.draft, vm.draft, -1, {}, {}, saving = true)
                    is DraftState.Saved -> SavedPanel(s.piece, sel, { nav.go(Routes.studio(pieceId = s.piece.id)) }, { nav.go(Routes.simplify(s.piece.id)) }, vm::startOver)
                    is DraftState.Failed -> FailedPanel(s.message, s.offerMusicXml, sel, onRetry = vm::recognise, onMusicXml = { nav.go(Routes.IMPORT) })
                }
            },
        )
    }
}

@Composable
private fun BackendMissingCard(onSave: (String) -> Unit, onConnections: () -> Unit, onImport: () -> Unit) {
    var url by rememberSaveable { mutableStateOf("") }
    MessageCard(
        "Scanning needs your Keys Again server",
        "Pages are read into notes on your Keys Again server, and this phone isn't paired with one yet. " +
            "Pair it in Connections or enter its address here. You can also import a MusicXML file instead.",
    ) {
        OutlinedTextField(url, { url = it.trim() }, label = { Text("Server address (https://…)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            PrimaryButton("Save", false, { onSave(url) }, enabled = url.startsWith("http://") || url.startsWith("https://"))
            SecondaryButton("Connections", false, onConnections)
            SecondaryButton("Import MusicXML", false, onImport)
        }
    }
}

/** Corner marks that help frame the page. */
@Composable
private fun PageGuide(modifier: Modifier) {
    val color = MaterialTheme.colorScheme.secondary
    Canvas(modifier) {
        val inset = size.minDimension * 0.06f
        val len = size.minDimension * 0.12f
        val stroke = Stroke(width = 4.dp.toPx())
        val l = inset; val t = inset; val r = size.width - inset; val b = size.height - inset
        fun corner(x: Float, y: Float, dx: Float, dy: Float) {
            drawLine(color, Offset(x, y), Offset(x + dx * len, y), stroke.width)
            drawLine(color, Offset(x, y), Offset(x, y + dy * len), stroke.width)
        }
        corner(l, t, 1f, 1f); corner(r, t, -1f, 1f); corner(l, b, 1f, -1f); corner(r, b, -1f, -1f)
    }
}

/** Keyboard indices: 0 Recognise, 1 Add page, 2 Rotate, 3 Straighten. */
@Composable
private fun ColumnScope.PageEditor(pages: List<PageUi>, selected: Int, vm: ScanViewModel, sel: Int, onAddPage: () -> Unit) {
    val page = pages.getOrNull(selected)
    if (page == null) {
        Text("No pages yet.")
        PrimaryButton("Add a page", sel == 1, onAddPage)
        return
    }
    Text("Page ${selected + 1} of ${pages.size}" + if (page.page.straighten && abs(page.page.skewDegrees) > 0.05) " · straightened by %.1f°".format(page.page.skewDegrees) else "",
        style = MaterialTheme.typography.titleMedium)
    CropEditor(page.preview, page.page.crop, onCrop = { vm.setCrop(selected, it) }, modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp))
    Text("Drag the corners to crop to the music.", style = MaterialTheme.typography.bodySmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        FilterChip(selected = page.page.straighten, onClick = { vm.toggleStraighten(selected) }, label = { Text("Straighten") }, modifier = Modifier.then(if (sel == 3) Modifier.border(2.dp, MaterialTheme.colorScheme.secondary) else Modifier))
        SecondaryButton("Rotate 90°", sel == 2, { vm.rotate(selected) })
        SecondaryButton("Remove", false, { vm.remove(selected) })
    }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        itemsIndexed(pages, key = { _, p -> p.key }) { i, p ->
            Image(
                p.preview.asImageBitmap(), contentDescription = "Page ${i + 1}",
                modifier = Modifier.size(64.dp, 88.dp).clickable { vm.select(i) }
                    .then(if (i == selected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary) else Modifier),
                contentScale = ContentScale.Crop,
            )
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        PrimaryButton("Recognise ${pages.size} page${if (pages.size == 1) "" else "s"}", sel == 0, vm::recognise)
        SecondaryButton("Add page", sel == 1, onAddPage)
    }
}

/** Shows [bitmap] with a draggable crop rectangle (normalised coordinates). */
@Composable
private fun CropEditor(bitmap: Bitmap, crop: CropRect, onCrop: (CropRect) -> Unit, modifier: Modifier) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val current = rememberUpdatedState(crop)
    val accent = MaterialTheme.colorScheme.secondary
    Box(modifier.aspectRatio(bitmap.width.toFloat() / bitmap.height)) {
        Image(image, contentDescription = "Scanned page", modifier = Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        Canvas(
            Modifier.fillMaxSize().pointerInput(bitmap) {
                var corner = -1
                detectDragGestures(
                    onDragStart = { p ->
                        val c = current.value
                        val pts = listOf(Offset(c.left, c.top), Offset(c.right, c.top), Offset(c.left, c.bottom), Offset(c.right, c.bottom))
                            .map { Offset(it.x * size.width, it.y * size.height) }
                        corner = pts.indices.minBy { (pts[it] - p).getDistance() }
                    },
                    onDrag = { change, drag ->
                        change.consume()
                        val c = current.value
                        val dx = drag.x / size.width; val dy = drag.y / size.height
                        val min = 0.08f
                        val next = when (corner) {
                            0 -> c.copy(left = (c.left + dx).coerceIn(0f, c.right - min), top = (c.top + dy).coerceIn(0f, c.bottom - min))
                            1 -> c.copy(right = (c.right + dx).coerceIn(c.left + min, 1f), top = (c.top + dy).coerceIn(0f, c.bottom - min))
                            2 -> c.copy(left = (c.left + dx).coerceIn(0f, c.right - min), bottom = (c.bottom + dy).coerceIn(c.top + min, 1f))
                            else -> c.copy(right = (c.right + dx).coerceIn(c.left + min, 1f), bottom = (c.bottom + dy).coerceIn(c.top + min, 1f))
                        }
                        onCrop(next)
                    },
                )
            },
        ) {
            val c = crop
            val l = c.left * size.width; val t = c.top * size.height; val r = c.right * size.width; val b = c.bottom * size.height
            val shade = Color.Black.copy(alpha = 0.45f)
            drawRect(shade, Offset.Zero, Size(size.width, t))
            drawRect(shade, Offset(0f, b), Size(size.width, size.height - b))
            drawRect(shade, Offset(0f, t), Size(l, b - t))
            drawRect(shade, Offset(r, t), Size(size.width - r, b - t))
            drawRect(accent, Offset(l, t), Size(r - l, b - t), style = Stroke(2.dp.toPx()))
            val h = 10.dp.toPx()
            drawCircle(accent, h, Offset(l, t)); drawCircle(accent, h, Offset(r, t))
            drawCircle(accent, h, Offset(l, b)); drawCircle(accent, h, Offset(r, b))
        }
    }
}
