package de.scanvault.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrCorrectorTest {

    @Test fun `Zahlen-Woerter werden korrigiert`() {
        assertEquals("10,50", OcrCorrector.fixToken("1O,5O"))
        assertEquals("31.12.2026", OcrCorrector.fixToken("3l.12.2O26"))
        assertEquals("2024-001", OcrCorrector.fixToken("2O24-OO1"))
        assertEquals("12,00€", OcrCorrector.fixToken("12,OO€"))
        assertEquals("(100)", OcrCorrector.fixToken("(1O0)"))
    }

    @Test fun `normale Woerter und Mischformen bleiben unveraendert`() {
        listOf("Ol", "IO", "Kosten", "O2", "o2", "RE-2O24", "l", "Nr.", "S1", "1O0l0OIl", "€").forEach {
            assertEquals(it, OcrCorrector.fixToken(it))
        }
    }

    @Test fun `IBAN-Pruefsumme`() {
        assertTrue(OcrCorrector.ibanValid("DE89370400440532013000"))
        assertTrue(OcrCorrector.ibanValid("AT611904300234573201"))
        assertFalse(OcrCorrector.ibanValid("DE89370400440532013001"))
    }

    @Test fun `ungueltige IBAN wird als unsicher markiert, gueltige nicht`() {
        fun line(vararg w: String) = OcrLine(w.joinToString(" "), 0f, 0f, 1f, 0.1f, 0.95f,
            w.mapIndexed { i, s -> OcrWord(s, i * 0.1f, 0f, i * 0.1f + 0.09f, 0.1f, 0.95f) })

        val ok = OcrCorrector.correctLine(line("IBAN:", "DE89", "3704", "0044", "0532", "0130", "00"))
        assertTrue(ok.words.all { it.c > OcrCorrector.UNCERTAIN_BELOW })

        val bad = OcrCorrector.correctLine(line("IBAN:", "DE89", "3704", "0044", "0532", "0130", "01", "BIC"))
        assertEquals(0.95f, bad.words.first().c) // "IBAN:" selbst bleibt sicher
        assertEquals(0.95f, bad.words.last().c)  // "BIC" auch
        assertTrue(bad.words.subList(1, 7).all { it.c == 0f })
        assertEquals(0f, bad.c)
    }

    @Test fun `korrigierte IBAN mit O statt 0 ist danach gueltig`() {
        val words = listOf("DE89", "37O4", "OO44", "0532", "0130", "00")
        val l = OcrLine(words.joinToString(" "), 0f, 0f, 1f, 0.1f, 0.9f, words.map { OcrWord(it, 0f, 0f, 0.1f, 0.1f, 0.9f) })
        val r = OcrCorrector.correctLine(l)
        assertEquals("DE89 3704 0044 0532 0130 00", r.text)
        assertEquals(0.9f, r.c)
    }

    @Test fun `Anzeige-Stuecke markieren nur unsichere Woerter`() {
        val p1 = listOf(
            OcrLine("Summe 12,5O", 0f, 0f, 1f, .1f, .7f, listOf(OcrWord("Summe", 0f, 0f, .1f, .1f, .9f), OcrWord("12,5O", 0f, 0f, .1f, .1f, .3f))),
            OcrLine("Alt", 0f, 0f, 1f, .1f),
        )
        val p2 = listOf(OcrLine("x", 0f, 0f, 1f, .1f, -1f, listOf(OcrWord("x", 0f, 0f, .1f, .1f, -1f))))
        val segs = OcrCorrector.segments(listOf(p1, emptyList(), p2))
        assertEquals("Summe 12,5O\nAlt\n\nx", segs.joinToString("") { it.text })
        assertEquals(listOf("12,5O"), segs.filter { it.uncertain }.map { it.text })
    }

    @Test fun `zusammenhaengende unsichere Woerter bilden eine Stelle`() {
        val ws = listOf("IBAN:" to .9f, "DE89" to 0f, "3704" to 0f, "01" to 0f, "ok" to .9f)
        val l = OcrLine("", 0f, 0f, 1f, .1f, 0f, ws.map { (t, c) -> OcrWord(t, 0f, 0f, .1f, .1f, c) })
        val unsure = OcrCorrector.segments(listOf(listOf(l))).filter { it.uncertain }
        assertEquals(listOf("DE89 3704 01"), unsure.map { it.text })
    }

    @Test fun `IBAN mit S statt 5 und B statt 8 wird repariert, wenn die Pruefsumme stimmt`() {
        val words = listOf("IBAN:", "DEB9", "3704", "0044", "0S32", "0130", "00")
        val l = OcrLine("", 0f, 0f, 1f, 0.1f, 0.9f, words.map { OcrWord(it, 0f, 0f, 0.1f, 0.1f, 0.9f) })
        val r = OcrCorrector.correctLine(l)
        assertEquals("IBAN: DE89 3704 0044 0532 0130 00", r.text)
        assertEquals(listOf("IBAN:", "DE89", "3704", "0044", "0532", "0130", "00"), r.words.map { it.text })
        assertTrue(r.words.all { it.c == 0.9f })
        // Ohne Wortdaten genauso
        assertEquals("IBAN: DE89 3704 0044 0532 0130 00", OcrCorrector.correctLine(OcrLine("IBAN: DE89 37O4 0044 0S32 0130 00", 0f, 0f, 1f, .1f)).text)
    }

    @Test fun `Glaeubiger-ID mit Buchstaben wird nicht angefasst`() {
        val r = OcrCorrector.correctLine(OcrLine("DE9OZZZ00000012345", 0f, 0f, 1f, .1f))
        assertEquals("DE9OZZZ00000012345", r.text)
    }

    @Test fun `alte Zeilen ohne Woerter werden im Text korrigiert`() {
        val r = OcrCorrector.correctLine(OcrLine("Summe 1O,5O €", 0f, 0f, 1f, 0.1f))
        assertEquals("Summe 10,50 €", r.text)
    }
}
