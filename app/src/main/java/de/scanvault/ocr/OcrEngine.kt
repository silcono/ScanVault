package de.scanvault.ocr

import android.graphics.Bitmap
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Eine erkannte Textzeile mit Box, normiert auf 0..1 bezogen auf das bearbeitete Seitenbild. */
@Serializable
data class OcrLine(val text: String, val l: Float, val t: Float, val r: Float, val b: Float)

data class OcrPage(val text: String, val lines: List<OcrLine>)

interface TextRecognizerEngine {
    suspend fun recognize(bitmap: Bitmap): OcrPage
    suspend fun barcodes(bitmap: Bitmap): List<String>
}

/**
 * ML Kit Text Recognition (lateinische Schrift → Deutsch und Englisch) mit gebündeltem Modell:
 * läuft vollständig offline, nichts verlässt das Gerät.
 */
class MlKitOcrEngine : TextRecognizerEngine {
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val barcodeScanner by lazy { BarcodeScanning.getClient() }

    override suspend fun recognize(bitmap: Bitmap): OcrPage {
        val result = recognizer.process(InputImage.fromBitmap(bitmap, 0)).await()
        val w = bitmap.width.toFloat(); val h = bitmap.height.toFloat()
        val lines = result.textBlocks.flatMap { it.lines }.mapNotNull { line ->
            val box = line.boundingBox ?: return@mapNotNull null
            OcrLine(line.text, box.left / w, box.top / h, box.right / w, box.bottom / h)
        }
        return OcrPage(result.text, lines)
    }

    override suspend fun barcodes(bitmap: Bitmap): List<String> =
        barcodeScanner.process(InputImage.fromBitmap(bitmap, 0)).await().mapNotNull { it.rawValue }
}

object OcrJson {
    private val json = Json { ignoreUnknownKeys = true }
    fun encode(lines: List<OcrLine>): String = json.encodeToString(lines)
    fun decode(s: String): List<OcrLine> = runCatching { json.decodeFromString<List<OcrLine>>(s) }.getOrDefault(emptyList())
}
