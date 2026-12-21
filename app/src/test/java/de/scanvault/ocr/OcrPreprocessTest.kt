package de.scanvault.ocr

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrPreprocessTest {

    @Test fun `flaues Bild wird auf vollen Bereich gespreizt`() {
        // Grauer Text (90) auf grauem Papier (190)
        val img = IntArray(1000) { if (it % 10 == 0) 90 else 190 }
        val out = OcrPreprocess.autoLevels(img)
        assertEquals(0, out.min())
        assertEquals(255, out.max())
    }

    @Test fun `fast leere Seite bleibt unveraendert`() {
        val img = IntArray(1000) { 200 + it % 20 }
        assertArrayEquals(img, OcrPreprocess.autoLevels(img))
    }

    @Test fun `Schaerfen erhoeht Kantenkontrast und bleibt im Wertebereich`() {
        val w = 9; val h = 9
        // senkrechte Kante: links dunkel, rechts hell
        val img = IntArray(w * h) { if (it % w < 4) 60 else 200 }
        val out = OcrPreprocess.sharpen(img, w, h)
        val row = 4 * w
        assertTrue(out[row + 3] < 60)   // dunkle Seite der Kante wird dunkler
        assertTrue(out[row + 4] > 200)  // helle Seite heller
        assertEquals(60, out[row + 0])  // flache Fläche unverändert
        assertTrue(out.all { it in 0..255 })
    }
}
