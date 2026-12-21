package de.scanvault.ui

import android.app.Activity
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import de.scanvault.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

enum class ScanMode { SINGLE, MULTI, BATCH }

/**
 * Bündelt Scanner (ML Kit Document Scanner) und Import.
 * Der Scanner bietet Live-Vorschau, Randerkennung, automatische Auslösung, Perspektivkorrektur,
 * Zuschnitt, Drehen, Filter, Schattenentfernung, Blitz und Seitenzähler. Er läuft vollständig
 * auf dem Gerät; das Modul wird beim ersten Start über Google Play-Dienste geladen.
 */
class ScanActions(
    val startScan: (ScanMode) -> Unit,
    val importFiles: () -> Unit,
    val batchCount: Int,
    val busy: Boolean,
)

@Composable
fun rememberScanActions(container: AppContainer, onOpenDocument: (Long) -> Unit): ScanActions {
    val context = LocalContext.current
    val activity = context as Activity
    val scope = rememberCoroutineScope()
    // rememberSaveable: Stapelmodus übersteht, wenn Android die Activity während des Scannens neu aufbaut.
    var mode by rememberSaveable { mutableStateOf(ScanMode.MULTI) }
    var batchId by rememberSaveable { mutableStateOf<String?>(null) }
    var batchCount by rememberSaveable { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }

    lateinit var launchScanner: (ScanMode) -> Unit

    val scanLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        val result = GmsDocumentScanningResult.fromActivityResultIntent(res.data)
        val uris = result?.pages?.map { it.imageUri }.orEmpty()
        if (res.resultCode != Activity.RESULT_OK || uris.isEmpty()) {
            if (mode == ScanMode.BATCH && batchCount > 0) {
                Toast.makeText(context, "Stapelscan beendet: $batchCount Dokument(e) erfasst", Toast.LENGTH_LONG).show()
            }
            batchId = null; batchCount = 0
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            busy = true
            try {
                val id = container.documents.createFromImages(uris, batchId)
                container.requestProcessing()
                if (mode == ScanMode.BATCH) {
                    batchCount++
                    launchScanner(ScanMode.BATCH) // direkt das nächste Dokument
                } else onOpenDocument(id)
            } catch (e: Exception) {
                Toast.makeText(context, "Speichern fehlgeschlagen: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                busy = false
            }
        }
    }

    launchScanner = { m ->
        mode = m
        if (m == ScanMode.BATCH && batchId == null) { batchId = container.documents.newBatchId(); batchCount = 0 }
        if (m != ScanMode.BATCH) batchId = null
        scope.launch {
            val s = container.settings.current()
            val options = GmsDocumentScannerOptions.Builder()
                .setGalleryImportAllowed(s.scannerGalleryImport)
                .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
                .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
                .apply { if (m == ScanMode.SINGLE) setPageLimit(1) }
                .build()
            GmsDocumentScanning.getClient(options).getStartScanIntent(activity)
                .addOnSuccessListener { scanLauncher.launch(IntentSenderRequest.Builder(it).build()) }
                .addOnFailureListener {
                    Toast.makeText(context, "Scanner nicht verfügbar: ${it.message}. Google Play-Dienste prüfen.", Toast.LENGTH_LONG).show()
                }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            val result = importUris(container, uris)
            val ids = result.ids
            busy = false
            result.message()?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
            if (ids.size == 1) onOpenDocument(ids.first())
            else if (ids.isNotEmpty()) Toast.makeText(context, "${ids.size} Dokumente importiert", Toast.LENGTH_SHORT).show()
        }
    }

    return ScanActions(
        startScan = { launchScanner(it) },
        importFiles = { importLauncher.launch(arrayOf("image/*", "application/pdf")) },
        batchCount = batchCount,
        busy = busy,
    )
}

/** Bilder werden zu einem gemeinsamen Dokument, jedes PDF wird ein eigenes Dokument. */
data class ImportResult(val ids: List<Long>, val failed: Int) {
    fun message(): String? = when {
        failed == 0 -> null
        ids.isEmpty() -> "Datei konnte nicht gelesen werden (keine Berechtigung oder beschädigt)"
        else -> "$failed Datei(en) konnten nicht gelesen werden"
    }
}

/** Importiert Bilder (gemeinsam als ein Dokument) und PDFs (je ein Dokument). Unlesbare Dateien werden übersprungen, nie ein Absturz. */
suspend fun importUris(container: AppContainer, uris: List<Uri>): ImportResult {
    val repo = container.documents
    val (pdfs, images) = uris.partition { repo.isPdf(it) }
    val ids = mutableListOf<Long>()
    var failed = 0
    if (images.isNotEmpty()) {
        val readable = images.filter { uri ->
            runCatching { container.context.contentResolver.openInputStream(uri)?.use { it.read() >= 0 } == true }.getOrDefault(false)
        }
        failed += images.size - readable.size
        if (readable.isNotEmpty()) runCatching { repo.createFromImages(readable) }.onSuccess { ids += it }.onFailure { failed += readable.size }
    }
    pdfs.forEach { uri -> runCatching { repo.createFromPdf(uri) }.onSuccess { ids += it }.onFailure { failed++ } }
    if (ids.isNotEmpty()) container.requestProcessing()
    return ImportResult(ids, failed)
}

/** Scanner, dessen Ergebnis direkt an einen Callback geht (Seiten hinzufügen / ersetzen). */
@Composable
fun rememberPageScanner(onResult: (List<Uri>) -> Unit): (pageLimit: Int?) -> Unit {
    val context = LocalContext.current
    val activity = context as Activity
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val uris = GmsDocumentScanningResult.fromActivityResultIntent(res.data)?.pages?.map { it.imageUri }.orEmpty()
        if (uris.isNotEmpty()) onResult(uris)
    }
    return { limit ->
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .apply { if (limit != null) setPageLimit(limit) }
            .build()
        GmsDocumentScanning.getClient(options).getStartScanIntent(activity)
            .addOnSuccessListener { launcher.launch(IntentSenderRequest.Builder(it).build()) }
            .addOnFailureListener { Toast.makeText(context, "Scanner nicht verfügbar: ${it.message}", Toast.LENGTH_LONG).show() }
    }
}
