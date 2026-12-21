package de.scanvault.ui.viewer

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import de.scanvault.AppContainer
import de.scanvault.core.model.TargetType
import de.scanvault.core.model.UploadStatus
import de.scanvault.ui.components.EmptyState
import de.scanvault.ui.components.SubTopBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun ViewerScreen(c: AppContainer, docId: Long, onBack: () -> Unit, onEdit: (Long) -> Unit) {
    val doc by c.db.documents().observe(docId).collectAsState(initial = null)
    val jobs by c.db.jobs().observeForDocument(docId).collectAsState(initial = emptyList())
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pdf = doc?.pdfPath?.let(::File)?.takeIf { it.exists() }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null && pdf != null) scope.launch {
            withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri)?.use { out -> pdf.inputStream().use { it.copyTo(out) } } }
            Toast.makeText(context, "Exportiert", Toast.LENGTH_SHORT).show()
        }
    }

    Scaffold(topBar = {
        SubTopBar(doc?.title?.ifBlank { doc?.fileName } ?: "", onBack) {
            if (pdf != null) {
                IconButton(onClick = { sharePdf(context, c, pdf, doc!!.fileName) }) { Icon(Icons.Filled.Share, "Teilen") }
                TextButton(onClick = { export.launch(doc!!.fileName) }) { Text("Export") }
            }
            if (doc?.localFilesDeleted == false) IconButton(onClick = { onEdit(docId) }) { Icon(Icons.Filled.Edit, "Bearbeiten") }
        }
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            val archived = jobs.filter { it.targetType == TargetType.PAPERLESS && it.status == UploadStatus.ARCHIVED && it.remoteDocumentId != null }
            archived.forEach { j ->
                TextButton(onClick = {
                    scope.launch {
                        val p = c.db.profiles().paperless(j.profileId) ?: return@launch
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("${p.baseUrl().trimEnd('/')}/documents/${j.remoteDocumentId}/details")))
                    }
                }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("In Paperless öffnen (Dokument #${j.remoteDocumentId})") }
            }
            if (pdf == null) {
                EmptyState(Icons.Filled.Share, "Keine lokale PDF", if (doc?.localFilesDeleted == true) "Die lokale Kopie wurde nach bestätigter Archivierung entfernt." else "Das PDF wird noch erzeugt.")
            } else PdfPages(pdf)
        }
    }
}

@Composable
private fun PdfPages(file: File) {
    val pageCount by produceState(0, file) {
        value = withContext(Dispatchers.IO) {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { PdfRenderer(it).use { r -> r.pageCount } }
        }
    }
    LazyColumn(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHighest), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(pageCount) { i -> PdfPage(file, i) }
    }
}

@Composable
private fun PdfPage(file: File, index: Int) {
    var bmp by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(file, index) {
        bmp = withContext(Dispatchers.IO) {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { r ->
                    r.openPage(index).use { p ->
                        val w = 1240
                        val h = (w.toFloat() * p.height / p.width).toInt()
                        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                            it.eraseColor(android.graphics.Color.WHITE)
                            p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                    }
                }
            }
        }
    }
    Box(Modifier.fillMaxWidth().padding(8.dp).aspectRatio(bmp?.let { it.width.toFloat() / it.height } ?: 0.707f).background(Color.White), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b == null) CircularProgressIndicator() else Image(b.asImageBitmap(), "Seite ${index + 1}", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
    }
}

/** Teilt eine Kopie unter dem gewünschten Dateinamen über FileProvider (nur Lesezugriff). */
fun sharePdf(context: Context, c: AppContainer, pdf: File, name: String) {
    val copy = c.storage.shareCopy(pdf, name)
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", copy)
    val send = Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, "PDF teilen"))
}
