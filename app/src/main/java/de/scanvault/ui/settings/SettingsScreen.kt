package de.scanvault.ui.settings

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBox
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import de.scanvault.AppContainer
import de.scanvault.core.model.DocType
import de.scanvault.core.naming.FileNamer
import de.scanvault.core.naming.NamingFacts
import de.scanvault.core.rules.Rule
import de.scanvault.core.sync.NetworkMode
import de.scanvault.data.settings.AppSettings
import de.scanvault.data.settings.PdfQuality
import de.scanvault.data.settings.ThemeMode
import de.scanvault.ui.components.RadioGroup
import de.scanvault.ui.components.SectionCard
import de.scanvault.ui.components.SettingRow
import de.scanvault.ui.components.SubTopBar
import de.scanvault.ui.components.SwitchRow
import de.scanvault.ui.components.formatBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

@Composable
fun SettingsScreen(c: AppContainer, onSection: (String) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Einstellungen", style = MaterialTheme.typography.headlineSmall)
        SectionCard("Ziele") {
            SettingRow("Paperless-Profile", "Server, API-Token, Verbindungstest, Metadaten", Icons.Filled.Home) { onSection("paperless") }
            SettingRow("NAS-Profile", "SMB, SFTP, FTPS, FTP – Ordner und Consume-Ordner", Icons.Filled.AccountBox) { onSection("nas") }
            SettingRow("Netzwerkregeln", "Wann automatisch synchronisiert wird", Icons.Filled.Refresh) { onSection("network") }
            SettingRow("Automatisierungsregeln", "Ziele und Tags nach Typ, Absender, Schlüsselwort", Icons.Filled.Build) { onSection("rules") }
        }
        SectionCard("Dokumente") {
            SettingRow("Texterkennung (OCR)", "Sprachen, Barcodes, Scanner", Icons.Filled.Search) { onSection("ocr") }
            SettingRow("PDF-Qualität", "Auflösung und Komprimierung", Icons.Filled.Create) { onSection("pdf") }
            SettingRow("Dateinamen", "Vorlage mit Platzhaltern", Icons.Filled.Edit) { onSection("naming") }
            SettingRow("Speicher & Stapelscan", "Speicherplatz, Aufräumen, Aufbewahrung", Icons.Filled.Delete) { onSection("storage") }
        }
        SectionCard("App") {
            SettingRow("Sicherheit", "App-Sperre, Zugangsdaten", Icons.Filled.Lock) { onSection("security") }
            SettingRow("Design", "Hell, Dunkel, System", Icons.Filled.Face) { onSection("design") }
            SettingRow("Datenschutz & Sicherung", "Benachrichtigungen, Export/Import der Einstellungen", Icons.Filled.Info) { onSection("privacy") }
        }
        Text("ScanVault ${de.scanvault.BuildConfig.VERSION_NAME} · local-first · ohne Tracking", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("© 2026 grafs · MIT-Lizenz", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun SettingsDetailScreen(
    c: AppContainer, section: String, onBack: () -> Unit,
    onPaperless: (Long) -> Unit, onNas: (Long) -> Unit, onRule: (String) -> Unit,
) {
    val s by c.settings.flow.collectAsState(initial = null)
    val scope = rememberCoroutineScope()
    fun update(t: (AppSettings) -> AppSettings) = scope.launch { c.settings.update(t) }
    val title = mapOf(
        "paperless" to "Paperless-Profile", "nas" to "NAS-Profile", "network" to "Netzwerkregeln", "rules" to "Automatisierungsregeln",
        "ocr" to "Texterkennung", "pdf" to "PDF-Qualität", "naming" to "Dateinamen", "storage" to "Speicher & Stapelscan",
        "security" to "Sicherheit", "design" to "Design", "privacy" to "Datenschutz & Sicherung",
    )[section] ?: section

    Scaffold(
        topBar = { SubTopBar(title, onBack) },
        floatingActionButton = {
            when (section) {
                "paperless" -> ExtendedFloatingActionButton(onClick = { onPaperless(0) }) { Text("Profil hinzufügen") }
                "nas" -> ExtendedFloatingActionButton(onClick = { onNas(0) }) { Text("Profil hinzufügen") }
                "rules" -> ExtendedFloatingActionButton(onClick = { onRule("new") }) { Text("Regel hinzufügen") }
            }
        },
    ) { pad ->
        val st = s ?: return@Scaffold
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (section) {
                "paperless" -> PaperlessList(c, st, onPaperless)
                "nas" -> NasList(c, st, onNas)
                "rules" -> RulesList(c, onRule)
                "network" -> SectionCard {
                    RadioGroup(NetworkMode.entries, st.networkMode, { it.label }) { m -> update { it.copy(networkMode = m) } }
                    SwitchRow("Über VPN synchronisieren", st.allowVpn, "z. B. WireGuard/Tailscale nach Hause – nur wenn der Server erreichbar ist") { v -> update { it.copy(allowVpn = v) } }
                    SwitchRow("Mobile Daten erlauben", st.allowMobile, "Nur sinnvoll mit VPN; ohne VPN ist das Heimnetz von unterwegs nicht erreichbar") { v -> update { it.copy(allowMobile = v) } }
                    SwitchRow("Nur während des Ladens", st.requireCharging) { v -> update { it.copy(requireCharging = v) } }
                    SwitchRow("Ausschließlich manuell", st.manualOnly, "Keine automatische Übertragung; nur über „Jetzt synchronisieren“") { v -> update { it.copy(manualOnly = v) } }
                    Text(
                        "Vor jedem Upload prüft ScanVault, ob der Zielserver tatsächlich antwortet. Ein beliebiges WLAN reicht nicht. " +
                            "„Heimnetz“ bedeutet: WLAN/LAN ohne VPN und das Ziel ist unter seiner (lokalen) Adresse erreichbar. " +
                            "Android prüft im Hintergrund höchstens alle 15 Minuten; nach dem Öffnen der App wird sofort synchronisiert.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                "ocr" -> SectionCard {
                    SwitchRow("Texterkennung aktiv", st.ocrEnabled, "ML Kit, lateinische Schrift (Deutsch, Englisch u. a.), vollständig offline") { v -> update { it.copy(ocrEnabled = v) } }
                    SwitchRow("QR- und Barcodes erkennen", st.barcodeEnabled) { v -> update { it.copy(barcodeEnabled = v) } }
                    SwitchRow("Galerie-Import im Scanner", st.scannerGalleryImport) { v -> update { it.copy(scannerGalleryImport = v) } }
                    Text(
                        "Das OCR-Modell ist in der App enthalten und arbeitet ohne Internet. Der Dokumentenscanner (Randerkennung, Auto-Auslösung, Filter) " +
                            "ist ein Modul der Google Play-Dienste und wird beim ersten Scan einmalig heruntergeladen; danach läuft er offline. " +
                            "Es werden keine Dokumentinhalte an Cloud-Dienste übertragen.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                "pdf" -> SectionCard {
                    RadioGroup(PdfQuality.entries, st.pdfQuality, { it.label }) { q -> update { it.copy(pdfQuality = q) } }
                    Text("Gilt für neu erzeugte PDFs. Jede PDF enthält eine unsichtbare OCR-Textebene und ist damit durchsuchbar. " +
                        "Mehrseitige Dokumente lassen sich im Editor in einzelne PDFs aufteilen.", style = MaterialTheme.typography.bodySmall)
                }
                "naming" -> NamingSettings(st) { t -> update(t) }
                "storage" -> StorageSettings(c, st) { t -> update(t) }
                "security" -> SectionCard {
                    SwitchRow("App-Sperre (Biometrie/PIN)", st.biometricLock, "Beim Öffnen und nach 30 s im Hintergrund") { v -> update { it.copy(biometricLock = v) } }
                    Text(
                        "API-Tokens, Passwörter und SSH-Schlüssel werden mit einem nicht exportierbaren Schlüssel im Android Keystore (AES-256-GCM) verschlüsselt. " +
                            "Dokumente liegen im privaten App-Speicher, der durch die Geräteverschlüsselung geschützt und vom Backup ausgeschlossen ist. " +
                            "Zertifikate werden immer geprüft; selbstsignierte Zertifikate nur nach Bestätigung ihres SHA-256-Fingerabdrucks.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                "design" -> SectionCard { RadioGroup(ThemeMode.entries, st.theme, { it.label }) { m -> update { it.copy(theme = m) } } }
                "privacy" -> PrivacySettings(c, st) { t -> update(t) }
            }
            Spacer(Modifier.height(80.dp))
        }
    }
}

@Composable
private fun PaperlessList(c: AppContainer, st: AppSettings, onOpen: (Long) -> Unit) {
    val list by c.db.profiles().observePaperless().collectAsState(initial = emptyList())
    if (list.isEmpty()) Text("Noch kein Paperless-Profil. Lege eines an und teste die Verbindung.")
    list.forEach { p ->
        SectionCard {
            SettingRow(p.name + if (p.id == st.defaultPaperlessProfileId) " · Standard" else "", "${p.baseUrl()} · ${p.serverVersion?.let { "v$it" } ?: "nicht getestet"}") { onOpen(p.id) }
        }
    }
}

@Composable
private fun NasList(c: AppContainer, st: AppSettings, onOpen: (Long) -> Unit) {
    val list by c.db.profiles().observeNas().collectAsState(initial = emptyList())
    if (list.isEmpty()) Text("Noch kein NAS-Profil.")
    list.forEach { p ->
        SectionCard {
            SettingRow(p.name + if (p.id == st.defaultNasProfileId) " · Standard" else "", "${p.protocol.label} · ${p.host}:${p.port} · /${listOf(p.shareName, p.baseDir).filter { it.isNotBlank() }.joinToString("/")}") { onOpen(p.id) }
        }
    }
}

@Composable
private fun RulesList(c: AppContainer, onOpen: (String) -> Unit) {
    var rules by remember { mutableStateOf<List<Rule>>(emptyList()) }
    val scope = rememberCoroutineScope()
    val raw by c.db.rules().observe().collectAsState(initial = emptyList())
    LaunchedEffect(raw) { rules = c.documents.rules() }
    Text("Regeln werden von oben nach unten angewendet. Ziele und Tags aller passenden Regeln werden zusammengeführt; Einzelwerte übernimmt die spätere Regel.",
        style = MaterialTheme.typography.bodySmall)
    if (rules.isEmpty()) Text("Noch keine Regeln. Beispiel: Typ = Rechnung → an Paperless senden, Tag „Rechnung“.")
    rules.forEachIndexed { i, r ->
        SectionCard {
            SettingRow((if (r.enabled) "" else "⏸ ") + r.name, r.conditions.joinToString(if (r.matchAll) " UND " else " ODER ") { "${it.field.label}: ${it.value}" }) { onOpen(r.id) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (i > 0) AssistChip(onClick = { scope.launch { reorder(c, rules, i, i - 1) } }, label = { Text("Nach oben") })
                if (i < rules.lastIndex) AssistChip(onClick = { scope.launch { reorder(c, rules, i, i + 1) } }, label = { Text("Nach unten") })
            }
        }
    }
}

private suspend fun reorder(c: AppContainer, rules: List<Rule>, from: Int, to: Int) {
    val list = rules.toMutableList().apply { add(to, removeAt(from)) }
    list.forEachIndexed { i, r -> c.documents.saveRule(r, i) }
}

@Composable
private fun NamingSettings(st: AppSettings, update: ((AppSettings) -> AppSettings) -> Unit) {
    var template by remember { mutableStateOf(st.fileNameTemplate) }
    val namer = FileNamer(st.transliterate)
    val example = NamingFacts(LocalDate.of(2026, 12, 17), LocalDate.now(), "Amazon", DocType.RECHNUNG, "DE-4711", 42, "Privat")
    SectionCard("Vorlage") {
        OutlinedTextField(template, { template = it; update { s -> s.copy(fileNameTemplate = it) } }, Modifier.fillMaxWidth(), label = { Text("Dateinamenvorlage") }, singleLine = true)
        Text("Beispiel: ${namer.fileName(template, example)}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        Text("Platzhalter (antippen zum Einfügen):", style = MaterialTheme.typography.labelLarge)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("{Datum}", "{Scandatum}", "{Absender}", "{Typ}", "{Rechnungsnr}", "{Nr}", "{Text}", "{Jahr}", "{Monat}").forEach { p ->
                AssistChip(onClick = { template += if (template.isEmpty() || template.endsWith("_")) p else "_$p"; update { s -> s.copy(fileNameTemplate = template) } }, label = { Text(p) })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { template = FileNamer.DEFAULT_TEMPLATE; update { s -> s.copy(fileNameTemplate = template) } }) { Text("Standard") }
            OutlinedButton(onClick = { template = "" ; update { s -> s.copy(fileNameTemplate = "") } }) { Text("Leeren") }
        }
        SwitchRow("Umlaute ersetzen (ä→ae, ß→ss)", st.transliterate, "Empfohlen für maximale Kompatibilität mit NAS/FTP") { v -> update { it.copy(transliterate = v) } }
        Text("{Datum} = Dokumentdatum (sonst Scandatum), {Nr} = fortlaufende Nummer. Fehlende Werte werden weggelassen, unzulässige Zeichen entfernt. " +
            "Gleichnamige Dateien werden nie überschrieben, sondern mit _2, _3 … ergänzt.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun StorageSettings(c: AppContainer, st: AppSettings, update: ((AppSettings) -> AppSettings) -> Unit) {
    var usage by remember { mutableLongStateOf(-1L) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    LaunchedEffect(Unit) { usage = withContext(Dispatchers.IO) { c.storage.usageBytes() } }
    val free = remember { context.filesDir.usableSpace }
    SectionCard("Speicherplatz") {
        Text("Dokumente: ${if (usage < 0) "…" else formatBytes(usage)} · frei auf dem Gerät: ${formatBytes(free)}")
        OutlinedButton(onClick = { scope.launch { withContext(Dispatchers.IO) { c.storage.clearCache() }; Toast.makeText(context, "Zwischenspeicher geleert", Toast.LENGTH_SHORT).show() } }) {
            Text("Zwischenspeicher leeren")
        }
    }
    SectionCard("Aufräumen") {
        SwitchRow("Nach bestätigter Archivierung löschen", st.deleteAfterArchive, "Lokale Dateien werden erst entfernt, wenn ALLE Ziele den Erfolg bestätigt haben") { v -> update { it.copy(deleteAfterArchive = v) } }
        Text("Aufbewahrung archivierter Dokumente", style = MaterialTheme.typography.labelLarge)
        RadioGroup(listOf(0, 7, 30, 90, 365), st.retentionDays, { if (it == 0) "Unbegrenzt" else "$it Tage" }) { d -> update { it.copy(retentionDays = d) } }
    }
    SectionCard("Stapelscan") {
        SwitchRow("Automatisch einreihen", st.batchAutoQueue, "Stapel-Dokumente werden nach der Verarbeitung ohne Editor an die Ziele aus Regeln/Standard gesendet") { v -> update { it.copy(batchAutoQueue = v) } }
        SwitchRow("Unsichere Dokumente zurückhalten", st.holdUncertain, "Bei unsicherer Erkennung erst nach Prüfung im Editor hochladen") { v -> update { it.copy(holdUncertain = v) } }
    }
}

@Composable
private fun PrivacySettings(c: AppContainer, st: AppSettings, update: ((AppSettings) -> AppSettings) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            val json = SettingsBackup.export(c)
            withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) } }
            Toast.makeText(context, "Einstellungen exportiert (ohne Passwörter/Tokens)", Toast.LENGTH_LONG).show()
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val text = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)?.use { String(it.readBytes()) } } ?: return@launch
            val msg = runCatching { SettingsBackup.import(c, text) }.fold({ it }, { "Import fehlgeschlagen: ${it.message}" })
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }
    SectionCard("Benachrichtigungen") {
        SwitchRow("Nach erfolgreicher Synchronisierung", st.notifySuccess) { v -> update { it.copy(notifySuccess = v) } }
        SwitchRow("Bei Upload-Fehlern", st.notifyFailure) { v -> update { it.copy(notifyFailure = v) } }
    }
    SectionCard("Datenschutz") {
        Text(
            "• Keine Werbung, kein Tracking, keine Analyse-SDKs, kein Konto beim Anbieter.\n" +
                "• Scannen, Texterkennung, Benennung und PDF-Erstellung laufen auf dem Gerät.\n" +
                "• Daten verlassen das Gerät nur zu deinen eigenen Zielen (Paperless, NAS).\n" +
                "• Die NAS muss nicht öffentlich erreichbar sein – Heimnetz oder VPN genügen.\n" +
                "• Google Play-Dienste stellen das Scanner-Modul bereit; die Verarbeitung erfolgt lokal.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
    SectionCard("Einstellungen sichern") {
        Text("Exportiert Einstellungen, Profile (ohne Passwörter/Tokens) und Regeln als JSON.", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { exporter.launch("scanvault-einstellungen.json") }) { Text("Exportieren") }
            OutlinedButton(onClick = { importer.launch(arrayOf("application/json", "*/*")) }) { Text("Importieren") }
        }
    }
}
