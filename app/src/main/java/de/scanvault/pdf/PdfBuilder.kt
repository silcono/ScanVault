package de.scanvault.pdf

import android.content.Context
import android.graphics.Bitmap
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import de.scanvault.ocr.OcrLine
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Calendar

/** Eine fertig kodierte Seite: JPEG-Daten + Maße + OCR-Zeilen (normiert). */
class PdfPageInput(
    val jpeg: ByteArray,
    val widthPx: Int,
    val heightPx: Int,
    val lines: List<OcrLine>,
)

data class PdfMeta(val title: String, val subject: String? = null, val keywords: String? = null)

/**
 * Erzeugt durchsuchbare PDFs: Seitenbild als JPEG, darüber unsichtbarer Text (Render-Modus 3)
 * an der Position jeder OCR-Zeile. Der Text ist damit im PDF selbst gespeichert, durchsuchbar
 * und markierbar.
 */
class PdfBuilder(context: Context) {
    init {
        PDFBoxResourceLoader.init(context.applicationContext)
    }

    fun build(pages: List<PdfPageInput>, meta: PdfMeta, target: File) {
        require(pages.isNotEmpty()) { "Keine Seiten" }
        val tmp = File(target.parentFile, target.name + ".tmp")
        PDDocument().use { doc ->
            val font = PDType1Font.HELVETICA
            for (p in pages) addPage(doc, p, font)
            doc.documentInformation.apply {
                title = meta.title
                subject = meta.subject
                keywords = meta.keywords
                creator = "ScanVault"
                producer = "ScanVault (PdfBox-Android)"
                creationDate = Calendar.getInstance()
            }
            tmp.outputStream().use { doc.save(it) }
        }
        check(tmp.renameTo(target) || (target.delete() && tmp.renameTo(target))) { "PDF konnte nicht gespeichert werden" }
    }

    private fun addPage(doc: PDDocument, p: PdfPageInput, font: PDFont) {
        // Längste Kante = A4-Länge (842 pt), die andere proportional
        val longest = maxOf(p.widthPx, p.heightPx).toFloat()
        val scale = 842f / longest
        val pw = p.widthPx * scale
        val ph = p.heightPx * scale
        val page = PDPage(PDRectangle(pw, ph))
        doc.addPage(page)
        val image = PDImageXObject(
            doc, ByteArrayInputStream(p.jpeg), COSName.DCT_DECODE, p.widthPx, p.heightPx, 8,
            // Android kodiert JPEGs immer dreikanalig (YCbCr), daher stets RGB
            PDDeviceRGB.INSTANCE,
        )
        PDPageContentStream(doc, page).use { cs ->
            cs.drawImage(image, 0f, 0f, pw, ph)
            for (line in p.lines) {
                if (line.words.isEmpty()) {
                    drawInvisible(cs, font, line.text, line.l, line.t, line.r, line.b, pw, ph)
                } else {
                    // Wortweise: Markieren und Suchen treffen genauer als mit einer gestreckten Zeile.
                    // Leerzeichen hinter jedem Wort (außer dem letzten), damit Kopieren Wörter trennt.
                    line.words.forEachIndexed { i, wd ->
                        val t = if (i < line.words.lastIndex) wd.text + " " else wd.text
                        drawInvisible(cs, font, t, wd.l, wd.t, wd.r, wd.b, pw, ph, trailingSpace = i < line.words.lastIndex)
                    }
                }
            }
        }
    }

    /** Unsichtbarer Text (Render-Modus 3), horizontal auf die Box gestreckt. */
    private fun drawInvisible(
        cs: PDPageContentStream, font: PDFont, raw: String,
        l: Float, t: Float, r: Float, b: Float, pw: Float, ph: Float, trailingSpace: Boolean = false,
    ) {
        val text = encodable(font, if (trailingSpace) raw.trimStart() else raw.trim())
        if (text.isBlank()) return
        val boxW = (r - l) * pw
        val boxH = (b - t) * ph
        if (boxW <= 1f || boxH <= 1f) return
        val fontSize = (boxH * 0.9f).coerceIn(1f, 200f)
        // Breite ohne angehängtes Leerzeichen messen, damit das Wort selbst die Box füllt
        val textW = font.getStringWidth(text.trimEnd()) / 1000f * fontSize
        if (textW <= 0f) return
        cs.beginText()
        cs.setRenderingMode(RenderingMode.NEITHER)
        cs.setFont(font, fontSize)
        cs.setHorizontalScaling((boxW / textW * 100f).coerceIn(10f, 500f))
        cs.newLineAtOffset(l * pw, ph - t * ph - boxH * 0.8f)
        cs.showText(text)
        cs.endText()
    }

    private val encodableCache = HashMap<Char, Boolean>()

    /** Standard-Font (WinAnsi) enthält Umlaute, ß und €; alles andere wird durch '?' ersetzt. */
    private fun encodable(font: PDFont, s: String): String = buildString {
        for (c in s) {
            val ok = encodableCache.getOrPut(c) { runCatching { font.encode(c.toString()); true }.getOrDefault(false) }
            append(if (ok) c else if (c.isWhitespace()) ' ' else '?')
        }
    }

    companion object {
        fun encodeJpeg(bmp: Bitmap, quality: Int): ByteArray =
            ByteArrayOutputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, quality, it); it.toByteArray() }
    }
}
