package de.scanvault.core.extraction

import de.scanvault.core.model.DocType
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Ergebnis der lokalen Textanalyse. Alles, was nicht sicher erkannt wurde, bleibt `null`.
 * [uncertain] enthält die Namen der Felder, deren Wert geprüft werden sollte.
 */
data class Extraction(
    val documentDate: LocalDate? = null,
    val sender: String? = null,
    val docType: DocType = DocType.SONSTIGES,
    val typeConfidence: Float = 0f,
    val invoiceNumber: String? = null,
    val customerNumber: String? = null,
    val contractNumber: String? = null,
    val orderNumber: String? = null,
    val amount: BigDecimal? = null,
    val currency: String? = null,
    val uncertain: Set<String> = emptySet(),
) {
    val needsReview: Boolean get() = uncertain.isNotEmpty()

    companion object {
        const val F_DATE = "date"
        const val F_SENDER = "sender"
        const val F_TYPE = "type"
        const val F_AMOUNT = "amount"
    }
}

/** Analysiert OCR-Text (deutsch/englisch) rein regelbasiert, ohne Netzwerk. */
class TextAnalyzer(
    private val today: () -> LocalDate = { LocalDate.now() },
    private val classifier: DocumentClassifier = DocumentClassifier(),
) {
    fun analyze(text: String): Extraction {
        val normalized = normalize(text)
        val lines = normalized.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val uncertain = mutableSetOf<String>()

        val date = findDocumentDate(lines)
        if (date == null || date.second < 0.6f) uncertain += Extraction.F_DATE

        val sender = SenderDetector.detect(lines)
        if (sender == null || sender.second < 0.6f) uncertain += Extraction.F_SENDER

        val cls = classifier.classify(normalized)
        if (cls.confidence < 0.5f) uncertain += Extraction.F_TYPE

        val amount = findAmount(lines)
        if (amount != null && amount.second < 0.6f) uncertain += Extraction.F_AMOUNT

        return Extraction(
            documentDate = date?.first,
            sender = sender?.first,
            docType = cls.type,
            typeConfidence = cls.confidence,
            invoiceNumber = findLabeled(normalized, INVOICE_LABELS),
            customerNumber = findLabeled(normalized, CUSTOMER_LABELS),
            contractNumber = findLabeled(normalized, CONTRACT_LABELS),
            orderNumber = findLabeled(normalized, ORDER_LABELS),
            amount = amount?.first,
            currency = amount?.let { "EUR" },
            uncertain = uncertain,
        )
    }

    // ---------------------------------------------------------------- Datum

    internal fun findDocumentDate(lines: List<String>): Pair<LocalDate, Float>? {
        data class Cand(val date: LocalDate, val score: Int, val order: Int)
        val now = today()
        val cands = mutableListOf<Cand>()
        var order = 0
        lines.forEachIndexed { idx, line ->
            val lower = line.lowercase()
            for (d in parseDates(line)) {
                if (d.year < 1990 || d.isAfter(now.plusDays(60))) continue
                var score = 0
                if (POSITIVE_DATE_CONTEXT.any { lower.contains(it) }) score += 5
                if (NEGATIVE_DATE_CONTEXT.any { lower.contains(it) }) score -= 6
                // Vorherige Zeile als Kontext (Label über dem Wert)
                val prev = lines.getOrNull(idx - 1)?.lowercase()
                if (prev != null && POSITIVE_DATE_CONTEXT.any { prev.endsWith(it) || prev.endsWith("$it:") }) score += 3
                // "München, 3. Dezember 2026" – im deutschen Brief das eigentliche Briefdatum
                if (PLACE_DATE.containsMatchIn(line)) score += 8
                // Verweise auf frühere Schreiben („Ihr Antrag vom …“) sind nicht das Briefdatum
                if (REFERENCE_DATE.containsMatchIn(lower)) score -= 4
                if (idx < 15) score += 1 // Briefkopf-Bereich
                cands += Cand(d, score, order++)
            }
        }
        if (cands.isEmpty()) return null
        val best = cands.sortedWith(compareByDescending<Cand> { it.score }.thenBy { it.order }).first()
        if (best.score < -2) return null
        val distinct = cands.map { it.date }.toSet().size
        val conf = when {
            best.score >= 5 -> 0.9f
            distinct == 1 -> 0.75f
            else -> 0.45f
        }
        return best.date to conf
    }

    internal fun parseDates(line: String): List<LocalDate> {
        val out = mutableListOf<LocalDate>()
        NUMERIC_DMY.findAll(line).forEach { m ->
            val (d, mo, y) = m.destructured
            toDate(y, mo, d)?.let(out::add)
        }
        ISO_DATE.findAll(line).forEach { m ->
            val (y, mo, d) = m.destructured
            toDate(y, mo, d)?.let(out::add)
        }
        TEXT_DMY.findAll(line).forEach { m ->
            val (d, mon, y) = m.destructured
            monthOf(mon)?.let { toDate(y, it.toString(), d) }?.let(out::add)
        }
        TEXT_MDY.findAll(line).forEach { m ->
            val (mon, d, y) = m.destructured
            monthOf(mon)?.let { toDate(y, it.toString(), d) }?.let(out::add)
        }
        return out
    }

    private fun toDate(y: String, m: String, d: String): LocalDate? = runCatching {
        var year = y.toInt()
        if (y.length == 2) year += if (year > (today().year % 100) + 1) 1900 else 2000
        LocalDate.of(year, m.toInt(), d.toInt())
    }.getOrNull()

    private fun monthOf(s: String): Int? {
        val k = s.lowercase().trimEnd('.').take(3)
        return MONTHS[k]
    }

    // ---------------------------------------------------------------- Betrag

    internal fun findAmount(lines: List<String>): Pair<BigDecimal, Float>? {
        // 1. Zeilen mit starkem Schlüsselwort (Gesamtbetrag, zu zahlen …)
        for ((keywords, conf) in AMOUNT_KEYWORDS) {
            for ((i, line) in lines.withIndex()) {
                val lower = line.lowercase()
                if (keywords.none { lower.contains(it) }) continue
                if (AMOUNT_EXCLUDE.any { lower.contains(it) }) continue
                val inLine = amountsIn(line)
                val value = inLine.lastOrNull() ?: amountsIn(lines.getOrNull(i + 1) ?: "").firstOrNull()
                if (value != null) return value to conf
            }
        }
        // 2. Ohne Schlüsselwort: größter Euro-Betrag – nur als unsicherer Vorschlag
        val euro = lines.filter { it.contains("€") || it.contains("EUR", ignoreCase = false) }
            .flatMap { amountsIn(it) }
        return euro.maxOrNull()?.let { it to 0.4f }
    }

    internal fun amountsIn(line: String): List<BigDecimal> =
        AMOUNT.findAll(line).mapNotNull { m ->
            val thousandsSep = m.groupValues[2]
            val decimalSep = m.groupValues[3]
            if (thousandsSep.isNotEmpty() && thousandsSep == decimalSep) return@mapNotNull null
            val intPart = m.groupValues[1].filter { it.isDigit() }
            val frac = m.groupValues[4]
            runCatching { BigDecimal("$intPart.$frac") }.getOrNull()
        }.toList()

    // ---------------------------------------------------------------- Nummern

    internal fun findLabeled(text: String, labels: Regex): String? {
        return labels.findAll(text)
            .mapNotNull { m -> m.groups["v"]?.value?.trim()?.trimEnd('.', ',', ':') }
            .firstOrNull { v -> v.any { it.isDigit() } && v.length >= 3 }
    }

    private fun normalize(t: String): String = t
        .replace(' ', ' ')
        .replace(Regex("[‐-―]"), "-")
        .replace('’', '\'')

    companion object {
        private val NUMERIC_DMY = Regex("""(?<!\d)(\d{1,2})[.\/-](\d{1,2})[.\/-](\d{4}|\d{2})(?!\d)""")
        private val ISO_DATE = Regex("""(?<!\d)(\d{4})-(\d{2})-(\d{2})(?!\d)""")
        private const val MONTH_ALT =
            "Januar|Jan|Jänner|Februar|Feb|März|Mär|Mrz|April|Apr|Mai|Juni|Jun|Juli|Jul|August|Aug|September|Sept|Sep|Oktober|Okt|November|Nov|Dezember|Dez|January|February|March|Mar|May|June|July|October|Oct|December|Dec"
        private val TEXT_DMY = Regex("""(?i)(?<!\d)(\d{1,2})\.?\s+($MONTH_ALT)\.?\s+(\d{4})""")
        private val TEXT_MDY = Regex("""(?i)\b($MONTH_ALT)\.?\s+(\d{1,2}),?\s+(\d{4})""")
        private val MONTHS = mapOf(
            "jan" to 1, "jän" to 1, "feb" to 2, "mär" to 3, "mrz" to 3, "mar" to 3, "apr" to 4, "mai" to 5,
            "may" to 5, "jun" to 6, "jul" to 7, "aug" to 8, "sep" to 9, "okt" to 10, "oct" to 10,
            "nov" to 11, "dez" to 12, "dec" to 12,
        )
        private val POSITIVE_DATE_CONTEXT = listOf(
            "rechnungsdatum", "belegdatum", "datum", "date", "ausstellungsdatum", "invoice date", "vom ",
            "erstellt am", "bescheid vom", "stand",
        )
        private val NEGATIVE_DATE_CONTEXT = listOf(
            "fällig", "faellig", "zahlbar bis", "lieferdatum", "leistungszeitraum", "geburtsdatum", "geb.",
            "gültig bis", "gueltig bis", "due", "bis zum", "frist", "zahlungsziel", "kündigung zum", "ablauf",
            "valid until", "leistungsdatum", "beginn", "ende ", "laufzeit", "ab dem",
        )
        private val REFERENCE_DATE = Regex("""(?:ihr(?:e|em)?|unser(?:e|em)?)\s+(?:antrag|schreiben|nachricht|anfrage|e-mail|mail|zeichen|bestellung|auftrag)\b|antrag\s+(?:auf\s+[\p{L}\-]+\s+)?vom""")
        private val PLACE_DATE = Regex("""^\p{Lu}[\p{L}\-. ]{1,40},\s*(?:den\s+)?\d{1,2}\.""")
        private val AMOUNT = Regex("""(?<![\d,.])(\d{1,3}(?:([.,' ’])\d{3})(?:\2\d{3})*|\d+)([,.])(\d{2})(?![\d])""")
        private val AMOUNT_KEYWORDS: List<Pair<List<String>, Float>> = listOf(
            listOf("gesamtbetrag", "rechnungsbetrag", "endbetrag", "zu zahlen", "zahlbetrag", "bruttobetrag",
                "amount due", "total due", "grand total") to 0.9f,
            listOf("gesamtsumme", "summe", "gesamt", "total", "brutto") to 0.75f,
        )
        private val AMOUNT_EXCLUDE = listOf("netto", "mwst", "ust", "steuer", "zwischensumme", "subtotal", "rabatt")

        private fun labelRegex(labels: String): Regex =
            Regex("""(?i)(?:$labels)\s*[:#.]?\s*(?<v>[A-Z0-9][A-Z0-9\-/.]{2,30})""")

        val INVOICE_LABELS = labelRegex(
            """Rechnungs[- ]?(?:nummer|nr\.?|no\.?)|Rechnung\s+Nr\.?|Invoice\s*(?:No\.?|Number|#)|Beleg[- ]?(?:nummer|nr\.?)|Bon[- ]?Nr\.?"""
        )
        val CUSTOMER_LABELS = labelRegex(
            """Kunden[- ]?(?:nummer|nr\.?)|Kd\.?[- ]?Nr\.?|Customer\s*(?:No\.?|Number|ID)|Mitglieds(?:nummer|[- ]?nr\.?)"""
        )
        val CONTRACT_LABELS = labelRegex(
            """Vertrags[- ]?(?:nummer|nr\.?|konto)|Versicherungsschein(?:nummer|[- ]?nr\.?)?|Policen?[- ]?(?:nummer|nr\.?)|Contract\s*(?:No\.?|Number)"""
        )
        val ORDER_LABELS = labelRegex(
            """Bestell[- ]?(?:nummer|nr\.?)|Bestellung\s+Nr\.?|Auftrags[- ]?(?:nummer|nr\.?)|Order\s*(?:No\.?|Number|ID|#)"""
        )

        val ISO: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE
    }
}
