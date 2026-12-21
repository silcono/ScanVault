package de.scanvault.core

import de.scanvault.core.extraction.DocumentClassifier
import de.scanvault.core.extraction.Extraction
import de.scanvault.core.extraction.TextAnalyzer
import de.scanvault.core.model.DocType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

class TextAnalyzerTest {

    private val analyzer = TextAnalyzer(today = { LocalDate.of(2026, 12, 17) })

    private val amazonInvoice = """
        Amazon EU S.à r.l., Niederlassung Deutschland
        Marcel-Breuer-Str. 12, 80807 München
        Max Mustermann
        Musterweg 1
        12345 Musterstadt
        Rechnung
        Rechnungsnummer: DE6A1B2C3D
        Rechnungsdatum: 15.12.2026
        Bestellnummer: 302-1234567-7654321
        Lieferdatum: 18.12.2026
        Zwischensumme 84,03 €
        USt. 19% 15,96 €
        Gesamtbetrag 99,99 €
        Zahlbar bis 29.12.2026
    """.trimIndent()

    @Test fun `erkennt Rechnung von Amazon vollstaendig`() {
        val e = analyzer.analyze(amazonInvoice)
        assertEquals(DocType.RECHNUNG, e.docType)
        assertEquals("Amazon", e.sender)
        assertEquals(LocalDate.of(2026, 12, 15), e.documentDate)
        assertEquals("DE6A1B2C3D", e.invoiceNumber)
        assertEquals("302-1234567-7654321", e.orderNumber)
        assertEquals(BigDecimal("99.99"), e.amount)
        assertFalse(Extraction.F_DATE in e.uncertain)
    }

    @Test fun `Kassenbeleg REWE`() {
        val text = """
            REWE Markt GmbH
            Musterstraße 5
            Kassenbon
            BANANEN 1,99
            MILCH 1,15
            SUMME EUR 3,14
            Gegeben girocard 3,14
            Bon-Nr. 4711
            17.12.26 14:33
            Vielen Dank für Ihren Einkauf
        """.trimIndent()
        val e = analyzer.analyze(text)
        assertEquals(DocType.KASSENBELEG, e.docType)
        assertEquals("REWE", e.sender)
        assertEquals(LocalDate.of(2026, 12, 17), e.documentDate)
        assertEquals(BigDecimal("3.14"), e.amount)
    }

    @Test fun `Versicherungsschein mit Vertragsnummer`() {
        val text = """
            Allianz Versicherungs-AG
            Versicherungsschein
            Versicherungsnehmer: Max Mustermann
            Versicherungsschein-Nr. AS-123/456789
            Kundennummer: 987654
            Versicherungsbeginn 01.01.2027
            München, 3. Dezember 2026
            Ihr Beitrag beträgt 12,50 EUR monatlich
        """.trimIndent()
        val e = analyzer.analyze(text)
        assertEquals(DocType.VERSICHERUNG, e.docType)
        assertEquals("Allianz", e.sender)
        assertEquals("AS-123/456789", e.contractNumber)
        assertEquals("987654", e.customerNumber)
        assertEquals(LocalDate.of(2026, 12, 3), e.documentDate)
    }

    @Test fun `Finanzamt wird als Steuer erkannt, Behoerde als Absender`() {
        val text = """
            Finanzamt Musterstadt
            Steuernummer 123/456/78901
            Bescheid für 2025 über Einkommensteuer
            Datum: 01.12.2026
            Rechtsbehelfsbelehrung
        """.trimIndent()
        val e = analyzer.analyze(text)
        assertEquals(DocType.STEUER, e.docType)
        assertEquals("Finanzamt Musterstadt", e.sender)
        assertEquals(LocalDate.of(2026, 12, 1), e.documentDate)
    }

    @Test fun `unbekannter Text erfindet nichts`() {
        val e = analyzer.analyze("Liebe Grüße aus dem Urlaub\nbis bald")
        assertNull(e.documentDate)
        assertNull(e.sender)
        assertNull(e.amount)
        assertNull(e.invoiceNumber)
        assertEquals(DocType.SONSTIGES, e.docType)
        assertTrue(e.needsReview)
    }

    @Test fun `Datumsformate deutsch und englisch`() {
        assertEquals(listOf(LocalDate.of(2026, 3, 5)), analyzer.parseDates("am 5. März 2026"))
        assertEquals(listOf(LocalDate.of(2026, 3, 5)), analyzer.parseDates("March 5, 2026"))
        assertEquals(listOf(LocalDate.of(2026, 3, 5)), analyzer.parseDates("2026-03-05"))
        assertEquals(listOf(LocalDate.of(2026, 3, 5)), analyzer.parseDates("05.03.2026"))
        assertEquals(emptyList<LocalDate>(), analyzer.parseDates("31.02.2026"))
    }

    @Test fun `Faelligkeitsdatum wird nicht als Dokumentdatum genommen`() {
        val e = analyzer.analyze("Rechnung\nZahlbar bis 20.01.2027\nRechnungsdatum 02.01.2027")
        assertEquals(LocalDate.of(2027, 1, 2), e.documentDate)
    }

    @Test fun `Bescheid - Ort und Datum schlagen Antragsdatum, Bank in Fusszeile ist kein Absender`() {
        // OCR-Reihenfolge wie bei einem echten Bescheid (Namen und Zahlen ersetzt)
        val text = """
            Kreisvervwaltung Musterhausen Marktplatz 1 • 12345 Musterhausen
            Herrn
            Max Mustermann
            Ihr Antrag auf Elterngeld vom 04.02.2025
            Sehr geehrter Herr Mustermann,
            Sie erhalten folgendes Elterngeld:
            Gläubiger-ID:
            Sparkasse Musterhausen
            IBAN: DE00 0000 0000 0000 0000 00
            KREISVERWALTUNG MUSTERHAUSEN
            Aktenzeichen: 21.ABC001 000000
            Musterhausen, den 10.04.2025
        """.trimIndent()
        val e = analyzer.analyze(text)
        assertEquals(LocalDate.of(2025, 4, 10), e.documentDate)
        assertEquals("Kreisverwaltung Musterhausen", e.sender)
        assertEquals(DocType.BEHOERDE, e.docType)
    }

    @Test fun `Betraege mit Tausendertrennzeichen`() {
        assertEquals(listOf(BigDecimal("1234.56")), analyzer.amountsIn("Summe 1.234,56 €"))
        assertEquals(listOf(BigDecimal("1234.56")), analyzer.amountsIn("Total 1,234.56"))
    }

    @Test fun `Klassifizierer liefert niedrige Konfidenz bei Mischtexten`() {
        val c = DocumentClassifier().classify("Rechnung Vertrag")
        assertTrue(c.confidence < 0.6f)
    }
}
