package de.scanvault.core.naming

import de.scanvault.core.model.DocType
import java.time.LocalDate

/** Werte, aus denen Dateinamen und Zielpfade gebildet werden. Leere Werte werden weggelassen. */
data class NamingFacts(
    val documentDate: LocalDate?,
    val scanDate: LocalDate,
    val sender: String?,
    val docType: DocType,
    val invoiceNumber: String? = null,
    val counter: Int = 1,
    val customText: String? = null,
)

/**
 * Vorlagenbasierte Dateibenennung.
 *
 * Platzhalter: {Datum} {Scandatum} {Absender} {Typ} {Rechnungsnr} {Nr} {Text} {Jahr} {Monat} {Typordner}
 * Beispiel: "{Datum}_{Absender}_{Typ}" → "2026-12-17_Amazon_Rechnung"
 */
class FileNamer(private val transliterate: Boolean = true) {

    fun render(template: String, facts: NamingFacts): String {
        val effectiveDate = facts.documentDate ?: facts.scanDate
        val values = mapOf(
            "datum" to (facts.documentDate?.toString() ?: facts.scanDate.toString()),
            "scandatum" to facts.scanDate.toString(),
            "absender" to facts.sender?.let { token(it) },
            "typ" to facts.docType.fileToken,
            "typordner" to facts.docType.folder,
            "rechnungsnr" to facts.invoiceNumber?.let { token(it) },
            "nr" to facts.counter.toString().padStart(3, '0'),
            "text" to facts.customText?.let { token(it) },
            "jahr" to effectiveDate.year.toString(),
            "monat" to effectiveDate.monthValue.toString().padStart(2, '0'),
        )
        val raw = PLACEHOLDER.replace(template) { m ->
            values[m.groupValues[1].lowercase()].orEmpty()
        }
        return collapseSeparators(raw)
    }

    /** Vollständiger, bereinigter Dateiname mit Endung; nie leer. */
    fun fileName(template: String, facts: NamingFacts, extension: String = "pdf"): String {
        var base = sanitize(render(template, facts))
        if (base.isBlank()) base = "Scan_${facts.scanDate}_${facts.counter.toString().padStart(3, '0')}"
        return "${base.take(MAX_BASE)}.$extension"
    }

    /** Bereinigt einen vom Nutzer eingegebenen Namen (ohne Endung). */
    fun sanitize(name: String): String {
        var s = name.trim()
        if (transliterate) s = transliterate(s)
        s = s.replace(ILLEGAL, "")
            .replace(Regex("""\s+"""), "-")
            .replace(Regex("""-{2,}"""), "-")
        s = collapseSeparators(s).trim('.', ' ', '-', '_')
        if (s.uppercase() in RESERVED) s = "_$s"
        return s
    }

    private fun token(value: String): String = sanitize(value.replace("_", "-"))

    private fun collapseSeparators(s: String): String = s
        .replace(Regex("""([_\-.])[_\-.]+"""), "$1")
        .trim('_', '-', ' ')

    companion object {
        const val DEFAULT_TEMPLATE = "{Datum}_{Absender}_{Typ}"
        const val MAX_BASE = 120
        private val PLACEHOLDER = Regex("""\{([A-Za-zÄÖÜäöü]+)\}""")
        private val ILLEGAL = Regex("""[\\/:*?"<>|\u0000-\u001F\u007F]""")
        private val RESERVED = setOf(
            "CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3", "COM4", "LPT1", "LPT2", "LPT3",
        )

        fun transliterate(s: String): String = buildString {
            for (c in s) when (c) {
                'ä' -> append("ae"); 'ö' -> append("oe"); 'ü' -> append("ue")
                'Ä' -> append("Ae"); 'Ö' -> append("Oe"); 'Ü' -> append("Ue")
                'ß' -> append("ss")
                'é', 'è', 'ê' -> append('e'); 'á', 'à', 'â' -> append('a'); 'ó', 'ò', 'ô' -> append('o')
                '&' -> append("und")
                else -> append(c)
            }
        }

        /**
         * Hängt _2, _3 … an, solange [exists] true liefert. Endung bleibt erhalten.
         * Verhindert versehentliches Überschreiben lokal wie auf dem Ziel.
         */
        fun unique(fileName: String, exists: (String) -> Boolean): String {
            if (!exists(fileName)) return fileName
            val dot = fileName.lastIndexOf('.')
            val base = if (dot > 0) fileName.substring(0, dot) else fileName
            val ext = if (dot > 0) fileName.substring(dot) else ""
            var i = 2
            while (true) {
                val candidate = "${base}_$i$ext"
                if (!exists(candidate)) return candidate
                i++
                require(i < 10_000) { "Kein freier Dateiname gefunden" }
            }
        }
    }
}

/** Dynamische Zielpfade für NAS, z. B. "Dokumente/{Typordner}/{Jahr}/". */
object PathTemplate {
    fun render(template: String, facts: NamingFacts, namer: FileNamer = FileNamer()): String {
        val segments = template.replace('\\', '/').split('/')
            .map { seg -> namer.sanitize(namer.render(seg, facts)) }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
        return segments.joinToString("/")
    }
}
