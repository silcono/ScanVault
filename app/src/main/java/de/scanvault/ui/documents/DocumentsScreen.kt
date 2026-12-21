package de.scanvault.ui.documents

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import de.scanvault.AppContainer
import de.scanvault.core.model.DocType
import de.scanvault.core.model.UploadStatus
import de.scanvault.data.db.DocumentEntity
import de.scanvault.ui.components.EmptyState
import de.scanvault.ui.home.DocumentRow

private enum class Period(val label: String, val days: Long?) { ALL("Alle", null), WEEK("7 Tage", 7), MONTH("30 Tage", 30), YEAR("12 Monate", 365) }
private enum class Archive(val label: String) { ALL("Alle"), LOCAL("Lokal/ausstehend"), ARCHIVED("Archiviert") }

@Composable
fun DocumentsScreen(c: AppContainer, onOpen: (Long) -> Unit, onView: (Long) -> Unit) {
    val all by c.db.documents().observeAll().collectAsState(initial = emptyList())
    var query by rememberSaveable { mutableStateOf("") }
    var type by remember { mutableStateOf<DocType?>(null) }
    var status by remember { mutableStateOf<UploadStatus?>(null) }
    var period by remember { mutableStateOf(Period.ALL) }
    var archive by remember { mutableStateOf(Archive.ALL) }

    val filtered = remember(all, query, type, status, period, archive) {
        val now = System.currentTimeMillis()
        all.filter { d ->
            (query.isBlank() || matches(d, query)) &&
                (type == null || d.docType == type) &&
                (status == null || d.status == status) &&
                (period.days?.let { days -> d.createdAt >= now - days * 86_400_000L } ?: true) &&
                when (archive) {
                    Archive.ALL -> true
                    Archive.LOCAL -> d.status != UploadStatus.ARCHIVED
                    Archive.ARCHIVED -> d.status == UploadStatus.ARCHIVED
                }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(16.dp))
        Text("Dokumente", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
            leadingIcon = { Icon(Icons.Filled.Search, null) }, placeholder = { Text("Titel, Absender, Volltext …") },
        )
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MenuChip("Typ: ${type?.label ?: "alle"}", type != null, listOf<DocType?>(null) + DocType.entries, { it?.label ?: "Alle Typen" }) { type = it }
            MenuChip("Status: ${status?.label ?: "alle"}", status != null, listOf<UploadStatus?>(null) + UploadStatus.entries, { it?.label ?: "Alle" }) { status = it }
            MenuChip("Zeitraum: ${period.label}", period != Period.ALL, Period.entries, { it.label }) { period = it }
            MenuChip(archive.label, archive != Archive.ALL, Archive.entries, { it.label }) { archive = it }
        }
        if (filtered.isEmpty()) {
            EmptyState(Icons.Filled.Search, if (all.isEmpty()) "Noch keine Dokumente" else "Keine Treffer", "Filter oder Suchbegriff anpassen.")
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(filtered, key = { it.id }) { d ->
                DocumentRow(d) { if (d.localFilesDeleted) onView(d.id) else onOpen(d.id) }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

private fun matches(d: DocumentEntity, q: String): Boolean = listOf(
    d.title, d.fileName, d.sender.orEmpty(), d.ocrText, d.invoiceNumber.orEmpty(), d.customerNumber.orEmpty(),
    d.contractNumber.orEmpty(), d.orderNumber.orEmpty(), d.docType.label, d.paperlessTags,
).any { it.contains(q.trim(), ignoreCase = true) }

@Composable
private fun <T> MenuChip(label: String, active: Boolean, options: List<T>, display: (T) -> String, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column {
        FilterChip(selected = active, onClick = { open = true }, label = { Text(label) })
        DropdownMenu(open, onDismissRequest = { open = false }) {
            options.forEach { o -> DropdownMenuItem(text = { Text(display(o)) }, onClick = { onSelect(o); open = false }) }
        }
    }
}
