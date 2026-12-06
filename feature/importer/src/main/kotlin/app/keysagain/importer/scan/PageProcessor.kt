package app.keysagain.importer.scan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.roundToInt

/** A captured or imported page: the original plus the auto-straightened version and the user's crop. */
data class ScannedPage(
    val original: Bitmap,
    /** Estimated skew; applied when [straighten] is on. */
    val skewDegrees: Double,
    /** Crop in the coordinates of the (straightened, if on) page. */
    val crop: CropRect,
    /** Crop found automatically for the straightened page. */
    val autoCrop: CropRect,
    val straighten: Boolean = true,
)

/** Android-side page pipeline around [PageGeometry]: decode, auto-deskew/crop, render for upload. */
object PageProcessor {
    private const val ANALYSIS_WIDTH = 900
    /** Audiveris wants roughly 300 dpi; an A4 page at 300 dpi is ~2480 px wide. */
    private const val MAX_UPLOAD_EDGE = 3000

    suspend fun analyse(bitmap: Bitmap): ScannedPage = withContext(Dispatchers.Default) {
        val small = toGray(bitmap, ANALYSIS_WIDTH)
        val skew = PageGeometry.estimateSkewDegrees(small)
        val straightened = toGray(rotate(bitmap, -skew, ANALYSIS_WIDTH), ANALYSIS_WIDTH)
        val crop = PageGeometry.contentBounds(straightened)
        ScannedPage(bitmap, skew, crop, crop)
    }

    /** Applies deskew and crop, then grayscale + contrast stretch; returns JPEG bytes for upload. */
    suspend fun render(page: ScannedPage): ByteArray = withContext(Dispatchers.Default) {
        var bmp = page.original
        if (page.straighten && kotlin.math.abs(page.skewDegrees) > 0.05) bmp = rotate(bmp, -page.skewDegrees, MAX_UPLOAD_EDGE)
        val c = page.crop
        if (!c.isFull) {
            val x = (c.left * bmp.width).roundToInt().coerceIn(0, bmp.width - 1)
            val y = (c.top * bmp.height).roundToInt().coerceIn(0, bmp.height - 1)
            val w = ((c.right - c.left) * bmp.width).roundToInt().coerceIn(1, bmp.width - x)
            val h = ((c.bottom - c.top) * bmp.height).roundToInt().coerceIn(1, bmp.height - y)
            bmp = Bitmap.createBitmap(bmp, x, y, w, h)
        }
        val scale = minOf(1f, MAX_UPLOAD_EDGE.toFloat() / max(bmp.width, bmp.height))
        val gray = toGray(bmp, (bmp.width * scale).roundToInt())
        PageGeometry.normaliseContrast(gray)
        val out = Bitmap.createBitmap(gray.width, gray.height, Bitmap.Config.ARGB_8888)
        val row = IntArray(gray.width)
        for (y in 0 until gray.height) {
            for (x in 0 until gray.width) { val v = gray[x, y]; row[x] = Color.rgb(v, v, v) }
            out.setPixels(row, 0, gray.width, 0, y, gray.width, 1)
        }
        ByteArrayOutputStream().use { s -> out.compress(Bitmap.CompressFormat.JPEG, 92, s); s.toByteArray() }
    }

    /** Straightened (if on) but uncropped page, small enough to show; the crop is drawn over it. */
    suspend fun preview(page: ScannedPage, maxEdge: Int = 1200): Bitmap = withContext(Dispatchers.Default) {
        var bmp = page.original
        if (page.straighten && kotlin.math.abs(page.skewDegrees) > 0.05) bmp = rotate(bmp, -page.skewDegrees, maxEdge)
        val scale = minOf(1f, maxEdge.toFloat() / max(bmp.width, bmp.height))
        if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).roundToInt(), (bmp.height * scale).roundToInt(), true) else bmp
    }

    /** Rotates onto a white background (so corners aren't black/transparent), downscaling to fit [maxEdge]. */
    fun rotate(src: Bitmap, degrees: Double, maxEdge: Int): Bitmap {
        val scale = minOf(1f, maxEdge.toFloat() / max(src.width, src.height))
        val m = Matrix().apply { postScale(scale, scale); postRotate(degrees.toFloat()) }
        val rect = android.graphics.RectF(0f, 0f, src.width.toFloat(), src.height.toFloat())
        m.mapRect(rect)
        val w = rect.width().roundToInt().coerceAtLeast(1); val h = rect.height().roundToInt().coerceAtLeast(1)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        m.postTranslate(-rect.left, -rect.top)
        canvas.drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    fun toGray(src: Bitmap, targetWidth: Int): GrayImage {
        val w = targetWidth.coerceIn(1, src.width.coerceAtLeast(1))
        val h = (src.height.toLong() * w / src.width).toInt().coerceAtLeast(1)
        val scaled = if (w == src.width) src else Bitmap.createScaledBitmap(src, w, h, true)
        val img = GrayImage(w, h)
        val row = IntArray(w)
        for (y in 0 until h) {
            scaled.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val c = row[x]
                val v = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
                img.pixels[y * w + x] = v.toByte()
            }
        }
        return img
    }

    /** Decodes an image the user picked, honouring EXIF orientation, capped at [maxEdge]. */
    suspend fun decode(context: Context, uri: Uri, maxEdge: Int = 4000): Bitmap = withContext(Dispatchers.IO) {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val s = info.size
            val scale = minOf(1f, maxEdge.toFloat() / max(s.width, s.height))
            if (scale < 1f) decoder.setTargetSize((s.width * scale).roundToInt(), (s.height * scale).roundToInt())
        }
    }

    /** Renders each PDF page at ~300 dpi (capped) as grayscale JPEG for OMR. */
    suspend fun renderPdf(context: Context, uri: Uri, maxPages: Int = 30, progress: (Float) -> Unit = {}): List<ByteArray> = withContext(Dispatchers.IO) {
        val pfd: ParcelFileDescriptor = context.contentResolver.openFileDescriptor(uri, "r")
            ?: error("Couldn't open that PDF")
        pfd.use { fd ->
            PdfRenderer(fd).use { renderer ->
                val count = minOf(renderer.pageCount, maxPages)
                (0 until count).map { i ->
                    coroutineContext.ensureActive()
                    renderer.openPage(i).use { page ->
                        val scale = minOf(300f / 72f, MAX_UPLOAD_EDGE.toFloat() / max(page.width, page.height))
                        val bmp = Bitmap.createBitmap((page.width * scale).roundToInt(), (page.height * scale).roundToInt(), Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                        val gray = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
                        Canvas(gray).drawBitmap(bmp, 0f, 0f, Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) }) })
                        bmp.recycle()
                        progress((i + 1f) / count)
                        ByteArrayOutputStream().use { s -> gray.compress(Bitmap.CompressFormat.JPEG, 92, s); gray.recycle(); s.toByteArray() }
                    }
                }
            }
        }
    }

    fun saveTemp(context: Context, bytes: ByteArray, name: String): File =
        File(context.cacheDir, "scan").apply { mkdirs() }.resolve(name).apply { writeBytes(bytes) }
}
