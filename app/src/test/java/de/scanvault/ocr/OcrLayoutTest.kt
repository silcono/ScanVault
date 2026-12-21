package de.scanvault.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrLayoutTest {

    private fun l(text: String, l: Float, t: Float, r: Float) = OcrLine(text, l, t, r, t + 0.02f)

    @Test fun `Werte werden hinter die Beschriftung links daneben gehaengt`() {
        // So liefert ML Kit eine Tabelle: erst alle Beschriftungen, dann alle Werte
        val lines = listOf(
            l("Grundpreis", 0.1f, 0.50f, 0.25f),
            l("Gesamtbetrag", 0.1f, 0.55f, 0.28f),
            l("12,50 EUR", 0.6f, 0.501f, 0.75f),
            l("109,22 EUR", 0.6f, 0.549f, 0.76f),
        )
        assertEquals("Grundpreis 12,50 EUR\nGesamtbetrag 109,22 EUR", OcrLayout.readingText(lines))
    }

    @Test fun `Textspalten bleiben getrennt`() {
        val lines = listOf(
            l("Max Mustermann", 0.1f, 0.2f, 0.35f),
            l("Datum: 03.12.2026", 0.6f, 0.2f, 0.85f),
        )
        assertEquals("Max Mustermann\nDatum: 03.12.2026", OcrLayout.readingText(lines))
    }

    @Test fun `Wert ohne Partner auf gleicher Hoehe bleibt eigene Zeile`() {
        val lines = listOf(l("Summe", 0.1f, 0.2f, 0.25f), l("99,00 €", 0.6f, 0.4f, 0.7f))
        assertEquals("Summe\n99,00 €", OcrLayout.readingText(lines))
    }

    @Test fun `Wertzeilen erkennen`() {
        listOf("12,50 EUR", "€ 1.234,56", "19 %", "4711", "-3,00 €").forEach { assertTrue(it, OcrLayout.isValue(it)) }
        listOf("Summe 12,50", "Datum: 03.12.2026", "EUR", "Seite 1").forEach { assertFalse(it, OcrLayout.isValue(it)) }
    }
}
