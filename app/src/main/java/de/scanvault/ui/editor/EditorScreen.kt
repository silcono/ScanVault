package de.scanvault.ui.editor

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import de.scanvault.AppContainer
import de.scanvault.core.extraction.Extraction
import de.scanvault.core.model.DocType
import de.scanvault.core.model.TargetType
import de.scanvault.data.db.DocumentEntity
import de.scanvault.data.db.MetaKind
import de.scanvault.data.db.PageEntity
import de.scanvault.data.db.PageFilter
import de.scanvault.data.db.PaperlessMode
import de.scanvault.data.db.ProcessingState
import de.scanvault.ocr.OcrCorrector
import de.scanvault.ocr.OcrJson
import de.scanvault.ui.ScanActions
import de.scanvault.ui.components.DropdownField
import de.scanvault.ui.components.Pill
import de.scanvault.ui.components.RadioGroup
import de.scanvault.ui.components.SectionCard
import de.scanvault.ui.components.StatusChip
import de.scanvault.ui.components.SubTopBar
import de.scanvault.ui.components.SuggestField
import de.scanvault.ui.components.SwitchRow
import de.scanvault.ui.viewer.sharePdf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    c: AppContainer, docId: Long, scan: ScanActions,
    onBack: () -> Unit, onCrop: (Long) -> Unit, onView: (Long) -> Unit, onOpenOther: (Long) -> Unit,
    onSaved: () -> Unit = onBack,
) {
    val vm: EditorViewModel = viewModel(key = "editor-$docId", factory = viewModelFactory { initializer { EditorViewModel(c, docId) } })
    val doc by vm.doc.collectAsState()
    val pages by vm.pages.collectAsState()
    val jobs by vm.jobs.collectAsState()
    val selectedId by vm.selectedPage.collectAsState()
    val msg by vm.message.collectAsState()
    val context = LocalContext.current
    val snack = remember { SnackbarHostState() }
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    LaunchedEffect(msg) { msg?.let { snack.showSnackbar(it); vm.message.value = null } }

    val addPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) vm.addPages(it) }
    var replaceTarget by remember { mutableStateOf<Long?>(null) }
    val pageScanner = de.scanvault.ui.rememberPageScanner { uris ->
        val t = replaceTarget
        if (t != null) { vm.replacePage(t, uris.first()); replaceTarget = null } else vm.addPages(uris)
    }

    val d = doc
    Scaffold(
        topBar = {
            SubTopBar(if (d?.confirmed == true) "Dokument bearbeiten" else "Neues Dokument", onBack) {
                val pdf = d?.pdfPath?.let(::File)?.takeIf { it.exists() }
                if (pdf != null) IconButton(onClick = { sharePdf(context, c, pdf, d.fileName) }) { Icon(Icons.Filled.Share, "Teilen") }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Mehr") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text("PDF-Vorschau") }, onClick = { menu = false; onView(docId) })
                        if (pages.size > 1) DropdownMenuItem(text = { Text("In einzelne PDFs aufteilen") }, onClick = {
                            menu = false
                            vm.split { ids -> Toast.makeText(context, "${ids.size} Dokumente erstellt", Toast.LENGTH_SHORT).show(); onOpenOther(ids.first()) }
                        })
                        DropdownMenuItem(text = { Text("Neu verarbeiten (OCR)") }, onClick = { menu = false; vm.reprocess() })
                        DropdownMenuItem(text = { Text("Dokument löschen") }, onClick = { menu = false; confirmDelete = true })
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = {
            if (d != null) {
                val count = vm.targets.collectAsState().value.size
                val saving by vm.saving.collectAsState()
                Button(
                    onClick = {
                        vm.save { n ->
                            val text = if (n == 0) "Dokument lokal gespeichert"
                            else "Dokument wird hochgeladen (${if (n == 1) "1 Ziel" else "$n Ziele"}) – Stand unter „Uploads“"
                            Toast.makeText(context, text, Toast.LENGTH_LONG).show()
                            onSaved()
                        }
                    },
                    enabled = d.processing == ProcessingState.DONE && !saving,
                    modifier = Modifier.fillMaxWidth().padding(16.dp).height(56.dp),
                ) { Text(if (count == 0) "Lokal speichern" else "Speichern & hochladen ($count Ziel${if (count == 1) "" else "e"})") }
            }
        },
    ) { pad ->
        if (d == null) return@Scaffold
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (d.processing) {
                ProcessingState.PENDING -> Column {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("Texterkennung und PDF werden erstellt … (offline)", style = MaterialTheme.typography.bodySmall)
                }
                ProcessingState.FAILED -> SectionCard("Verarbeitung fehlgeschlagen") {
                    Text(d.processingError ?: "Unbekannter Fehler")
                    OutlinedButton(onClick = { vm.reprocess() }) { Text("Erneut versuchen") }
                }
                ProcessingState.DONE -> Unit
            }
            if (d.duplicateOfId != null) {
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Warning, null, tint = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.width(8.dp))
                        Text("Mögliches Duplikat: Dieselben Seiten wurden bereits erfasst (Dokument #${d.duplicateOfId}).", Modifier.weight(1f))
                        TextButton(onClick = { onOpenOther(d.duplicateOfId) }) { Text("Öffnen") }
                    }
                }
            }
            if (jobs.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    jobs.forEach { j -> StatusChip(j.status) }
                }
            }

            PagesSection(vm, pages, selectedId, onCrop,
                onAddScan = { replaceTarget = null; pageScanner(null) },
                onAddFile = { addPicker.launch(arrayOf("image/*", "application/pdf")) },
                onReplace = { replaceTarget = it; pageScanner(1) })

            OcrSection(d, pages, onRerun = { vm.rerunOcr() })
            MetadataSection(vm, d)
            PaperlessSection(vm, d)
            TargetsSection(vm)
            Spacer(Modifier.height(8.dp))
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Dokument löschen?") },
            text = { Text("Seiten, PDF und Upload-Aufträge werden lokal entfernt. Bereits archivierte Kopien auf Paperless/NAS bleiben unberührt.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; vm.delete(onBack) }) { Text("Löschen") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } },
        )
    }
}

@Composable
private fun PagesSection(
    vm: EditorViewModel, pages: List<PageEntity>, selectedId: Long?, onCrop: (Long) -> Unit,
    onAddScan: () -> Unit, onAddFile: () -> Unit, onReplace: (Long) -> Unit,
) {
    val sel = pages.firstOrNull { it.id == selectedId } ?: pages.firstOrNull() ?: return
    SectionCard("Seiten (${pages.size})") {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(pages, key = { it.id }) { p ->
                PageImage(
                    p, 300,
                    Modifier.size(64.dp, 88.dp)
                        .border(BorderStroke(if (p.id == sel.id) 3.dp else 1.dp, if (p.id == sel.id) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant), MaterialTheme.shapes.small)
                        .clickable { vm.selectedPage.value = p.id },
                )
            }
            item {
                Box(Modifier.size(64.dp, 88.dp).border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.small).clickable(onClick = onAddScan), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Add, "Seiten hinzufügen")
                }
            }
        }
        PageImage(sel, 1400, Modifier.fillMaxWidth().height(380.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            AssistChip(onClick = { vm.rotate(sel, -90) }, label = { Text("↺ Drehen") })
            AssistChip(onClick = { vm.rotate(sel, 90) }, label = { Text("↻ Drehen") })
            AssistChip(onClick = { onCrop(sel.id) }, label = { Text("Zuschneiden") }, leadingIcon = { Icon(Icons.Filled.Edit, null) })
            AssistChip(onClick = { vm.movePage(sel, -1) }, label = { Text("Nach vorn") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, null) })
            AssistChip(onClick = { vm.movePage(sel, 1) }, label = { Text("Nach hinten") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) })
            AssistChip(onClick = { onReplace(sel.id) }, label = { Text("Ersetzen") }, leadingIcon = { Icon(Icons.Filled.Refresh, null) })
            AssistChip(onClick = { vm.deletePage(sel) }, label = { Text("Löschen") }, leadingIcon = { Icon(Icons.Filled.Delete, null) })
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PageFilter.entries.forEach { f ->
                FilterChip(selected = sel.filter == f, onClick = { vm.updatePage(sel.copy(filter = f)) }, label = { Text(f.label) })
            }
        }
        var brightness by remember(sel.id, sel.brightness) { mutableFloatStateOf(sel.brightness) }
        var contrast by remember(sel.id, sel.contrast) { mutableFloatStateOf(sel.contrast) }
        Text("Helligkeit", style = MaterialTheme.typography.labelMedium)
        Slider(brightness, { brightness = it }, valueRange = -0.4f..0.4f, onValueChangeFinished = { vm.updatePage(sel.copy(brightness = brightness)) })
        Text("Kontrast", style = MaterialTheme.typography.labelMedium)
        Slider(contrast, { contrast = it }, valueRange = 0.6f..1.8f, onValueChangeFinished = { vm.updatePage(sel.copy(contrast = contrast)) })
        SwitchRow("Schatten reduzieren", sel.shadowReduction) { vm.updatePage(sel.copy(shadowReduction = it)) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onAddScan) { Text("Seiten scannen") }
            OutlinedButton(onClick = onAddFile) { Text("Seiten importieren") }
        }
        Text("Das Original bleibt unverändert; alle Bearbeitungen sind jederzeit umkehrbar.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun OcrSection(d: DocumentEntity, pages: List<PageEntity>, onRerun: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val segments = remember(pages) { OcrCorrector.segments(pages.map { OcrJson.decode(it.ocrLines) }) }
    val unsureCount = segments.count { it.uncertain }
    val mark = SpanStyle(background = MaterialTheme.colorScheme.errorContainer, color = MaterialTheme.colorScheme.onErrorContainer)
    val full = remember(segments, mark) {
        buildAnnotatedString {
            // Fallback für Dokumente ohne Zeilendaten
            if (segments.isEmpty()) append(d.ocrText)
            segments.forEach { s -> if (s.uncertain) withStyle(mark) { append(s.text) } else append(s.text) }
        }
    }
    SectionCard("Erkannter Text") {
        if (full.isBlank()) Text(if (d.processing == ProcessingState.PENDING) "…" else "Kein Text erkannt.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        else {
            if (unsureCount > 0) Text(
                "$unsureCount unsichere Stelle${if (unsureCount == 1) "" else "n"} markiert – bitte mit dem Bild vergleichen.",
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error,
            )
            Text(if (expanded || full.length <= 400) full else full.subSequence(0, 400) + AnnotatedString(" …"), style = MaterialTheme.typography.bodySmall)
            if (full.length > 400) TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Weniger" else "Vollständig anzeigen") }
        }
        if (pages.isNotEmpty() && d.processing != ProcessingState.PENDING) {
            TextButton(onClick = onRerun) { Text("Text neu erkennen") }
        }
        if (d.barcodes.isNotBlank()) {
            Text("QR-/Barcodes", style = MaterialTheme.typography.labelLarge)
            d.barcodes.lines().forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MetadataSection(vm: EditorViewModel, d: DocumentEntity) {
    val uncertain = d.uncertainFields.split(',').filter { it.isNotBlank() }.toSet()
    val enabled = d.processing != ProcessingState.PENDING
    SectionCard("Dateiname & Metadaten") {
        if (d.needsReview && !d.confirmed) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Warning, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Einige Angaben sind unsicher – bitte prüfen.", style = MaterialTheme.typography.bodySmall)
            }
        }
        Bound("Dateiname", d.fileName, d.id, enabled, trailing = {
            IconButton(onClick = { vm.resetFileName() }) { Icon(Icons.Filled.Refresh, "Vorschlag") }
        }) { v -> vm.updateDoc { it.copy(fileName = v, fileNameEdited = true) } }
        Bound("Titel (für Paperless)", d.title, d.id, enabled) { v -> vm.updateDoc { it.copy(title = v) } }

        var pickDate by remember { mutableStateOf(false) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = d.documentDate?.toString() ?: "", onValueChange = {}, readOnly = true, enabled = enabled,
                label = { Text("Dokumentdatum") }, modifier = Modifier.weight(1f),
                supportingText = { if (Extraction.F_DATE in uncertain) Text("unsicher – bitte prüfen") },
                trailingIcon = {
                    Row {
                        if (d.documentDate != null) IconButton(onClick = { vm.updateDoc { it.copy(documentDate = null) } }) { Icon(Icons.Filled.Close, "Leeren") }
                        IconButton(onClick = { pickDate = true }) { Icon(Icons.Filled.DateRange, "Datum wählen") }
                    }
                },
            )
        }
        if (pickDate) {
            val state = rememberDatePickerState(initialSelectedDateMillis = (d.documentDate ?: LocalDate.now()).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
            DatePickerDialog(
                onDismissRequest = { pickDate = false },
                confirmButton = {
                    TextButton(onClick = {
                        state.selectedDateMillis?.let { ms ->
                            val date = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()
                            vm.updateDoc { it.copy(documentDate = date) }
                        }
                        pickDate = false
                    }) { Text("Übernehmen") }
                },
                dismissButton = { TextButton(onClick = { pickDate = false }) { Text("Abbrechen") } },
            ) { DatePicker(state) }
        }

        Bound("Absender", d.sender.orEmpty(), d.id, enabled, hint = if (Extraction.F_SENDER in uncertain) "unsicher – bitte prüfen" else null) { v ->
            vm.updateDoc { it.copy(sender = v.ifBlank { null }) }
        }
        DropdownField("Dokumententyp", d.docType, DocType.entries, { t ->
            t.label + if (t == d.docType && d.typeConfidence > 0) " (${(d.typeConfidence * 100).toInt()} %)" else ""
        }) { t -> vm.updateDoc { it.copy(docType = t, typeConfidence = 1f) } }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Bound("Rechnungsnr.", d.invoiceNumber.orEmpty(), d.id, enabled, Modifier.weight(1f)) { v -> vm.updateDoc { it.copy(invoiceNumber = v.ifBlank { null }) } }
            Bound("Kundennr.", d.customerNumber.orEmpty(), d.id, enabled, Modifier.weight(1f)) { v -> vm.updateDoc { it.copy(customerNumber = v.ifBlank { null }) } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Bound("Vertragsnr.", d.contractNumber.orEmpty(), d.id, enabled, Modifier.weight(1f)) { v -> vm.updateDoc { it.copy(contractNumber = v.ifBlank { null }) } }
            Bound("Bestellnr.", d.orderNumber.orEmpty(), d.id, enabled, Modifier.weight(1f)) { v -> vm.updateDoc { it.copy(orderNumber = v.ifBlank { null }) } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Bound("Betrag (EUR)", d.amount.orEmpty(), d.id, enabled, Modifier.weight(1f), keyboard = KeyboardType.Decimal,
                hint = if (Extraction.F_AMOUNT in uncertain) "unsicher" else null) { v -> vm.updateDoc { it.copy(amount = v.replace(',', '.').ifBlank { null }) } }
            Bound("Freitext {Text}", d.customText.orEmpty(), d.id, enabled, Modifier.weight(1f)) { v -> vm.updateDoc { it.copy(customText = v.ifBlank { null }) } }
        }
    }
}

/** Textfeld mit lokalem Zustand (kein Cursor-Springen), schreibt jede Änderung in die Datenbank. */
@Composable
private fun Bound(
    label: String, value: String, key: Any, enabled: Boolean = true, modifier: Modifier = Modifier.fillMaxWidth(),
    hint: String? = null, keyboard: KeyboardType = KeyboardType.Text, trailing: (@Composable () -> Unit)? = null, onChange: (String) -> Unit,
) {
    var text by remember(key, label) { mutableStateOf(value) }
    // externe Änderungen (z. B. Dateinamen-Vorschlag) übernehmen
    LaunchedEffect(value) { if (value != text) text = value }
    OutlinedTextField(
        value = text, onValueChange = { text = it; onChange(it) }, label = { Text(label) }, enabled = enabled, singleLine = true,
        modifier = modifier, supportingText = hint?.let { { Text(it) } }, trailingIcon = trailing,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
    )
}

@Composable
private fun PaperlessSection(vm: EditorViewModel, d: DocumentEntity) {
    val profiles by vm.paperlessProfiles.collectAsState()
    if (profiles.isEmpty()) return
    val meta by vm.meta.collectAsState()
    fun names(k: MetaKind) = meta[k].orEmpty().map { it.name }
    SectionCard("Paperless-ngx") {
        RadioGroup(PaperlessMode.entries, d.paperlessMode, { it.label }) { m -> vm.updateDoc { it.copy(paperlessMode = m) } }
        if (d.paperlessMode == PaperlessMode.SUGGESTED) {
            if (meta.values.all { it.isEmpty() }) {
                Text("Noch keine Metadaten von Paperless geladen (Einstellungen → Paperless → Metadaten aktualisieren).",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SuggestField("Korrespondent", d.paperlessCorrespondent.orEmpty(), names(MetaKind.CORRESPONDENT)) { v -> vm.updateDoc { it.copy(paperlessCorrespondent = v.ifBlank { null }) } }
            SuggestField("Dokumententyp", d.paperlessDocumentType.orEmpty(), names(MetaKind.DOCUMENT_TYPE)) { v -> vm.updateDoc { it.copy(paperlessDocumentType = v.ifBlank { null }) } }
            SuggestField("Speicherpfad", d.paperlessStoragePath.orEmpty(), names(MetaKind.STORAGE_PATH)) { v -> vm.updateDoc { it.copy(paperlessStoragePath = v.ifBlank { null }) } }

            Text("Tags", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                d.tagList.forEach { t ->
                    InputChip(selected = true, onClick = { vm.updateDoc { it.copy(paperlessTags = (it.tagList - t).joinToString("\n")) } },
                        label = { Text(t) }, trailingIcon = { Icon(Icons.Filled.Close, "Entfernen", Modifier.size(16.dp)) })
                }
            }
            var newTag by remember { mutableStateOf("") }
            SuggestField("Tag hinzufügen", newTag, names(MetaKind.TAG).filter { it !in d.tagList }) { v ->
                newTag = v
                if (v in names(MetaKind.TAG)) { vm.updateDoc { it.copy(paperlessTags = (it.tagList + v).distinct().joinToString("\n")) }; newTag = "" }
            }
            if (newTag.isNotBlank()) TextButton(onClick = { vm.updateDoc { it.copy(paperlessTags = (it.tagList + newTag.trim()).distinct().joinToString("\n")) }; newTag = "" }) {
                Text("„${newTag.trim()}“ hinzufügen")
            }

            val fields = meta[MetaKind.CUSTOM_FIELD].orEmpty()
            if (fields.isNotEmpty()) {
                Text("Benutzerdefinierte Felder", style = MaterialTheme.typography.labelLarge)
                val values = remember(d.paperlessCustomFields) {
                    runCatching { (Json.parseToJsonElement(d.paperlessCustomFields) as JsonObject).mapValues { it.value.jsonPrimitive.content } }.getOrDefault(emptyMap())
                }
                fields.forEach { f ->
                    Bound("${f.name} (${f.extra ?: "Text"})", values[f.name].orEmpty(), d.id) { v ->
                        vm.updateDoc { doc ->
                            val cur = runCatching { (Json.parseToJsonElement(doc.paperlessCustomFields) as JsonObject).toMutableMap() }.getOrDefault(mutableMapOf())
                            if (v.isBlank()) cur.remove(f.name) else cur[f.name] = JsonPrimitive(v)
                            doc.copy(paperlessCustomFields = JsonObject(cur).toString())
                        }
                    }
                }
            }
            Text("Namen, die in Paperless nicht existieren, werden nicht angelegt; die App weist nach dem Upload darauf hin.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun TargetsSection(vm: EditorViewModel) {
    val paperless by vm.paperlessProfiles.collectAsState()
    val nas by vm.nasProfiles.collectAsState()
    val targets by vm.targets.collectAsState()
    SectionCard("Upload-Ziele") {
        if (paperless.isEmpty() && nas.isEmpty()) {
            Text("Noch keine Ziele eingerichtet (Einstellungen → Paperless-/NAS-Profile). Das Dokument wird lokal gespeichert.",
                style = MaterialTheme.typography.bodySmall)
        }
        paperless.forEach { p ->
            TargetRow("${p.name} · Paperless", (TargetType.PAPERLESS to p.id) in targets) { vm.toggleTarget(TargetType.PAPERLESS, p.id) }
        }
        nas.forEach { p ->
            TargetRow("${p.name} · ${p.protocol.label}${if (p.isConsumeFolder) " · Consume" else ""}", (p.protocol to p.id) in targets) { vm.toggleTarget(p.protocol, p.id) }
        }
        if (targets.size > 1) Pill("Jedes Ziel wird separat übertragen und geprüft")
    }
}

@Composable
private fun TargetRow(label: String, checked: Boolean, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onToggle), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, { onToggle() })
        Text(label)
    }
}
