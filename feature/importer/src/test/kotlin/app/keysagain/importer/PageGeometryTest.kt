package app.keysagain.importer

import app.keysagain.importer.scan.GrayImage
import app.keysagain.importer.scan.PageGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.tan

class PageGeometryTest {
    /** White page with five-line staves drawn at [angleDeg] (positive = sloping down to the right). */
    private fun staffPage(angleDeg: Double, w: Int = 600, h: Int = 800, margin: Int = 60): GrayImage {
        val img = GrayImage(w, h)
        img.pixels.fill(0xF0.toByte())
        val slope = tan(Math.toRadians(angleDeg))
        for (staff in 0 until 6) for (line in 0 until 5) {
            val y0 = margin + 40 + staff * 110 + line * 10
            for (x in margin until w - margin) {
                val y = (y0 + (x - w / 2) * slope).toInt()
                if (y in 0 until h) { img[x, y] = 20; if (y + 1 < h) img[x, y + 1] = 20 }
            }
        }
        return img
    }

    @Test fun `skew is found from staff lines`() {
        for (deg in listOf(-4.0, 0.0, 2.5, 6.0)) {
            assertEquals("angle $deg", deg, PageGeometry.estimateSkewDegrees(staffPage(deg)), 0.3)
        }
    }

    @Test fun `blank page has no skew`() {
        val img = GrayImage(100, 100).also { it.pixels.fill(0xFF.toByte()) }
        assertEquals(0.0, PageGeometry.estimateSkewDegrees(img), 0.0)
    }

    @Test fun `content bounds crop the margins`() {
        val crop = PageGeometry.contentBounds(staffPage(0.0), pad = 0f)
        assertEquals(60f / 600, crop.left, 0.01f)
        assertEquals(540f / 600, crop.right, 0.01f)
        assertEquals(100f / 800, crop.top, 0.01f)
        assertTrue(crop.bottom < 0.9f)
    }

    @Test fun `contrast stretch spreads a faded page`() {
        val img = GrayImage(10, 10)
        for (i in img.pixels.indices) img.pixels[i] = (if (i % 2 == 0) 120 else 180).toByte()
        PageGeometry.normaliseContrast(img)
        assertEquals(0, img[0, 0]); assertEquals(255, img[1, 0])
    }
}
