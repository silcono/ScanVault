package de.scanvault.ui.settings

import de.scanvault.AppContainer
import de.scanvault.core.rules.Rule
import de.scanvault.data.repo.NasProfileExport
import de.scanvault.data.repo.PaperlessProfileExport
import de.scanvault.data.settings.AppSettings
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Export/Import nicht sensibler Einstellungen. Passwörter, Tokens, Schlüssel und Zertifikats-Pins werden nie exportiert. */
@Serializable
data class BackupFile(
    val format: Int = 1,
    val settings: AppSettings,
    val paperlessProfiles: List<PaperlessProfileExport>,
    val nasProfiles: List<NasProfileExport>,
    val rules: List<Rule>,
)

object SettingsBackup {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }

    suspend fun export(c: AppContainer): String {
        val (p, n) = c.profiles.exportProfiles()
        // Profil-IDs in Einstellungen/Regeln gelten nur auf diesem Gerät → neutralisieren
        val s = c.settings.current().copy(defaultPaperlessProfileId = 0, defaultNasProfileId = 0, lastSyncAt = 0, lastSyncResult = "", counter = 1)
        val rules = c.documents.rules().map { it.copy(actions = it.actions.copy(paperlessProfileIds = emptyList(), nasProfileIds = emptyList())) }
        return json.encodeToString(BackupFile(settings = s, paperlessProfiles = p, nasProfiles = n, rules = rules))
    }

    suspend fun import(c: AppContainer, text: String): String {
        val b = json.decodeFromString<BackupFile>(text)
        val cur = c.settings.current()
        c.settings.update {
            b.settings.copy(
                defaultPaperlessProfileId = cur.defaultPaperlessProfileId, defaultNasProfileId = cur.defaultNasProfileId,
                lastSyncAt = cur.lastSyncAt, lastSyncResult = cur.lastSyncResult, counter = cur.counter,
            )
        }
        c.profiles.importProfiles(b.paperlessProfiles, b.nasProfiles)
        val existing = c.documents.rules().map { it.id }.toSet()
        var pos = existing.size
        b.rules.filter { it.id !in existing }.forEach { c.documents.saveRule(it, pos++) }
        return "Importiert: ${b.paperlessProfiles.size + b.nasProfiles.size} Profile (Zugangsdaten bitte neu eingeben), ${b.rules.size} Regeln"
    }
}
