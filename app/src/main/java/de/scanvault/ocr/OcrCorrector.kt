package de.scanvault.ocr

/**
 * Regelbasierte Nachkorrektur typischer OCR-Verwechslungen, bewusst eng gefasst:
 *
 * - In **Zahlen-Wörtern** (Beträge, Datumsangaben, Nummern) werden O/o → 0 und I/l/| → 1 ersetzt,
 *   aber nur, wenn das Wort sonst ausschließlich aus Ziffern und Zahlzeichen besteht und
 *   mindestens so viele echte Ziffern wie verwechselte Buchstaben enthält.
 * - **IBANs** (DE, AT) werden per Prüfsumme (ISO 7064 Mod 97-10) geprüft. Verwechselte Zeichen
 *   (O, I/l, S, B, Z) werden nur ersetzt, wenn die Prüfsumme danach stimmt; sonst gilt die IBAN
 *   als unsicher (Konfidenz 0), damit sie im Editor auffällt.
 */
object OcrCorrector {

    /** Unsicher, wenn die Konfidenz darunter liegt. */
    const val UNCERTAIN_BELOW = 0.6f

    fun correct(lines: List<OcrLine>): List<OcrLine> = lines.map(::correctLine)

    fun correctLine(line: OcrLine): OcrLine {
        if (line.words.isEmpty()) {
            val t = line.text.split(' ').joinToString(" ") { fixToken(it) }
            return line.copy(text = repairIbans(t).first)
        }
        val fixedWords = line.words.map { it.copy(text = fixToken(it.text)) }
        val (text, bad) = repairIbans(fixedWords.joinToString(" ") { it.text })
        // Die IBAN-Reparatur ersetzt Zeichen 1:1, Wortlängen bleiben gleich → Text wieder aufteilen
        var pos = 0
        val words = fixedWords.map { wd ->
            val start = pos; val end = pos + wd.text.length
            pos = end + 1
            val w = wd.copy(text = text.substring(start, end))
            if (bad.any { start <= it.last && end > it.first }) w.copy(c = 0f) else w
        }
        return line.copy(text = text, c = if (bad.isNotEmpty()) 0f else line.c, words = words)
    }

    /**
     * IBAN-Kandidaten (DE, AT) mit typischen Verwechslungen (O→0, I/l→1, S→5, B→8, Z→2) reparieren,
     * **nur** wenn die Prüfsumme danach stimmt. Liefert den Text und die Bereiche ungültiger IBANs.
     */
    fun repairIbans(text: String): Pair<String, List<IntRange>> {
        val out = StringBuilder(text)
        val bad = mutableListOf<IntRange>()
        for (m in IBAN_CANDIDATE.findAll(text)) {
            val mapped = m.value.mapIndexed { i, ch -> if (i < 2) ch else IBAN_DIGIT[ch] ?: ch }.joinToString("")
            if (ibanValid(mapped.filter { !it.isWhitespace() })) {
                for (i in mapped.indices) out[m.range.first + i] = mapped[i]
            } else {
                bad += m.range
            }
        }
        return out.toString() to bad
    }

    /** Korrigiert ein einzelnes Wort, falls es eindeutig eine Zahl ist. */
    fun fixToken(token: String): String {
        if (token.length < 2 || token.lowercase() in EXCEPTIONS) return token
        var digits = 0; var confusable = 0
        for (ch in token) {
            when {
                ch.isDigit() -> digits++
                ch in CONFUSABLE -> confusable++
                ch in NUMBER_CHARS -> Unit
                else -> return token
            }
        }
        if (confusable == 0 || digits == 0 || digits < confusable) return token
        return buildString(token.length) { for (ch in token) append(CONFUSABLE[ch] ?: ch) }
    }

    fun ibanValid(iban: String): Boolean {
        val s = iban.uppercase()
        if (s.length < 15 || s.length > 34 || !s.all { it.isLetterOrDigit() }) return false
        val rearranged = s.substring(4) + s.substring(0, 4)
        var mod = 0
        for (ch in rearranged) {
            val v = if (ch.isDigit()) ch - '0' else ch - 'A' + 10
            mod = if (v >= 10) (mod * 100 + v) % 97 else (mod * 10 + v) % 97
        }
        return mod == 1
    }

    /** Textstück für die Anzeige; [uncertain] = geringe Konfidenz. */
    data class Segment(val text: String, val uncertain: Boolean)

    /**
     * Zerlegt die OCR-Zeilen mehrerer Seiten in Anzeige-Stücke (Seiten durch Leerzeile getrennt).
     * Reihenfolge wie im Lesetext ([OcrLayout]); aufeinanderfolgende unsichere Wörter bilden
     * eine Stelle. Zeilen ohne Wortdaten (ältere Ergebnisse) erscheinen als ganzes, sicheres Stück.
     */
    fun segments(pages: List<List<OcrLine>>): List<Segment> {
        val out = mutableListOf<Segment>()
        fun add(text: String, unsure: Boolean) {
            val last = out.lastOrNull()
            if (last != null && last.uncertain == unsure) out[out.lastIndex] = last.copy(text = last.text + text)
            else out += Segment(text, unsure)
        }
        pages.filter { it.isNotEmpty() }.forEachIndexed { pi, lines ->
            if (pi > 0) add("\n\n", false)
            OcrLayout.rows(lines).forEachIndexed { ri, row ->
                if (ri > 0) add("\n", false)
                var prevUnsure = false
                row.forEachIndexed { li, line ->
                    val words = line.words.ifEmpty { listOf(OcrWord(line.text, 0f, 0f, 0f, 0f)) }
                    words.forEachIndexed { wi, wd ->
                        val unsure = wd.c >= 0f && wd.c < UNCERTAIN_BELOW && line.words.isNotEmpty()
                        if (wi > 0 || li > 0) add(" ", prevUnsure && unsure)
                        add(wd.text, unsure)
                        prevUnsure = unsure
                    }
                }
            }
        }
        return out
    }

    private val CONFUSABLE = mapOf('O' to '0', 'o' to '0', 'I' to '1', 'l' to '1', '|' to '1')
    private const val NUMBER_CHARS = ".,:/-+€%()"
    /** Wörter, die wie Zahlen aussehen, aber keine sind (Markennamen u. Ä.). */
    private val EXCEPTIONS = setOf("o2")
    private val IBAN_DIGIT = mapOf('O' to '0', 'o' to '0', 'I' to '1', 'l' to '1', '|' to '1', 'S' to '5', 'B' to '8', 'Z' to '2')
    /** Deutsche (22) und österreichische (20) IBAN, mit oder ohne Leerzeichen, auch mit Verwechslungen. */
    private val IBAN_CANDIDATE = Regex("""\b(?:DE(?:\s?[0-9OoIl|SBZ]){20}|AT(?:\s?[0-9OoIl|SBZ]){18})(?![0-9OoIl|SBZ])""")
}
