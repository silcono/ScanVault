package de.scanvault.ocr

import kotlin.math.abs
import kotlin.math.min

/**
 * Lesetext aus den OCR-Zeilen einer Seite.
 *
 * ML Kit trennt in Tabellen oft Beschriftung und Wert („Gesamtbetrag“ … „109,22 EUR“) in
 * verschiedene Blöcke; im Text stehen dann alle Beschriftungen untereinander und danach alle
 * Werte, und die Analyse ordnet Beträge falsch zu. Hier wird jede reine **Wertzeile** wieder
 * hinter die Zeile gehängt, die links daneben auf gleicher Höhe steht.
 *
 * Bewusst nur für Werte: Textspalten (Anschrift links, Infoblock rechts) bleiben getrennt.
 */
object OcrLayout {

    fun readingText(lines: List<OcrLine>): String = rows(lines).joinToString("\n") { row -> row.joinToString(" ") { it.text } }

    /** Zeilen in Lesereihenfolge; jede Gruppe = Ausgangszeile + angehängte Wertzeilen. */
    fun rows(lines: List<OcrLine>): List<List<OcrLine>> {
        val groups = lines.map { mutableListOf(it) }
        val right = lines.map { it.r }.toFloatArray()
        val absorbed = BooleanArray(lines.size)
        for ((i, v) in lines.withIndex()) {
            if (!isValue(v.text)) continue
            var best = -1; var bestGap = Float.MAX_VALUE
            for ((j, m) in lines.withIndex()) {
                if (j == i || absorbed[j] || isValue(m.text)) continue
                val gap = v.l - right[j]
                if (gap < 0f || !sameRow(m, v)) continue
                if (gap < bestGap) { best = j; bestGap = gap }
            }
            if (best >= 0) {
                groups[best] += v
                right[best] = maxOf(right[best], v.r)
                absorbed[i] = true
            }
        }
        return lines.indices.filter { !absorbed[it] }.map { groups[it] }
    }

    /** Gleiche Zeile: Mittelpunkte liegen höchstens eine halbe (kleinere) Zeilenhöhe auseinander. */
    private fun sameRow(a: OcrLine, b: OcrLine): Boolean {
        val h = min(a.b - a.t, b.b - b.t)
        if (h <= 0f) return false
        return abs((a.t + a.b) / 2 - (b.t + b.b) / 2) < h / 2
    }

    /** Zahl, Betrag oder Prozentwert, ggf. mit Währung: „12,50 EUR“, „€ 1.234,56“, „19 %“. */
    fun isValue(s: String): Boolean = VALUE.matches(s.trim())

    private val VALUE = Regex("""(?i)(?:€|eur)?\s*[-+]?\d[\d.,' ]*(?:\s*(?:€|eur|euro|%))?""")
}
