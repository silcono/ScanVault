package de.scanvault.core.extraction

/**
 * Erkennt den Absender: zuerst über eine Liste bekannter Firmen/Institutionen,
 * dann über Rechtsformen (GmbH, AG …) bzw. Behördenbezeichnungen im Briefkopf.
 * Gibt nichts zurück, wenn nichts Belastbares gefunden wird.
 */
object SenderDetector {

    private data class Known(val pattern: Regex, val name: String)

    private fun k(regex: String, name: String) = Known(Regex("""(?i)(?<![\p{L}\d])(?:$regex)(?![\p{L}\d])"""), name)

    private val KNOWN = listOf(
        k("amazon(?:\\.de|\\s+eu)?", "Amazon"), k("rewe", "REWE"), k("aldi(?:\\s+(?:süd|nord))?", "ALDI"),
        k("lidl", "Lidl"), k("edeka", "EDEKA"), k("penny", "Penny"), k("netto marken-discount|netto-online|netto city", "Netto"),
        k("kaufland", "Kaufland"), k("rossmann", "Rossmann"), k("dm-drogerie markt|dm drogerie", "dm"),
        k("ikea", "IKEA"), k("mediamarkt|media markt", "MediaMarkt"), k("saturn", "Saturn"),
        k("otto\\s*\\(gmbh|otto\\.de", "OTTO"), k("zalando", "Zalando"), k("paypal", "PayPal"),
        k("allianz", "Allianz"), k("huk[- ]coburg|huk24", "HUK-COBURG"), k("axa", "AXA"), k("ergo versicherung|ergo group|ergo vorsorge", "ERGO"),
        k("generali", "Generali"), k("devk", "DEVK"), k("r\\+v versicherung|r\\+v", "R+V"),
        k("debeka", "Debeka"), k("signal iduna", "SIGNAL IDUNA"), k("adac", "ADAC"),
        k("telekom", "Telekom"), k("vodafone", "Vodafone"), k("telefónica|telefonica|o2", "O2"),
        k("1&1|1und1", "1&1"), k("congstar", "congstar"),
        k("sparkasse", "Sparkasse"), k("volksbank|raiffeisenbank", "Volksbank"), k("ing-diba|ing bank|ing deutschland", "ING"),
        k("dkb|deutsche kreditbank", "DKB"), k("commerzbank", "Commerzbank"), k("deutsche bank", "Deutsche Bank"),
        k("postbank", "Postbank"), k("comdirect", "comdirect"), k("n26", "N26"), k("trade republic", "Trade Republic"),
        k("deutsche bahn|db fernverkehr", "Deutsche Bahn"), k("deutsche post|dhl", "Deutsche Post"),
        k("vattenfall", "Vattenfall"), k("e\\.on|eon energie", "EON"), k("enbw", "EnBW"), k("stadtwerke", "Stadtwerke"),
        k("aok", "AOK"), k("techniker krankenkasse", "TK"), k("barmer", "Barmer"), k("dak[- ]gesundheit|dak", "DAK"),
        k("ikk", "IKK"), k("apple(?!\\s*pay)", "Apple"), k("google(?!\\s*pay)", "Google"), k("microsoft", "Microsoft"),
        k("netflix", "Netflix"), k("spotify", "Spotify"), k("shell station|shell deutschland", "Shell"), k("aral", "Aral"),
        k("hornbach", "Hornbach"), k("obi baumarkt|obi markt", "OBI"), k("bauhaus", "Bauhaus"), k("tchibo", "Tchibo"),
        k("deutsche rentenversicherung|drv bund", "Deutsche Rentenversicherung"),
        k("knappschaft[- ]bahn[- ]see|knappschaft", "Knappschaft"), k("bundeszentralamt für steuern", "Bundeszentralamt für Steuern"),
        k("check24", "CHECK24"), k("ugreen", "UGREEN"), k("beitragsservice", "ARD ZDF Beitragsservice"),
    )

    private val LEGAL_FORM = Regex(
        """^([\p{L}\d&.,'\- ]{2,60}?)\s+(GmbH\s*&\s*Co\.?\s*KG|GmbH|AG|SE|KGaA|KG|OHG|mbH|UG(?:\s*\(haftungsbeschränkt\))?|e\.\s?V\.|eG|GbR|Ltd\.?|Inc\.?|S\.à\s?r\.l\.|B\.V\.)\b"""
    )
    private val AUTHORITY = Regex(
        """(?i)^((?:Finanzamt|Landratsamt|Landkreis|Landesamt|Bundesamt|Bezirksregierung|Regierungspräsidium|Stadt|Gemeinde|Amtsgericht|Bundesagentur|Agentur für Arbeit|Jobcenter|Familienkasse|Bezirksamt|Kreisverwaltung|Stadtverwaltung)\s+[\p{L}\-. ]{2,40})"""
    )

    /**
     * Frankier- und Versandvermerke über dem Adressfeld (z. B. „Deutsche Post 🡇 Entgelt bezahlt“,
     * „DV 01.25 Deutsche Post“, Frankit, Dialogpost). Sie nennen den Zusteller, nicht den Absender,
     * und werden für die Erkennung ignoriert.
     */
    private val POSTAGE = Regex(
        """(?i)entgelt\s+bezahlt|frankit|postvertriebsst|premiumadress|dialogpost|infopost|werbeantwort|""" +
            """(?<![\p{L}\d])DV\s*\d{1,2}\.\d{2}|^[^\p{L}]*deutsche\s+post[^\p{L}]*$"""
    )

    private val CARRIER = Regex("""(?i)deutsche\s+post(?:\s+ag)?|dhl""")

    /**
     * Banken stehen in fast jedem Brief in der Bankverbindung (Fußzeile, „IBAN …“). Als Absender
     * zählen sie deshalb nur im Briefkopf und nicht in Zeilen mit Kontodaten.
     */
    private val BANKS = setOf("Sparkasse", "Volksbank", "ING", "DKB", "Commerzbank", "Deutsche Bank", "Postbank", "comdirect", "N26")
    private val BANK_CONTEXT = Regex("""(?i)iban|\bbic\b|swift|\bblz\b|bankverbindung|kontonummer|gläubiger""")

    /** @return Absendername und Konfidenz, oder `null`. */
    fun detect(allLines: List<String>): Pair<String, Float>? {
        // Nur den Zustellernamen aus Frankierzeilen entfernen – dieselbe Zeile kann die Rücksendeadresse des Absenders enthalten.
        val lines = allLines.map { if (POSTAGE.containsMatchIn(it)) it.replace(CARRIER, " ") else it }
        val head = lines.take(20)
        // 1. Bekannte Namen: frühestes Vorkommen im Briefkopf gewinnt (Banken nicht aus Kontodaten-Zeilen)
        // Bankverbindungen stehen oft als Liste („Gläubiger-ID / Sparkasse … / IBAN …“), daher ±3 Zeilen Umfeld
        val bankCtx = lines.indices.filter { BANK_CONTEXT.containsMatchIn(lines[it]) }
        val text = head.joinToString("\n")
        val textNoBankCtx = head.withIndex().joinToString("\n") { (i, l) -> if (bankCtx.any { kotlin.math.abs(it - i) <= 3 }) " ".repeat(l.length) else l } // gleiche Länge → Positionen vergleichbar
        KNOWN.mapNotNull { kn -> kn.pattern.find(if (kn.name in BANKS) textNoBankCtx else text)?.let { it.range.first to kn.name } }
            .minByOrNull { it.first }
            ?.let { return it.second to 0.85f }

        // 2. Behörden
        head.firstNotNullOfOrNull { AUTHORITY.find(it)?.groupValues?.get(1)?.trim() }
            ?.let { return clean(it) to 0.75f }

        // 3. Rechtsformen im Briefkopf (nicht die Empfängeradresse – die steht meist ohne Rechtsform)
        head.firstNotNullOfOrNull { LEGAL_FORM.find(it.trim())?.groupValues?.get(1)?.trim() }
            ?.takeIf { it.any(Char::isLetter) }
            ?.let { return clean(it) to 0.65f }

        // 4. Behörde irgendwo im Dokument (OCR liest den Briefkopf oft in anderer Reihenfolge)
        lines.firstNotNullOfOrNull { AUTHORITY.find(it)?.groupValues?.get(1)?.trim() }
            ?.let { return clean(it) to 0.55f }

        // 5. Im ganzen Dokument nach bekannten Namen suchen (z. B. Fußzeile), ohne Banken
        val all = lines.joinToString("\n")
        KNOWN.filter { it.name !in BANKS }.firstNotNullOfOrNull { kn -> kn.pattern.find(all)?.let { kn.name } }
            ?.let { return it to 0.5f }
        return null
    }

    /** Rücksendezeile („Behörde · Straße 1 · PLZ Ort“) kürzen, Straße abschneiden, GROSSSCHRIFT glätten. */
    private fun clean(s: String): String {
        var v = s.split('•', '·', '|', ',').first()
        v = v.replace(Regex("""\s+"""), " ").trim(' ', ',', '-', '.')
        // Straße nur abschneiden, wenn danach noch Behörde + Ort übrig bleiben
        v.replace(STREET_TAIL, "").trim(' ', ',', '-', '.').takeIf { it.split(' ').size >= 2 }?.let { v = it }
        if (v.none { it.isLowerCase() }) v = v.lowercase().split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.titlecase() } }
        return v.take(50)
    }

    private val STREET_TAIL = Regex("""(?i)\s+\S*(?:str\.?|straße|strasse|platz|weg|allee|ring|gasse|damm)$""")
}
