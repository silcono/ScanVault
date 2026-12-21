package de.scanvault.scan

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import androidx.exifinterface.media.ExifInterface
import de.scanvault.data.db.PageEntity
import de.scanvault.data.db.PageFilter
import java.io.File
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Nicht-destruktive Bildbearbeitung: Das Original bleibt unverändert, alle Bearbeitungen
 * (Zuschnitt mit Perspektivkorrektur, Rotation, Filter, Helligkeit, Kontrast, Schattenreduzierung)
 * werden bei Bedarf aus den Parametern der Seite neu berechnet.
 */
object ImageProcessor {

    /** Original laden, EXIF-Ausrichtung anwenden, grob auf [maxEdge] herunterskalieren. */
    fun loadOriented(file: File, maxEdge: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        val longest = max(bounds.outWidth, bounds.outHeight)
        while (longest / (sample * 2) >= maxEdge) sample *= 2
        val bmp = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: error("Bild konnte nicht gelesen werden")
        val orientation = runCatching {
            ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val deg = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
        return if (deg == 0) bmp else rotate(bmp, deg)
    }

    /** Vollständig bearbeitetes Seitenbild. */
    fun render(page: PageEntity, maxEdge: Int): Bitmap {
        var bmp = loadOriented(File(page.originalPath), if (maxEdge == Int.MAX_VALUE) 8192 else maxEdge)
        parseCrop(page.crop)?.let { bmp = perspectiveCrop(bmp, it) }
        if (page.rotation % 360 != 0) bmp = rotate(bmp, page.rotation)
        if (page.shadowReduction) bmp = reduceShadows(bmp)
        bmp = applyFilter(bmp, page.filter, page.brightness, page.contrast)
        return scaleToMax(bmp, maxEdge)
    }

    /**
     * Seitenbild nur für die Texterkennung: gleiche Geometrie wie [render] (Zuschnitt, Drehung),
     * damit die Textpositionen zum PDF passen, aber ohne Farbfilter und S/W-Schwelle.
     * Stattdessen Graustufen, automatischer Kontrast und leichtes Schärfen.
     */
    fun renderForOcr(page: PageEntity, maxEdge: Int): Bitmap {
        var bmp = loadOriented(File(page.originalPath), maxEdge)
        parseCrop(page.crop)?.let { bmp = perspectiveCrop(bmp, it) }
        if (page.rotation % 360 != 0) bmp = rotate(bmp, page.rotation)
        if (page.shadowReduction) bmp = reduceShadows(bmp)
        bmp = scaleToMax(bmp, maxEdge)
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val gray = IntArray(px.size) { luma(px[it]) }
        val enhanced = de.scanvault.ocr.OcrPreprocess.enhance(gray, w, h)
        for (i in px.indices) {
            val v = enhanced[i]
            px[i] = (0xff shl 24) or (v shl 16) or (v shl 8) or v
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    fun parseCrop(s: String?): FloatArray? {
        val v = s?.split(',')?.mapNotNull { it.toFloatOrNull() } ?: return null
        return if (v.size == 8) v.toFloatArray() else null
    }

    fun formatCrop(points: FloatArray): String = points.joinToString(",") { "%.5f".format(java.util.Locale.US, it) }

    fun rotate(src: Bitmap, degrees: Int): Bitmap {
        val m = Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    /** Perspektivkorrektur: 4 normierte Punkte (OL, OR, UR, UL) → Rechteck. */
    fun perspectiveCrop(src: Bitmap, norm: FloatArray): Bitmap {
        val p = FloatArray(8) { i -> norm[i] * if (i % 2 == 0) src.width else src.height }
        val wTop = hypot(p[2] - p[0], p[3] - p[1])
        val wBottom = hypot(p[4] - p[6], p[5] - p[7])
        val hLeft = hypot(p[6] - p[0], p[7] - p[1])
        val hRight = hypot(p[4] - p[2], p[5] - p[3])
        val w = ((wTop + wBottom) / 2).roundToInt().coerceAtLeast(16)
        val h = ((hLeft + hRight) / 2).roundToInt().coerceAtLeast(16)
        val dst = floatArrayOf(0f, 0f, w.toFloat(), 0f, w.toFloat(), h.toFloat(), 0f, h.toFloat())
        val m = Matrix()
        m.setPolyToPoly(p, 0, dst, 0, 4)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(out).apply {
            drawColor(android.graphics.Color.WHITE)
            drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        }
        return out
    }

    fun scaleToMax(src: Bitmap, maxEdge: Int): Bitmap {
        val longest = max(src.width, src.height)
        if (longest <= maxEdge) return src
        val f = maxEdge.toFloat() / longest
        return Bitmap.createScaledBitmap(src, (src.width * f).roundToInt(), (src.height * f).roundToInt(), true)
    }

    fun applyFilter(src: Bitmap, filter: PageFilter, brightness: Float, contrast: Float): Bitmap {
        val cm = ColorMatrix()
        when (filter) {
            PageFilter.ORIGINAL -> Unit
            PageFilter.COLOR -> {
                cm.postConcat(ColorMatrix().apply { setSaturation(1.2f) })
                cm.postConcat(contrastMatrix(1.15f, 6f))
            }
            PageFilter.GRAY, PageFilter.BW -> cm.postConcat(ColorMatrix().apply { setSaturation(0f) })
        }
        if (contrast != 1f || brightness != 0f) cm.postConcat(contrastMatrix(contrast, brightness * 255f))
        var out = src
        if (filter != PageFilter.ORIGINAL || contrast != 1f || brightness != 0f) {
            out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
            Canvas(out).drawBitmap(src, 0f, 0f, Paint().apply { colorFilter = ColorMatrixColorFilter(cm) })
        }
        if (filter == PageFilter.BW) out = threshold(out)
        return out
    }

    private fun contrastMatrix(c: Float, offset: Float): ColorMatrix {
        val t = (1f - c) * 128f + offset
        return ColorMatrix(floatArrayOf(c, 0f, 0f, 0f, t, 0f, c, 0f, 0f, t, 0f, 0f, c, 0f, t, 0f, 0f, 0f, 1f, 0f))
    }

    /** Schwarz-Weiß mit Otsu-Schwellwert. */
    fun threshold(src: Bitmap): Bitmap {
        val px = IntArray(src.width * src.height)
        src.getPixels(px, 0, src.width, 0, 0, src.width, src.height)
        val hist = IntArray(256)
        for (c in px) hist[luma(c)]++
        val t = otsu(hist, px.size)
        for (i in px.indices) px[i] = if (luma(px[i]) > t) -0x1 else -0x1000000
        return Bitmap.createBitmap(px, src.width, src.height, Bitmap.Config.ARGB_8888)
    }

    internal fun otsu(hist: IntArray, total: Int): Int {
        var sum = 0.0
        for (i in 0..255) sum += i * hist[i].toDouble()
        var sumB = 0.0; var wB = 0; var maxVar = 0.0; var thr = 127
        for (i in 0..255) {
            wB += hist[i]; if (wB == 0) continue
            val wF = total - wB; if (wF == 0) break
            sumB += i * hist[i].toDouble()
            val mB = sumB / wB; val mF = (sum - sumB) / wF
            val v = wB.toDouble() * wF * (mB - mF) * (mB - mF)
            if (v > maxVar) { maxVar = v; thr = i }
        }
        return thr
    }

    private fun luma(c: Int): Int {
        val r = (c shr 16) and 0xff; val g = (c shr 8) and 0xff; val b = c and 0xff
        return (r * 299 + g * 587 + b * 114) / 1000
    }

    /**
     * Schattenreduzierung: Hintergrund über stark verkleinertes, weichgezeichnetes Bild schätzen
     * und jedes Pixel darauf normieren (Papier wird gleichmäßig hell).
     */
    fun reduceShadows(src: Bitmap): Bitmap {
        val small = Bitmap.createScaledBitmap(src, (src.width / 24).coerceAtLeast(4), (src.height / 24).coerceAtLeast(4), true)
        val bg = Bitmap.createScaledBitmap(small, src.width, src.height, true)
        val w = src.width; val h = src.height
        val px = IntArray(w * h); val bp = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        bg.getPixels(bp, 0, w, 0, 0, w, h)
        for (i in px.indices) {
            val c = px[i]; val b = bp[i]
            fun ch(shift: Int): Int {
                val v = (c shr shift) and 0xff
                val bv = ((b shr shift) and 0xff).coerceAtLeast(40)
                return (v * 255 / bv).coerceIn(0, 255)
            }
            px[i] = (0xff shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }
}
