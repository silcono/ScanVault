package de.scanvault.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.scanvault.AppContainer
import de.scanvault.core.model.UploadStatus
import de.scanvault.data.db.DocumentEntity
import de.scanvault.data.db.ProcessingState
import de.scanvault.ui.ScanActions
import de.scanvault.ui.ScanMode
import de.scanvault.ui.components.Pill
import de.scanvault.ui.components.StatusChip
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

@Composable
fun HomeScreen(c: AppContainer, scan: ScanActions, onOpen: (Long) -> Unit, onUploads: () -> Unit, onAll: () -> Unit) {
    val recent by c.db.documents().observeRecent(6).collectAsState(initial = emptyList())
    val pending by c.db.jobs().observePendingCount().collectAsState(initial = 0)
    val settings by c.settings.flow.collectAsState(initial = null)
    var network by remember { mutableStateOf(c.network.describe()) }
    LaunchedEffect(Unit) { while (true) { network = c.network.describe(); delay(5_000) } }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth().padding(top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("ScanVault", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                    Text("Scannen. Benennen. Archivieren.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Pill(network, color = if (network == "Offline") MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer)
            }
        }

        // Großer Scan-Button – mit dem Daumen gut erreichbar
        item {
            Card(
                Modifier.fillMaxWidth().clickable(enabled = !scan.busy) { scan.startScan(ScanMode.MULTI) },
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primary),
                shape = MaterialTheme.shapes.large,
            ) {
                Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                        if (scan.busy) CircularProgressIndicator(color = MaterialTheme.colorScheme.onPrimary)
                        else Icon(Icons.Filled.AddCircle, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.onPrimary)
                    }
                    Spacer(Modifier.width(20.dp))
                    Column {
                        Text("Dokument scannen", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.SemiBold)
                        Text("Mehrseitig · automatische Randerkennung", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f))
                    }
                }
            }
        }

        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QuickAction("Einzelseite", Icons.Filled.Create, Modifier.weight(1f)) { scan.startScan(ScanMode.SINGLE) }
                QuickAction(if (scan.batchCount > 0) "Stapel (${scan.batchCount})" else "Stapelscan", Icons.Filled.Add, Modifier.weight(1f)) { scan.startScan(ScanMode.BATCH) }
                QuickAction("Importieren", Icons.Filled.Refresh, Modifier.weight(1f)) { scan.importFiles() }
            }
        }

        item {
            Card(
                Modifier.fillMaxWidth().clickable(onClick = onUploads),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (pending == 0) Icons.Filled.Check else Icons.Filled.Info, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(if (pending == 0) "Alles synchronisiert" else "$pending Dokument(e) ausstehend", style = MaterialTheme.typography.titleMedium)
                        val last = settings?.lastSyncAt ?: 0
                        Text(
                            if (last > 0) "Letzte Synchronisierung: ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(last))}"
                            else "Noch keine Synchronisierung",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    FilledTonalButton(onClick = { c.requestSync(manual = true) }) { Text("Sync") }
                }
            }
        }

        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Zuletzt gescannt", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = onAll) { Text("Alle") }
            }
        }
        if (recent.isEmpty()) {
            item {
                Text(
                    "Noch keine Dokumente. Tippe auf „Dokument scannen“. Beim ersten Start lädt Google Play-Dienste das Scanner-Modul einmalig herunter.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(recent, key = { it.id }) { d -> DocumentRow(d) { onOpen(d.id) } }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun QuickAction(label: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick, modifier = modifier.height(72.dp),
        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer),
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null)
            Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}

@Composable
fun DocumentRow(d: DocumentEntity, onClick: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(d.title.ifBlank { d.fileName.ifBlank { "Neues Dokument" } }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = listOfNotNull(d.documentDate?.toString(), d.sender, d.docType.label).joinToString(" · ")
                Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    when (d.processing) {
                        ProcessingState.PENDING -> Pill("Wird verarbeitet …")
                        ProcessingState.FAILED -> Pill("Verarbeitung fehlgeschlagen", MaterialTheme.colorScheme.errorContainer)
                        ProcessingState.DONE -> StatusChip(d.status)
                    }
                    if (d.needsReview && !d.confirmed) Icon(Icons.Filled.Warning, "Prüfen", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                    if (d.status == UploadStatus.LOCAL_SAVED && !d.confirmed && d.processing == ProcessingState.DONE) Pill("Entwurf")
                }
            }
        }
    }
}
