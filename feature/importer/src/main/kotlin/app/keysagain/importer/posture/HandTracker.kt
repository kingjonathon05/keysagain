package app.keysagain.importer.posture

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.ImageProcessingOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Latest hand landmarks, double-buffered so the UI can draw while the tracker writes.
 * Image landmarks are normalised 0..1 in the upright camera frame (not mirrored).
 */
class HandFrame {
    val image = FloatArray(MAX_HANDS * HandLandmark.COUNT * 3)
    val world = FloatArray(MAX_HANDS * HandLandmark.COUNT * 3)
    /** True = player's left hand (corrected for the un-mirrored front camera). */
    val isLeft = BooleanArray(MAX_HANDS)
    val issues = IntArray(MAX_HANDS)
    var hands = 0
    var timestampMs = 0L
    /** Size of the upright (rotated) camera image the landmarks are normalised to. */
    var imageWidth = 1
    var imageHeight = 1

    companion object { const val MAX_HANDS = 2 }
}

/** Smoothed per-hand state for the UI. */
data class PostureState(
    val handsVisible: Int = 0,
    val leftIssues: List<PostureIssue> = emptyList(),
    val rightIssues: List<PostureIssue> = emptyList(),
    val fps: Int = 0,
)

/**
 * MediaPipe Hand Landmarker in live-stream mode fed by a CameraX [ImageAnalysis] analyzer.
 *
 * The model `hand_landmarker.task` is read from `assets/mediapipe/` or `filesDir/models/mediapipe/`
 * (see `feature/importer/scripts/fetch_hand_model.sh`). Per frame this copies pixels into one reused bitmap and
 * landmarks into preallocated arrays; MediaPipe's own result objects are the only per-frame allocations.
 */
class HandTracker(private val context: Context, private val onUpdate: (PostureState) -> Unit) : ImageAnalysis.Analyzer {
    private val frames = arrayOf(HandFrame(), HandFrame())
    private val front = AtomicInteger(0)
    /** Incremented after each new frame is published; the overlay reads it to know when to redraw. */
    val version = AtomicInteger(0)
    val latest: HandFrame get() = frames[front.get()]

    private val analyzer = PostureAnalyzer()
    private val reading = PostureReading()
    private val smoothers = arrayOf(PostureSmoother(), PostureSmoother()) // [0] = left, [1] = right
    private var lastState = PostureState()
    private var bitmap: Bitmap? = null
    private var cropped: Bitmap? = null
    private var cropCanvas: android.graphics.Canvas? = null
    @Volatile private var uprightW = 1
    @Volatile private var uprightH = 1
    private var landmarker: HandLandmarker? = null
    private var fpsWindowStart = 0L
    private var fpsCount = 0
    private var fps = 0
    @Volatile private var busy = false

    /** Path of the model if installed, else null. */
    fun modelAvailable(): Boolean = modelOptions() != null

    private fun modelOptions(): BaseOptions.Builder? {
        val file = File(context.filesDir, "models/mediapipe/$MODEL_FILE")
        if (file.isFile && file.length() > 0) {
            val bytes = file.readBytes()
            val buf = java.nio.ByteBuffer.allocateDirect(bytes.size).put(bytes).also { it.rewind() }
            return BaseOptions.builder().setModelAssetBuffer(buf)
        }
        return try {
            context.assets.open("mediapipe/$MODEL_FILE").close()
            BaseOptions.builder().setModelAssetPath("mediapipe/$MODEL_FILE")
        } catch (_: Exception) { null }
    }

    /** Creates the landmarker; returns an error message instead of throwing. */
    fun start(): String? {
        if (landmarker != null) return null
        val base = modelOptions() ?: return "Hand model not installed"
        return try {
            landmarker = create(base.setDelegate(Delegate.GPU).build())
            null
        } catch (gpu: Exception) {
            Log.w(TAG, "GPU delegate unavailable, using CPU", gpu)
            try { landmarker = create((modelOptions() ?: return "Hand model not installed").setDelegate(Delegate.CPU).build()); null }
            catch (e: Exception) { Log.e(TAG, "Hand landmarker failed", e); "Hand tracking couldn't start: ${e.message}" }
        }
    }

    private fun create(base: BaseOptions): HandLandmarker = HandLandmarker.createFromOptions(
        context,
        HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(base)
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setNumHands(HandFrame.MAX_HANDS)
            .setMinHandDetectionConfidence(0.5f)
            .setMinHandPresenceConfidence(0.5f)
            .setMinTrackingConfidence(0.5f)
            .setResultListener { result, _ -> onResult(result) }
            .setErrorListener { e -> Log.e(TAG, "Hand landmarker error", e); busy = false }
            .build(),
    )

    fun stop() {
        landmarker?.close()
        landmarker = null
        smoothers.forEach { it.reset() }
    }

    override fun analyze(image: ImageProxy) {
        val lm = landmarker
        if (lm == null || busy) { image.close(); return }
        try {
            val plane = image.planes[0]
            val rowPixels = plane.rowStride / plane.pixelStride
            val bmp = bitmap?.takeIf { it.width == rowPixels && it.height == image.height }
                ?: Bitmap.createBitmap(rowPixels, image.height, Bitmap.Config.ARGB_8888).also { bitmap = it }
            plane.buffer.rewind()
            bmp.copyPixelsFromBuffer(plane.buffer)
            // Row padding: copy the visible part into a reused bitmap so landmarks normalise to the real width.
            val input = if (rowPixels == image.width) bmp else {
                val c = cropped?.takeIf { it.width == image.width && it.height == image.height }
                    ?: Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888).also { cropped = it; cropCanvas = android.graphics.Canvas(it) }
                cropCanvas!!.drawBitmap(bmp, 0f, 0f, null)
                c
            }
            val rotation = image.imageInfo.rotationDegrees
            if (rotation % 180 == 0) { uprightW = image.width; uprightH = image.height } else { uprightW = image.height; uprightH = image.width }
            val options = ImageProcessingOptions.builder().setRotationDegrees(rotation).build()
            busy = true
            lm.detectAsync(BitmapImageBuilder(input).build(), options, SystemClock.uptimeMillis())
        } catch (e: Exception) {
            busy = false
            Log.w(TAG, "Frame skipped", e)
        } finally {
            image.close()
        }
    }

    private fun onResult(result: HandLandmarkerResult) {
        busy = false
        val back = frames[1 - front.get()]
        val hands = minOf(result.landmarks().size, HandFrame.MAX_HANDS)
        back.hands = hands
        back.timestampMs = result.timestampMs()
        back.imageWidth = uprightW
        back.imageHeight = uprightH
        var leftMask = -1; var rightMask = -1
        for (h in 0 until hands) {
            val img = result.landmarks()[h]
            val world = result.worldLandmarks().getOrNull(h)
            val base = h * HandLandmark.COUNT * 3
            for (i in 0 until HandLandmark.COUNT) {
                val p = img[i]
                back.image[base + i * 3] = p.x(); back.image[base + i * 3 + 1] = p.y(); back.image[base + i * 3 + 2] = p.z()
                if (world != null) {
                    val w = world[i]
                    back.world[base + i * 3] = w.x(); back.world[base + i * 3 + 1] = w.y(); back.world[base + i * 3 + 2] = w.z()
                } else {
                    back.world[base + i * 3] = p.x(); back.world[base + i * 3 + 1] = p.y(); back.world[base + i * 3 + 2] = p.z()
                }
            }
            // MediaPipe labels handedness for mirrored (selfie) images; raw front-camera frames aren't mirrored.
            val label = result.handedness().getOrNull(h)?.firstOrNull()?.categoryName()
            back.isLeft[h] = label == "Right"
            back.issues[h] = analyzer.analyze(back.world, base, reading)
            if (back.isLeft[h]) leftMask = back.issues[h] else rightMask = back.issues[h]
        }
        front.set(1 - front.get())
        version.incrementAndGet()

        val left = if (leftMask >= 0) smoothers[0].update(leftMask) else { smoothers[0].reset(); 0 }
        val right = if (rightMask >= 0) smoothers[1].update(rightMask) else { smoothers[1].reset(); 0 }
        val now = SystemClock.uptimeMillis()
        fpsCount++
        if (now - fpsWindowStart >= 1000) { fps = fpsCount; fpsCount = 0; fpsWindowStart = now }
        // Only publish when something the UI shows changed (keeps recomposition off the per-frame path).
        val prev = lastState
        val prevLeft = prev.leftIssues.fold(0) { a, i -> a or i.bit }
        val prevRight = prev.rightIssues.fold(0) { a, i -> a or i.bit }
        if (prev.handsVisible != hands || prevLeft != left || prevRight != right || prev.fps != fps) {
            lastState = PostureState(hands, PostureIssue.fromMask(left), PostureIssue.fromMask(right), fps)
            onUpdate(lastState)
        }
    }

    companion object {
        const val MODEL_FILE = "hand_landmarker.task"
        private const val TAG = "HandTracker"
    }
}
