package de.scanvault.ui.uploads

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.scanvault.AppContainer
import de.scanvault.core.model.TargetType
import de.scanvault.core.model.UploadStatus
import de.scanvault.data.db.JobWithDocument
import de.scanvault.sync.SyncScheduler
import de.scanvault.ui.components.EmptyState
import de.scanvault.ui.components.StatusChip
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
fun UploadsScreen(c: AppContainer, onOpen: (Long) -> Unit) {
    val jobs by c.db.jobs().observeAllWithDocument().collectAsState(initial = emptyList())
    val paperless by c.db.profiles().observePaperless().collectAsState(initial = emptyList())
    val nas by c.db.profiles().observeNas().collectAsState(initial = emptyList())
    val settings by c.settings.flow.collectAsState(initial = null)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var network by remember { mutableStateOf(c.network.describe()) }
    var showArchived by remember { mutableStateOf(false) }
    var confirmReupload by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(Unit) { while (true) { network = c.network.describe(); delay(3_000) } }

    fun targetName(type: TargetType, id: Long) = when (type) {
        TargetType.PAPERLESS -> paperless.firstOrNull { it.id == id }?.name ?: "Paperless (gelöscht)"
        else -> nas.firstOrNull { it.id == id }?.let { "${it.name} · ${it.protocol.label}" } ?: "NAS (gelöscht)"
    }

    val open = jobs.filter { it.job.status != UploadStatus.ARCHIVED }
    val done = jobs.filter { it.job.status == UploadStatus.ARCHIVED }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Spacer(Modifier.height(16.dp))
            Text("Upload-Warteschlange", style = MaterialTheme.typography.headlineSmall)
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Netzwerk: $network", style = MaterialTheme.typography.titleSmall)
                    val s = settings
                    if (s != null) {
                        Text(
                            if (s.lastSyncAt > 0) "Letzte Synchronisierung: ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(s.lastSyncAt))} – ${s.lastSyncResult}"
                            else "Noch keine Synchronisierung",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            buildString {
                                append(s.networkMode.label)
                                if (s.allowVpn) append(" · VPN erlaubt")
                                if (s.allowMobile) append(" · mobile Daten erlaubt")
                                if (s.requireCharging) append(" · nur beim Laden")
                                if (s.manualOnly) append(" · nur manuell")
                            },
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { c.requestSync(manual = true) }) { Text("Jetzt synchronisieren") }
                        if (jobs.any { it.job.status == UploadStatus.UPLOADING }) {
                            OutlinedButton(onClick = { SyncScheduler.cancelRunning(context) }) { Text("Abbrechen") }
                        }
                    }
                }
            }
        }
        if (open.isEmpty()) item { EmptyState(Icons.Filled.Check, "Keine ausstehenden Uploads", "Neue Scans werden automatisch übertragen, sobald das Ziel erreichbar ist.") }
        items(open, key = { it.job.id }) { jw ->
            JobCard(jw, targetName(jw.job.targetType, jw.job.profileId), onOpen,
                onRetry = { scope.launch { c.documents.retryJob(jw.job.id); c.requestSync(manual = true) } },
                onPause = { scope.launch { c.documents.pauseJob(jw.job.id) } },
                onDone = { scope.launch { c.documents.markJobDone(jw.job.id) } },
                onReupload = { confirmReupload = jw.job.id },
                onRemove = { scope.launch { c.documents.removeJob(jw.job.id) } },
                onWeb = null,
            )
        }
        if (done.isNotEmpty()) {
            item {
                TextButton(onClick = { showArchived = !showArchived }) { Text(if (showArchived) "Archivierte ausblenden" else "Archivierte anzeigen (${done.size})") }
            }
        }
        if (showArchived) items(done.take(100), key = { it.job.id }) { jw ->
            val web = if (jw.job.targetType == TargetType.PAPERLESS && jw.job.remoteDocumentId != null) {
                paperless.firstOrNull { it.id == jw.job.profileId }?.let { p -> "${p.baseUrl().trimEnd('/')}/documents/${jw.job.remoteDocumentId}/details" }
            } else null
            JobCard(jw, targetName(jw.job.targetType, jw.job.profileId), onOpen, {}, {}, {}, {}, {}, onWeb = web?.let { { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it))) } })
        }
        item { Spacer(Modifier.height(16.dp)) }
    }

    confirmReupload?.let { id ->
        AlertDialog(
            onDismissRequest = { confirmReupload = null },
            title = { Text("Wirklich erneut hochladen?") },
            text = { Text("Nur bestätigen, wenn du in Paperless bzw. auf dem NAS geprüft hast, dass das Dokument dort NICHT angekommen ist. Sonst entsteht ein Duplikat.") },
            confirmButton = { TextButton(onClick = { scope.launch { c.documents.forceReupload(id); c.requestSync(manual = true) }; confirmReupload = null }) { Text("Erneut hochladen") } },
            dismissButton = { TextButton(onClick = { confirmReupload = null }) { Text("Abbrechen") } },
        )
    }
}

@Composable
private fun JobCard(
    jw: JobWithDocument, target: String, onOpen: (Long) -> Unit,
    onRetry: () -> Unit, onPause: () -> Unit, onDone: () -> Unit, onReupload: () -> Unit, onRemove: () -> Unit,
    onWeb: (() -> Unit)?,
) {
    val j = jw.job
    val d = jw.document
    Card(
        Modifier.fillMaxWidth().clickable { d?.let { onOpen(it.id) } },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(d?.title?.ifBlank { d.fileName } ?: "Dokument #${j.documentId}", style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("→ $target", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                StatusChip(j.status)
            }
            if (j.status == UploadStatus.UPLOADING) LinearProgressIndicator(progress = { j.progress }, modifier = Modifier.fillMaxWidth())
            if (j.status == UploadStatus.PROCESSING) LinearProgressIndicator(Modifier.fillMaxWidth())
            j.lastError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (j.status == UploadStatus.FAILED || j.status == UploadStatus.MANUAL_REVIEW) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) }
            if (j.status == UploadStatus.FAILED && j.nextAttemptAt > System.currentTimeMillis()) {
                Text("Nächster automatischer Versuch: ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(j.nextAttemptAt))} (Versuch ${j.attempts})", style = MaterialTheme.typography.bodySmall)
            }
            j.remoteDocumentId?.let { Text("Paperless-Dokument #$it", style = MaterialTheme.typography.bodySmall) }
            j.remotePath?.let { if (j.targetType.isNas) Text("Ziel: /$it", style = MaterialTheme.typography.bodySmall) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                when (j.status) {
                    UploadStatus.FAILED, UploadStatus.WAITING_FOR_CONNECTION, UploadStatus.READY -> {
                        TextButton(onClick = onRetry) { Text("Wiederholen") }
                        TextButton(onClick = onPause) { Text("Anhalten") }
                    }
                    UploadStatus.LOCAL_SAVED -> {
                        TextButton(onClick = onRetry) { Text("Fortsetzen") }
                        TextButton(onClick = onRemove) { Text("Ziel entfernen") }
                    }
                    UploadStatus.MANUAL_REVIEW -> {
                        TextButton(onClick = onRetry) { Text("Erneut prüfen") }
                        TextButton(onClick = onReupload) { Text("Neu hochladen") }
                        TextButton(onClick = onDone) { Text("Als erledigt markieren") }
                    }
                    UploadStatus.UPLOADING -> TextButton(onClick = onPause) { Text("Anhalten") }
                    UploadStatus.PROCESSING -> TextButton(onClick = onRetry) { Text("Status abfragen") } // retryJob lässt PROCESSING unverändert, Sync fragt ab
                    UploadStatus.ARCHIVED -> onWeb?.let { TextButton(onClick = it) { Text("In Paperless öffnen") } }
                }
            }
        }
    }
}
