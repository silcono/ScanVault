package de.scanvault.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import de.scanvault.AppContainer
import de.scanvault.core.model.TargetType
import de.scanvault.data.db.MetaKind
import de.scanvault.data.db.NasProfileEntity
import de.scanvault.data.db.PaperlessMode
import de.scanvault.data.db.PaperlessProfileEntity
import de.scanvault.data.repo.TestResult
import de.scanvault.ui.components.DropdownField
import de.scanvault.ui.components.RadioGroup
import de.scanvault.ui.components.SectionCard
import de.scanvault.ui.components.SubTopBar
import de.scanvault.ui.components.SwitchRow
import kotlinx.coroutines.launch

/** Gemeinsamer Ablauf: Test → ggf. Fingerabdruck bestätigen → speichern. */
@Composable
private fun TestResultView(result: TestResult?, testing: Boolean) {
    when {
        testing -> Row { CircularProgressIndicator(Modifier.padding(end = 12.dp)); Text("Teste Verbindung …") }
        result is TestResult.Ok -> Text("✓ ${result.message}", color = MaterialTheme.colorScheme.primary)
        result is TestResult.Failed -> Text("✗ ${result.message}", color = MaterialTheme.colorScheme.error)
        else -> Unit
    }
}

@Composable
private fun FingerprintDialog(title: String, text: String, onTrust: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onTrust) { Text("Vertrauen & speichern") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

// =========================================================================================== Paperless

@Composable
fun PaperlessProfileEditScreen(c: AppContainer, id: Long, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var p by remember { mutableStateOf(PaperlessProfileEntity(name = "Paperless", host = "", https = true)) }
    var loaded by remember { mutableStateOf(id == 0L) }
    var token by remember { mutableStateOf("") }
    var portText by remember { mutableStateOf("") }
    var isDefault by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<TestResult?>(null) }
    var testing by remember { mutableStateOf(false) }
    var metaInfo by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }

    LaunchedEffect(id) {
        if (id != 0L) c.db.profiles().paperless(id)?.let { p = it; portText = it.port?.toString() ?: "" }
        isDefault = c.settings.current().defaultPaperlessProfileId == id && id != 0L
        loaded = true
    }
    suspend fun metaCounts(pid: Long): String {
        val m = c.db.meta().forProfile(pid).groupingBy { it.kind }.eachCount()
        return "Cache: ${m[MetaKind.TAG] ?: 0} Tags, ${m[MetaKind.CORRESPONDENT] ?: 0} Korrespondenten, ${m[MetaKind.DOCUMENT_TYPE] ?: 0} Dokumententypen, " +
            "${m[MetaKind.STORAGE_PATH] ?: 0} Speicherpfade, ${m[MetaKind.CUSTOM_FIELD] ?: 0} Felder"
    }
    LaunchedEffect(p.id, p.lastMetaSync) { if (p.id != 0L) metaInfo = metaCounts(p.id) }

    fun current() = p.copy(port = portText.toIntOrNull(), host = p.host.trim().removePrefix("https://").removePrefix("http://").trimEnd('/'))

    suspend fun save(): Long {
        val newId = c.profiles.savePaperless(current(), token.takeIf { it.isNotBlank() })
        c.settings.update { s ->
            when {
                isDefault -> s.copy(defaultPaperlessProfileId = newId)
                s.defaultPaperlessProfileId == newId -> s.copy(defaultPaperlessProfileId = 0)
                else -> s
            }
        }
        p = c.db.profiles().paperless(newId) ?: p
        token = ""
        return newId
    }

    fun test() = scope.launch {
        testing = true; result = null
        if (p.id != 0L || token.isNotBlank()) {
            val savedId = save()
            result = c.profiles.testPaperless(c.db.profiles().paperless(savedId)!!, null)
            p = c.db.profiles().paperless(savedId) ?: p
            metaInfo = metaCounts(savedId)
        } else result = TestResult.Failed("API-Token fehlt")
        testing = false
    }

    Scaffold(topBar = {
        SubTopBar(if (id == 0L) "Paperless-Profil anlegen" else p.name, onBack) {
            if (p.id != 0L) IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, "Löschen") }
        }
    }) { pad ->
        if (!loaded) return@Scaffold
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionCard("Verbindung") {
                OutlinedTextField(p.name, { p = p.copy(name = it) }, Modifier.fillMaxWidth(), label = { Text("Profilname") }, singleLine = true)
                SwitchRow("HTTPS verwenden", p.https, if (p.https) "Empfohlen" else "⚠ Unverschlüsselt – Token und Dokumente sind im Netz mitlesbar. Nur im vertrauenswürdigen Heimnetz verwenden.") {
                    p = p.copy(https = it)
                }
                OutlinedTextField(p.host, { p = p.copy(host = it) }, Modifier.fillMaxWidth(), label = { Text("Server (IP oder Hostname)") },
                    placeholder = { Text("192.168.1.10 oder paperless.local") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(portText, { portText = it.filter(Char::isDigit) }, Modifier.weight(1f), label = { Text("Port") },
                        placeholder = { Text(if (p.https) "443" else "80") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(p.basePath, { p = p.copy(basePath = it) }, Modifier.weight(1f), label = { Text("Unterpfad (optional)") }, singleLine = true)
                }
                OutlinedTextField(
                    token, { token = it }, Modifier.fillMaxWidth(), label = { Text("API-Token") }, singleLine = true,
                    placeholder = { Text(if (p.tokenCipher.isNotEmpty()) "gespeichert – leer lassen für unverändert" else "aus Paperless: Profil → API-Token") },
                    visualTransformation = PasswordVisualTransformation(),
                )
                Text("Adresse: ${current().baseUrl()}", style = MaterialTheme.typography.bodySmall)
                p.pinnedCertSha256?.let {
                    Text("Vertrautes Zertifikat (SHA-256): $it", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { p = p.copy(pinnedCertSha256 = null) }) { Text("Zertifikatsvertrauen entfernen") }
                }
            }
            SectionCard("Standardverhalten") {
                RadioGroup(PaperlessMode.entries, p.defaultMode, { it.label }) { p = p.copy(defaultMode = it) }
                SwitchRow("Standardziel", isDefault, "Wird verwendet, wenn keine Regel ein Ziel festlegt") { isDefault = it }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { test() }, enabled = !testing && p.host.isNotBlank()) { Text("Speichern & testen") }
                OutlinedButton(onClick = { scope.launch { save(); onBack() } }, enabled = p.host.isNotBlank()) { Text("Speichern") }
            }
            TestResultView(result, testing)
            if (p.id != 0L) {
                SectionCard("Metadaten (offline verfügbar)") {
                    Text(metaInfo ?: "…", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { scope.launch {
                        val r = c.profiles.refreshMetadata(p.id)
                        metaInfo = if (r.startsWith("Fehler")) r else metaCounts(p.id)
                    } }) { Text("Metadaten aktualisieren") }
                }
            }
            Spacer(Modifier.height(40.dp))
        }
    }

    (result as? TestResult.CertificateUnknown)?.let { r ->
        FingerprintDialog(
            "Unbekanntes Zertifikat",
            "Der Server verwendet ein Zertifikat, dem Android nicht vertraut (z. B. selbstsigniert).\n\n${r.subject}\n\nSHA-256:\n${r.sha256}\n\n" +
                "Vergleiche den Fingerabdruck mit dem Zertifikat auf deinem Server. Nur bei Übereinstimmung vertrauen.",
            onTrust = { p = p.copy(pinnedCertSha256 = r.sha256); result = null; test() },
            onDismiss = { result = TestResult.Failed("Zertifikat nicht bestätigt") },
        )
    }
    if (confirmDelete) DeleteProfileDialog(onDismiss = { confirmDelete = false }) {
        scope.launch {
            c.db.profiles().deletePaperless(p)
            c.db.meta().clear(p.id)
            if (c.settings.current().defaultPaperlessProfileId == p.id) c.settings.update { it.copy(defaultPaperlessProfileId = 0) }
            c.requestSync(manual = false) // offene Jobs → "Manuelle Prüfung: Profil gelöscht"
            onBack()
        }
    }
}

@Composable
private fun DeleteProfileDialog(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Profil löschen?") },
        text = { Text("Offene Uploads zu diesem Ziel werden zur manuellen Prüfung markiert. Lokale Dokumente bleiben erhalten.") },
        confirmButton = { TextButton(onClick = { onDismiss(); onConfirm() }) { Text("Löschen") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

// =========================================================================================== NAS

@Composable
fun NasProfileEditScreen(c: AppContainer, id: Long, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var p by remember { mutableStateOf(NasProfileEntity(name = "NAS", protocol = TargetType.SMB, host = "", port = 445)) }
    var loaded by remember { mutableStateOf(id == 0L) }
    var password by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var portText by remember { mutableStateOf("445") }
    var isDefault by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<TestResult?>(null) }
    var testing by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    LaunchedEffect(id) {
        if (id != 0L) c.db.profiles().nas(id)?.let { p = it; portText = it.port.toString() }
        isDefault = c.settings.current().defaultNasProfileId == id && id != 0L
        loaded = true
    }

    suspend fun save(): Long {
        val cur = p.copy(port = portText.toIntOrNull() ?: p.protocol.defaultPort, host = p.host.trim())
        val newId = c.profiles.saveNas(cur, password.takeIf { it.isNotEmpty() }, key.takeIf { it.isNotBlank() })
        c.settings.update { s ->
            when {
                isDefault -> s.copy(defaultNasProfileId = newId)
                s.defaultNasProfileId == newId -> s.copy(defaultNasProfileId = 0)
                else -> s
            }
        }
        p = c.db.profiles().nas(newId) ?: p
        password = ""; key = ""
        return newId
    }

    fun test() = scope.launch {
        testing = true; result = null
        val savedId = save()
        result = c.profiles.testNas(c.db.profiles().nas(savedId)!!, null, null)
        testing = false
    }

    Scaffold(topBar = {
        SubTopBar(if (id == 0L) "NAS-Profil anlegen" else p.name, onBack) {
            if (p.id != 0L) IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, "Löschen") }
        }
    }) { pad ->
        if (!loaded) return@Scaffold
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionCard("Verbindung") {
                OutlinedTextField(p.name, { p = p.copy(name = it) }, Modifier.fillMaxWidth(), label = { Text("Profilname") }, singleLine = true)
                DropdownField("Protokoll", p.protocol, TargetType.entries.filter { it.isNas }, { it.label }) { t ->
                    p = p.copy(protocol = t); portText = t.defaultPort.toString()
                }
                if (p.protocol == TargetType.FTP) {
                    Text("⚠ FTP überträgt Passwort und Dokumente unverschlüsselt. Bevorzuge SFTP, FTPS oder SMB 3.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(p.host, { p = p.copy(host = it) }, Modifier.weight(2f), label = { Text("Server") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                    OutlinedTextField(portText, { portText = it.filter(Char::isDigit) }, Modifier.weight(1f), label = { Text("Port") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                OutlinedTextField(p.username, { p = p.copy(username = it) }, Modifier.fillMaxWidth(), label = { Text(if (p.protocol == TargetType.SMB) "Benutzer (optional DOMÄNE\\Benutzer)" else "Benutzer") }, singleLine = true)
                OutlinedTextField(
                    password, { password = it }, Modifier.fillMaxWidth(), singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    label = { Text(if (p.protocol == TargetType.SFTP) "Passwort bzw. Schlüssel-Passphrase" else "Passwort") },
                    placeholder = { Text(if (p.passwordCipher.isNotEmpty()) "gespeichert – leer lassen für unverändert" else "") },
                )
                if (p.protocol == TargetType.SFTP) {
                    OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth().height(120.dp), label = { Text("Privater SSH-Schlüssel (optional, OpenSSH/PEM)") },
                        placeholder = { Text(if (p.privateKeyCipher.isNotEmpty()) "gespeichert – leer lassen für unverändert" else "-----BEGIN OPENSSH PRIVATE KEY----- …") })
                    p.hostKeyFingerprint?.let { Text("Vertrauter Host-Schlüssel: SHA256:$it", style = MaterialTheme.typography.bodySmall) }
                }
                if (p.protocol == TargetType.SMB) {
                    OutlinedTextField(p.shareName, { p = p.copy(shareName = it.trim('/', '\\')) }, Modifier.fillMaxWidth(), label = { Text("Freigabename") }, placeholder = { Text("z. B. Dokumente") }, singleLine = true)
                    SwitchRow("SMB-3-Verschlüsselung erzwingen", p.smbEncrypt, "Server muss SMB 3 mit Verschlüsselung unterstützen") { p = p.copy(smbEncrypt = it) }
                }
                if (p.protocol == TargetType.FTPS) p.pinnedCertSha256?.let {
                    Text("Vertrautes Zertifikat: $it", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { p = p.copy(pinnedCertSha256 = null) }) { Text("Zertifikatsvertrauen entfernen") }
                }
            }
            SectionCard("Ablage") {
                OutlinedTextField(p.baseDir, { p = p.copy(baseDir = it) }, Modifier.fillMaxWidth(), label = { Text("Zielverzeichnis") },
                    placeholder = { Text(if (p.isConsumeFolder) "paperless/consume" else "Dokumente") }, singleLine = true)
                OutlinedTextField(p.pathTemplate, { p = p.copy(pathTemplate = it) }, Modifier.fillMaxWidth(), label = { Text("Dynamischer Unterordner (optional)") },
                    placeholder = { Text("{Typordner}/{Jahr}") }, singleLine = true)
                Text("Platzhalter: {Typordner} (Rechnungen, Versicherungen …), {Typ}, {Jahr}, {Monat}, {Absender}. Beispiel: Dokumente/{Typordner}/{Jahr} → Dokumente/Rechnungen/2026",
                    style = MaterialTheme.typography.bodySmall)
                SwitchRow("Paperless-Consume-Ordner", p.isConsumeFolder, "Dateien werden als versteckte .part-Datei geschrieben und erst nach vollständiger Übertragung umbenannt") {
                    p = p.copy(isConsumeFolder = it)
                }
                SwitchRow("Standardziel", isDefault, "Wird verwendet, wenn keine Regel ein Ziel festlegt") { isDefault = it }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { test() }, enabled = !testing && p.host.isNotBlank()) { Text("Speichern & testen") }
                OutlinedButton(onClick = { scope.launch { save(); onBack() } }, enabled = p.host.isNotBlank()) { Text("Speichern") }
            }
            TestResultView(result, testing)
            Spacer(Modifier.height(40.dp))
        }
    }

    when (val r = result) {
        is TestResult.CertificateUnknown -> FingerprintDialog(
            "Unbekanntes Zertifikat", "${r.subject}\n\nSHA-256:\n${r.sha256}\n\nNur vertrauen, wenn der Fingerabdruck mit dem deines Servers übereinstimmt.",
            onTrust = { p = p.copy(pinnedCertSha256 = r.sha256); result = null; test() },
            onDismiss = { result = TestResult.Failed("Zertifikat nicht bestätigt") },
        )
        is TestResult.HostKeyUnknown -> FingerprintDialog(
            "Unbekannter SSH-Host", "Typ: ${r.type}\nSHA256:${r.fingerprint}\n\nVergleiche mit `ssh-keygen -lf` auf dem Server. Nur bei Übereinstimmung vertrauen.",
            onTrust = { p = p.copy(hostKeyFingerprint = r.fingerprint); result = null; test() },
            onDismiss = { result = TestResult.Failed("Host-Schlüssel nicht bestätigt") },
        )
        else -> Unit
    }
    if (confirmDelete) DeleteProfileDialog(onDismiss = { confirmDelete = false }) {
        scope.launch {
            c.db.profiles().deleteNas(p)
            if (c.settings.current().defaultNasProfileId == p.id) c.settings.update { it.copy(defaultNasProfileId = 0) }
            c.requestSync(manual = false)
            onBack()
        }
    }
}
