package de.scanvault.core.extraction

import de.scanvault.core.model.DocType

data class Classification(val type: DocType, val confidence: Float, val scores: Map<DocType, Int>)

/**
 * Regelbasierter Klassifizierer: gewichtete Schlüsselwörter je Dokumententyp.
 * Bewusst einfach und nachvollziehbar; kein Modell, keine Cloud.
 */
class DocumentClassifier(
    private val keywords: Map<DocType, List<Pair<String, Int>>> = DEFAULT_KEYWORDS,
    private val minScore: Int = 4,
) {
    fun classify(text: String): Classification {
        val lower = text.lowercase()
        val scores = keywords.mapValues { (_, kws) ->
            kws.sumOf { (kw, w) -> w * occurrences(lower, kw).coerceAtMost(2) }
        }
        val sorted = scores.entries.sortedByDescending { it.value }
        val best = sorted.firstOrNull()
        if (best == null || best.value < minScore) {
            return Classification(DocType.SONSTIGES, 0.3f, scores)
        }
        val second = sorted.getOrNull(1)?.value ?: 0
        // Abstand zum Zweitplatzierten und absolute Stärke bestimmen die Konfidenz
        val margin = (best.value - second).toFloat() / best.value
        val strength = (best.value / 12f).coerceAtMost(1f)
        val conf = (0.35f + 0.4f * margin + 0.25f * strength).coerceIn(0f, 0.98f)
        return Classification(best.key, conf, scores)
    }

    private fun occurrences(text: String, kw: String): Int {
        var count = 0
        var idx = text.indexOf(kw)
        while (idx >= 0) {
            count++
            idx = text.indexOf(kw, idx + kw.length)
        }
        return count
    }

    companion object {
        val DEFAULT_KEYWORDS: Map<DocType, List<Pair<String, Int>>> = mapOf(
            DocType.RECHNUNG to listOf(
                "rechnung" to 3, "rechnungsnummer" to 3, "rechnungsdatum" to 3, "invoice" to 3,
                "rechnungsbetrag" to 3, "zahlbar bis" to 2, "zahlungsziel" to 2, "umsatzsteuer" to 1,
                "mwst" to 1, "ust-id" to 1, "nettobetrag" to 1, "bankverbindung" to 1, "leistungszeitraum" to 1,
            ),
            DocType.KASSENBELEG to listOf(
                "kassenbon" to 4, "kassenbeleg" to 4, "bon-nr" to 3, "bonnr" to 3, "kasse" to 2,
                "rückgeld" to 3, "gegeben" to 2, "girocard" to 2, "ec-karte" to 2, "kartenzahlung" to 2,
                "tse" to 2, "terminal" to 1, "vielen dank für ihren einkauf" to 4, "summe eur" to 2, "bar " to 1,
                "kundenbeleg" to 2, "händlerbeleg" to 2,
            ),
            DocType.VERTRAG to listOf(
                "vertrag" to 3, "vereinbarung" to 2, "vertragspartner" to 3, "kündigungsfrist" to 2,
                "laufzeit" to 2, "unterschrift" to 1, "mietvertrag" to 5, "arbeitsvertrag" to 5,
                "kaufvertrag" to 5, "vertragsbeginn" to 3, "§" to 1, "zwischen" to 1,
            ),
            DocType.VERSICHERUNG to listOf(
                "versicherung" to 3, "versicherungsschein" to 4, "police" to 3, "versicherungsnehmer" to 4,
                "beitrag" to 1, "schadennummer" to 3, "schadensnummer" to 3, "deckung" to 2, "tarif" to 1,
                "versicherungsbeginn" to 3, "selbstbeteiligung" to 2, "versicherte person" to 3,
            ),
            DocType.KONTOAUSZUG to listOf(
                "kontoauszug" to 6, "kontostand" to 3, "alter saldo" to 4, "neuer saldo" to 4, "saldo" to 2,
                "buchungstag" to 3, "wertstellung" to 3, "umsätze" to 1, "iban" to 1, "auszug nr" to 3,
            ),
            DocType.BEHOERDE to listOf(
                "aktenzeichen" to 3, "bescheid" to 3, "behörde" to 2, "landratsamt" to 4, "stadtverwaltung" to 4,
                "bürgeramt" to 4, "rechtsbehelfsbelehrung" to 5, "amtsgericht" to 3, "gemeinde" to 2,
                "ordnungsamt" to 4, "jobcenter" to 4, "agentur für arbeit" to 4, "familienkasse" to 4,
                "rundfunkbeitrag" to 4, "kfz-steuer" to 1, "kreisverwaltung" to 4, "landkreis" to 2, "landesamt" to 4,
                "bundesamt" to 3, "elterngeld" to 3, "bewilligt" to 2, "ihr antrag" to 1,
            ),
            DocType.STEUER to listOf(
                "finanzamt" to 5, "steuerbescheid" to 5, "steuernummer" to 3, "steuer-id" to 3,
                "einkommensteuer" to 4, "lohnsteuerbescheinigung" to 6, "steuererklärung" to 4,
                "identifikationsnummer" to 2, "lohnsteuer" to 2, "elster" to 3, "veranlagung" to 2,
            ),
            DocType.LIEFERSCHEIN to listOf(
                "lieferschein" to 6, "lieferadresse" to 1, "packstück" to 2, "lieferung" to 1,
                "versanddatum" to 2, "sendungsnummer" to 2, "packliste" to 3, "delivery note" to 5,
            ),
            DocType.GARANTIE to listOf(
                "garantie" to 4, "garantieschein" to 5, "garantiekarte" to 5, "gewährleistung" to 3,
                "warranty" to 4, "seriennummer" to 2, "garantiezeit" to 4,
            ),
            DocType.MEDIZIN to listOf(
                "arztpraxis" to 3, "praxis" to 2, "diagnose" to 4, "befund" to 4, "patient" to 3,
                "krankenkasse" to 2, "rezept" to 2, "arbeitsunfähigkeit" to 5, "klinikum" to 3,
                "krankenhaus" to 3, "dr. med" to 3, "icd" to 3, "therapie" to 2, "überweisungsschein" to 4,
                "goä" to 4, "arztbrief" to 5,
            ),
        )
    }
}
