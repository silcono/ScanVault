package de.scanvault.core.extraction

import org.junit.Assert.assertEquals
import org.junit.Test

class SenderDetectorTest {
    private fun sender(vararg lines: String) = SenderDetector.detect(lines.toList())?.first

    @Test fun drvLetterWithPostageIsNotDeutschePost() {
        assertEquals("Deutsche Rentenversicherung", sender(
            "Deutsche Post ⬇ Entgelt bezahlt",
            "Deutsche Rentenversicherung Bund · 10704 Berlin",
            "Herrn Max Mustermann", "Musterstr. 1", "12345 Musterstadt",
            "Ihre Renteninformation",
        ))
    }

    @Test fun postageOnOwnLineAndLogoLater() {
        assertEquals("Deutsche Rentenversicherung", sender(
            "DV 01.25 Deutsche Post",
            "Herrn Max Mustermann", "Musterstr. 1", "12345 Musterstadt",
            "Deutsche Rentenversicherung Knappschaft-Bahn-See",
        ))
        assertEquals("Deutsche Rentenversicherung", sender(
            "Deutsche Post", "Herrn Max Mustermann", "Deutsche Rentenversicherung",
        ))
    }

    // Aufbau eines echten Bescheids, Namen und Zahlen ersetzt
    private val bescheid = arrayOf(
        "Herrn", "Max Mustermann", "Musterstr. 1", "12345 Musterdorf",
        "Ihr Antrag auf Elterngeld vom 04.02.2025", "Sehr geehrter Herr Mustermann,",
        "Gläubiger-ID:", "Sparkasse Musterhausen", "VR-Bank Musterland", "Postgiroamt Musterstadt",
        "IBAN: DE00 0000 0000 0000 0000 00",
        "KREISVERWALTUNG MUSTERHAUSEN", "Marktplatz 1",
    )

    @Test fun bankInFooterIsNotTheSender() {
        // Rücksendezeile mit OCR-Fehler „Kreisvervwaltung“ → Behörde wird weiter unten gefunden
        assertEquals("Kreisverwaltung Musterhausen", sender("Kreisvervwaltung Musterhausen Marktplatz 1 • 12345 Musterhausen", *bescheid))
    }

    @Test fun authorityReturnAddressIsShortened() {
        assertEquals("Kreisverwaltung Musterhausen", sender("Kreisverwaltung Musterhausen Marktplatz 1 • 12345 Musterhausen", *bescheid))
        assertEquals("Landkreis Musterhausen", sender("Landkreis Musterhausen · Postfach 12 · 12345 Musterhausen", "Herrn"))
    }

    @Test fun bankLetterStillDetected() {
        assertEquals("Sparkasse", sender("Sparkasse Musterstadt", "Herrn Max Mustermann", "Ihr Kontoauszug"))
        // Bank nur in der Bankverbindung, kein anderer Absender → nichts Belastbares
        assertEquals(null, sender("Herrn Max Mustermann", "Bankverbindung: Sparkasse Musterstadt IBAN DE00"))
    }

    @Test fun realDeutschePostLetterStillDetected() {
        assertEquals("Deutsche Post", sender("Deutsche Post AG", "Charles-de-Gaulle-Str. 20", "53113 Bonn", "Ihre Rechnung"))
        assertEquals("Deutsche Post", sender("DHL Paket GmbH", "Sträßchensweg 10", "Rechnung"))
    }
}
