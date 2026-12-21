package de.scanvault.ocr

import kotlin.math.roundToInt

/**
 * Bildaufbereitung nur für die Texterkennung (das Seitenbild im PDF bleibt davon unberührt).
 * Arbeitet auf Graustufen-Werten 0..255, damit es ohne Android-Klassen testbar ist.
 *
 * Bewusst ohne harte Schwarz-Weiß-Schwelle: die zerstört dünne Schrift und Umlaut-Punkte,
 * und ML Kit kommt mit Graustufen besser zurecht.
 */
object OcrPreprocess {

    /** Kontrast automatisch spreizen und leicht schärfen. */
    fun enhance(gray: IntArray, w: Int, h: Int): IntArray = sharpen(autoLevels(gray), w, h)

    /**
     * Spreizt den Helligkeitsbereich zwischen dem 1. und 99,5. Perzentil auf 0..255.
     * Fast leere Seiten (kleiner Bereich) bleiben unverändert, damit kein Rauschen verstärkt wird.
     */
    fun autoLevels(gray: IntArray): IntArray {
        if (gray.isEmpty()) return gray
        val hist = IntArray(256)
        for (v in gray) hist[v]++
        val lo = percentile(hist, gray.size, 0.01)
        val hi = percentile(hist, gray.size, 0.995)
        val range = hi - lo
        if (range < MIN_RANGE) return gray
        val gain = (255f / range).coerceAtMost(MAX_GAIN)
        val lut = IntArray(256) { v -> ((v - lo) * gain).roundToInt().coerceIn(0, 255) }
        return IntArray(gray.size) { lut[gray[it]] }
    }

    /** Unscharf maskieren mit 3×3-Kastenfilter: v + k·(v − Mittelwert). */
    fun sharpen(gray: IntArray, w: Int, h: Int, amount: Float = SHARPEN): IntArray {
        if (w < 3 || h < 3) return gray
        // horizontal, dann vertikal (separierbarer Kastenfilter, Summen ×3 bzw. ×9)
        val hs = IntArray(gray.size)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val a = gray[row + (x - 1).coerceAtLeast(0)]
                val c = gray[row + (x + 1).coerceAtMost(w - 1)]
                hs[row + x] = a + gray[row + x] + c
            }
        }
        val out = IntArray(gray.size)
        for (y in 0 until h) {
            val up = (y - 1).coerceAtLeast(0) * w
            val dn = (y + 1).coerceAtMost(h - 1) * w
            val row = y * w
            for (x in 0 until w) {
                val mean = (hs[up + x] + hs[row + x] + hs[dn + x]) / 9f
                val v = gray[row + x]
                out[row + x] = (v + amount * (v - mean)).roundToInt().coerceIn(0, 255)
            }
        }
        return out
    }

    private fun percentile(hist: IntArray, total: Int, p: Double): Int {
        val target = (total * p).toLong()
        var acc = 0L
        for (i in 0..255) {
            acc += hist[i]
            if (acc > target) return i
        }
        return 255
    }

    private const val MIN_RANGE = 40
    private const val MAX_GAIN = 3f
    private const val SHARPEN = 0.6f
}
