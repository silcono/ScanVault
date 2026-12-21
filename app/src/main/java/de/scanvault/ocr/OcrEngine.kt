package de.scanvault.ocr

import android.graphics.Bitmap
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Ein erkanntes Wort mit Box (normiert 0..1) und Konfidenz 0..1 (−1 = unbekannt). */
@Serializable
data class OcrWord(val text: String, val l: Float, val t: Float, val r: Float, val b: Float, val c: Float = -1f)

/**
 * Eine erkannte Textzeile mit Box, normiert auf 0..1 bezogen auf das bearbeitete Seitenbild.
 * [words] ist bei Ergebnissen vor Version 0.1.9 leer (nur Zeilenboxen gespeichert).
 */
@Serializable
data class OcrLine(
    val text: String, val l: Float, val t: Float, val r: Float, val b: Float,
    val c: Float = -1f,
    val words: List<OcrWord> = emptyList(),
)

data class OcrPage(val text: String, val lines: List<OcrLine>)

interface TextRecognizerEngine {
    suspend fun recognize(bitmap: Bitmap): OcrPage
    suspend fun barcodes(bitmap: Bitmap): List<String>
}

/**
 * ML Kit Text Recognition (lateinische Schrift → Deutsch und Englisch) mit gebündeltem Modell:
 * läuft vollständig offline, nichts verlässt das Gerät. Ergebnisse werden wortweise übernommen
 * und mit [OcrCorrector] nachkorrigiert.
 */
class MlKitOcrEngine : TextRecognizerEngine {
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val barcodeScanner by lazy { BarcodeScanning.getClient() }

    override suspend fun recognize(bitmap: Bitmap): OcrPage {
        val result = recognizer.process(InputImage.fromBitmap(bitmap, 0)).await()
        val w = bitmap.width.toFloat(); val h = bitmap.height.toFloat()
        val raw = result.textBlocks.flatMap { it.lines }.mapNotNull { line ->
            val box = line.boundingBox ?: return@mapNotNull null
            val words = line.elements.mapNotNull { e ->
                val eb = e.boundingBox ?: return@mapNotNull null
                OcrWord(e.text, eb.left / w, eb.top / h, eb.right / w, eb.bottom / h, e.confidence)
            }
            OcrLine(line.text, box.left / w, box.top / h, box.right / w, box.bottom / h, line.confidence, words)
        }
        val lines = OcrCorrector.correct(raw)
        return OcrPage(OcrLayout.readingText(lines), lines)
    }

    override suspend fun barcodes(bitmap: Bitmap): List<String> =
        barcodeScanner.process(InputImage.fromBitmap(bitmap, 0)).await().mapNotNull { it.rawValue }
}

object OcrJson {
    private val json = Json { ignoreUnknownKeys = true }
    fun encode(lines: List<OcrLine>): String = json.encodeToString(lines)
    fun decode(s: String): List<OcrLine> = runCatching { json.decodeFromString<List<OcrLine>>(s) }.getOrDefault(emptyList())
}
