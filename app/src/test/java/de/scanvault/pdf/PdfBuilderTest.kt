package de.scanvault.pdf

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import de.scanvault.ocr.OcrJson
import de.scanvault.ocr.OcrLine
import de.scanvault.ocr.OcrWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PdfBuilderTest {

    private fun jpeg(w: Int, h: Int): ByteArray {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics(); g.color = java.awt.Color.WHITE; g.fillRect(0, 0, w, h); g.dispose()
        return ByteArrayOutputStream().also { ImageIO.write(img, "jpg", it) }.toByteArray()
    }

    @Test fun `OCR-Text ist als durchsuchbare Textebene im PDF gespeichert`() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val out = File(ctx.cacheDir, "test.pdf")
        val lines = listOf(
            OcrLine("Rechnung Nr. 4711", 0.1f, 0.1f, 0.6f, 0.14f),
            OcrLine("Gesamtbetrag 99,99 € – Müller & Söhne", 0.1f, 0.5f, 0.9f, 0.54f),
        )
        PdfBuilder(ctx).build(
            listOf(PdfPageInput(jpeg(600, 840), 600, 840, lines), PdfPageInput(jpeg(840, 600), 840, 600, listOf(OcrLine("Seite zwei", .1f, .1f, .5f, .2f)))),
            PdfMeta("Testrechnung", "Rechnung", "Amazon"),
            out,
        )
        assertTrue(out.length() > 0)
        PDDocument.load(out).use { doc ->
            assertEquals(2, doc.numberOfPages)
            assertEquals("Testrechnung", doc.documentInformation.title)
            val text = PDFTextStripper().getText(doc)
            assertTrue(text, text.contains("Rechnung Nr. 4711"))
            assertTrue(text, text.contains("Gesamtbetrag 99,99 €"))
            assertTrue(text, text.contains("Müller"))
            assertTrue(text, text.contains("Seite zwei"))
            // Querformat-Seite
            val box = doc.getPage(1).mediaBox
            assertTrue(box.width > box.height)
        }
    }

    @Test fun `Wortboxen ergeben eine Textebene mit getrennten Woertern`() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val out = File(ctx.cacheDir, "words.pdf")
        val line = OcrLine(
            "Summe 12,50 €", 0.1f, 0.3f, 0.6f, 0.34f, 0.9f,
            listOf(
                OcrWord("Summe", 0.1f, 0.3f, 0.3f, 0.34f, 0.95f),
                OcrWord("12,50", 0.35f, 0.3f, 0.5f, 0.34f, 0.9f),
                OcrWord("€", 0.52f, 0.3f, 0.6f, 0.34f, 0.8f),
            ),
        )
        PdfBuilder(ctx).build(listOf(PdfPageInput(jpeg(600, 840), 600, 840, listOf(line))), PdfMeta("W"), out)
        PDDocument.load(out).use { doc ->
            val text = PDFTextStripper().getText(doc)
            assertTrue(text, text.contains("Summe 12,50 €"))
        }
    }

    @Test fun `alte OCR-Daten ohne Woerter lassen sich weiter lesen`() {
        val lines = OcrJson.decode("""[{"text":"Alt","l":0.1,"t":0.1,"r":0.2,"b":0.2}]""")
        assertEquals(1, lines.size)
        assertTrue(lines[0].words.isEmpty())
        assertEquals(-1f, lines[0].c)
    }
}
