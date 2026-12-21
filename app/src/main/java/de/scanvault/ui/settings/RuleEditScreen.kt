package de.scanvault.ui.settings

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.dp
import de.scanvault.AppContainer
import de.scanvault.core.model.DocType
import de.scanvault.core.rules.Rule
import de.scanvault.core.rules.RuleActions
import de.scanvault.core.rules.RuleCondition
import de.scanvault.core.rules.RuleField
import de.scanvault.ui.components.DropdownField
import de.scanvault.ui.components.SectionCard
import de.scanvault.ui.components.SubTopBar
import de.scanvault.ui.components.SwitchRow
import kotlinx.coroutines.launch
import java.util.UUID

@Composable
fun RuleEditScreen(c: AppContainer, id: String, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val paperless by c.db.profiles().observePaperless().collectAsState(initial = emptyList())
    val nas by c.db.profiles().observeNas().collectAsState(initial = emptyList())
    var rule by remember {
        mutableStateOf(Rule(UUID.randomUUID().toString(), "Neue Regel", conditions = listOf(RuleCondition(RuleField.TYPE, DocType.RECHNUNG.name)), actions = RuleActions()))
    }
    var position by remember { mutableStateOf(Int.MAX_VALUE) }
    var tagsText by remember { mutableStateOf("") }
    LaunchedEffect(id) {
        val all = c.documents.rules()
        position = all.size
        all.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.let { i -> rule = all[i]; position = i; tagsText = all[i].actions.paperlessTags.joinToString(", ") }
    }
    val a = rule.actions
    fun setActions(t: (RuleActions) -> RuleActions) { rule = rule.copy(actions = t(rule.actions)) }

    Scaffold(topBar = {
        SubTopBar(rule.name, onBack) {
            if (id != "new") IconButton(onClick = { scope.launch { c.db.rules().delete(rule.id); onBack() } }) { Icon(Icons.Filled.Delete, "Löschen") }
        }
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionCard {
                OutlinedTextField(rule.name, { rule = rule.copy(name = it) }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
                SwitchRow("Aktiv", rule.enabled) { rule = rule.copy(enabled = it) }
                SwitchRow("Alle Bedingungen müssen zutreffen", rule.matchAll, if (rule.matchAll) "UND-Verknüpfung" else "ODER: eine Bedingung genügt") { rule = rule.copy(matchAll = it) }
            }
            SectionCard("Wenn …") {
                rule.conditions.forEachIndexed { i, cond ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        DropdownField("Feld", cond.field, RuleField.entries, { it.label }, Modifier.weight(1f)) { f ->
                            rule = rule.copy(conditions = rule.conditions.toMutableList().also { it[i] = RuleCondition(f, if (f == RuleField.TYPE) DocType.RECHNUNG.name else "") })
                        }
                        if (cond.field == RuleField.TYPE) {
                            DropdownField("Typ", DocType.entries.firstOrNull { it.name == cond.value } ?: DocType.SONSTIGES, DocType.entries, { it.label }, Modifier.weight(1f)) { t ->
                                rule = rule.copy(conditions = rule.conditions.toMutableList().also { it[i] = cond.copy(value = t.name) })
                            }
                        } else {
                            OutlinedTextField(cond.value, { v -> rule = rule.copy(conditions = rule.conditions.toMutableList().also { it[i] = cond.copy(value = v) }) },
                                Modifier.weight(1f), label = { Text(if (cond.field == RuleField.SENDER) "enthält" else "Wort") }, singleLine = true)
                        }
                        IconButton(onClick = { rule = rule.copy(conditions = rule.conditions.filterIndexed { j, _ -> j != i }) }) { Icon(Icons.Filled.Close, "Entfernen") }
                    }
                }
                OutlinedButton(onClick = { rule = rule.copy(conditions = rule.conditions + RuleCondition(RuleField.KEYWORD, "")) }) { Text("Bedingung hinzufügen") }
            }
            SectionCard("… dann") {
                Text("An diese Ziele senden", style = MaterialTheme.typography.labelLarge)
                paperless.forEach { p ->
                    CheckRow("${p.name} (Paperless)", p.id in a.paperlessProfileIds) { on ->
                        setActions { it.copy(paperlessProfileIds = if (on) it.paperlessProfileIds + p.id else it.paperlessProfileIds - p.id) }
                    }
                }
                nas.forEach { p ->
                    CheckRow("${p.name} (${p.protocol.label})", p.id in a.nasProfileIds) { on ->
                        setActions { it.copy(nasProfileIds = if (on) it.nasProfileIds + p.id else it.nasProfileIds - p.id) }
                    }
                }
                if (a.nasProfileIds.isNotEmpty()) {
                    OutlinedTextField(a.nasPathTemplate.orEmpty(), { v -> setActions { it.copy(nasPathTemplate = v.ifBlank { null }) } }, Modifier.fillMaxWidth(),
                        label = { Text("NAS-Unterordner (überschreibt Profil)") }, placeholder = { Text("{Typordner}/{Jahr}") }, singleLine = true)
                }
                OutlinedTextField(tagsText, { tagsText = it; setActions { a2 -> a2.copy(paperlessTags = it.split(',').map(String::trim).filter(String::isNotEmpty)) } },
                    Modifier.fillMaxWidth(), label = { Text("Paperless-Tags (kommagetrennt)") }, singleLine = true)
                OutlinedTextField(a.paperlessDocumentType.orEmpty(), { v -> setActions { it.copy(paperlessDocumentType = v.ifBlank { null }) } }, Modifier.fillMaxWidth(),
                    label = { Text("Paperless-Dokumententyp") }, singleLine = true)
                OutlinedTextField(a.paperlessCorrespondent.orEmpty(), { v -> setActions { it.copy(paperlessCorrespondent = v.ifBlank { null }) } }, Modifier.fillMaxWidth(),
                    label = { Text("Paperless-Korrespondent") }, singleLine = true)
            }
            Button(onClick = { scope.launch { c.documents.saveRule(rule, position); onBack() } }, enabled = rule.conditions.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                Text("Regel speichern")
            }
            Spacer(Modifier.height(40.dp))
        }
    }
}

@Composable
private fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChange)
        Text(label)
    }
}
