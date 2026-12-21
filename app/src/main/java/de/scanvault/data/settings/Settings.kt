package de.scanvault.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import de.scanvault.core.naming.FileNamer
import de.scanvault.core.sync.NetworkMode
import de.scanvault.core.sync.SyncPolicy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable

enum class ThemeMode(val label: String) { SYSTEM("System"), LIGHT("Hell"), DARK("Dunkel") }

/** PDF-Qualitätsstufen: maximale Kantenlänge in Pixeln und JPEG-Qualität. */
enum class PdfQuality(val label: String, val maxEdge: Int, val jpegQuality: Int) {
    ORIGINAL("Originalqualität", Int.MAX_VALUE, 95),
    HIGH("Hoch (300 dpi)", 3508, 85),
    BALANCED("Ausgewogen (200 dpi)", 2339, 75),
    SMALL("Optimierte Dateigröße (150 dpi)", 1754, 60),
}

@Serializable
data class AppSettings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val fileNameTemplate: String = FileNamer.DEFAULT_TEMPLATE,
    val transliterate: Boolean = true,
    val pdfQuality: PdfQuality = PdfQuality.BALANCED,
    val ocrEnabled: Boolean = true,
    val barcodeEnabled: Boolean = true,
    val networkMode: NetworkMode = NetworkMode.HOME_ONLY,
    val allowVpn: Boolean = true,
    val allowMobile: Boolean = false,
    val requireCharging: Boolean = false,
    val manualOnly: Boolean = false,
    val deleteAfterArchive: Boolean = false,
    /** Aufbewahrung lokaler Kopien nach Archivierung in Tagen; 0 = unbegrenzt. */
    val retentionDays: Int = 0,
    val biometricLock: Boolean = false,
    val notifySuccess: Boolean = true,
    val notifyFailure: Boolean = true,
    /** Ziele, die verwendet werden, wenn keine Regel greift. */
    val defaultPaperlessProfileId: Long = 0,
    val defaultNasProfileId: Long = 0,
    val batchAutoQueue: Boolean = true,
    val holdUncertain: Boolean = true,
    val scannerGalleryImport: Boolean = true,
    val counter: Int = 1,
    val lastSyncAt: Long = 0,
    val lastSyncResult: String = "",
) {
    val syncPolicy: SyncPolicy get() = SyncPolicy(networkMode, allowVpn, allowMobile, requireCharging, manualOnly)
}

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore("settings")

class SettingsRepository(private val context: Context) {
    private object K {
        val theme = stringPreferencesKey("theme")
        val template = stringPreferencesKey("template")
        val translit = booleanPreferencesKey("translit")
        val quality = stringPreferencesKey("pdf_quality")
        val ocr = booleanPreferencesKey("ocr")
        val barcode = booleanPreferencesKey("barcode")
        val netMode = stringPreferencesKey("net_mode")
        val vpn = booleanPreferencesKey("vpn")
        val mobile = booleanPreferencesKey("mobile")
        val charging = booleanPreferencesKey("charging")
        val manual = booleanPreferencesKey("manual")
        val deleteAfter = booleanPreferencesKey("delete_after")
        val retention = intPreferencesKey("retention")
        val bio = booleanPreferencesKey("bio")
        val notifyOk = booleanPreferencesKey("notify_ok")
        val notifyFail = booleanPreferencesKey("notify_fail")
        val defPaperless = longPreferencesKey("def_paperless")
        val defNas = longPreferencesKey("def_nas")
        val batchQueue = booleanPreferencesKey("batch_queue")
        val holdUncertain = booleanPreferencesKey("hold_uncertain")
        val gallery = booleanPreferencesKey("gallery")
        val counter = intPreferencesKey("counter")
        val lastSync = longPreferencesKey("last_sync")
        val lastSyncResult = stringPreferencesKey("last_sync_result")
    }

    val flow: Flow<AppSettings> = context.dataStore.data.map { p ->
        val d = AppSettings()
        AppSettings(
            theme = p[K.theme]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: d.theme,
            fileNameTemplate = p[K.template] ?: d.fileNameTemplate,
            transliterate = p[K.translit] ?: d.transliterate,
            pdfQuality = p[K.quality]?.let { runCatching { PdfQuality.valueOf(it) }.getOrNull() } ?: d.pdfQuality,
            ocrEnabled = p[K.ocr] ?: d.ocrEnabled,
            barcodeEnabled = p[K.barcode] ?: d.barcodeEnabled,
            networkMode = p[K.netMode]?.let { runCatching { NetworkMode.valueOf(it) }.getOrNull() } ?: d.networkMode,
            allowVpn = p[K.vpn] ?: d.allowVpn,
            allowMobile = p[K.mobile] ?: d.allowMobile,
            requireCharging = p[K.charging] ?: d.requireCharging,
            manualOnly = p[K.manual] ?: d.manualOnly,
            deleteAfterArchive = p[K.deleteAfter] ?: d.deleteAfterArchive,
            retentionDays = p[K.retention] ?: d.retentionDays,
            biometricLock = p[K.bio] ?: d.biometricLock,
            notifySuccess = p[K.notifyOk] ?: d.notifySuccess,
            notifyFailure = p[K.notifyFail] ?: d.notifyFailure,
            defaultPaperlessProfileId = p[K.defPaperless] ?: d.defaultPaperlessProfileId,
            defaultNasProfileId = p[K.defNas] ?: d.defaultNasProfileId,
            batchAutoQueue = p[K.batchQueue] ?: d.batchAutoQueue,
            holdUncertain = p[K.holdUncertain] ?: d.holdUncertain,
            scannerGalleryImport = p[K.gallery] ?: d.scannerGalleryImport,
            counter = p[K.counter] ?: d.counter,
            lastSyncAt = p[K.lastSync] ?: d.lastSyncAt,
            lastSyncResult = p[K.lastSyncResult] ?: d.lastSyncResult,
        )
    }

    suspend fun current(): AppSettings = flow.first()

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        context.dataStore.edit { p ->
            val cur = flow.first()
            val n = transform(cur)
            p[K.theme] = n.theme.name
            p[K.template] = n.fileNameTemplate
            p[K.translit] = n.transliterate
            p[K.quality] = n.pdfQuality.name
            p[K.ocr] = n.ocrEnabled
            p[K.barcode] = n.barcodeEnabled
            p[K.netMode] = n.networkMode.name
            p[K.vpn] = n.allowVpn
            p[K.mobile] = n.allowMobile
            p[K.charging] = n.requireCharging
            p[K.manual] = n.manualOnly
            p[K.deleteAfter] = n.deleteAfterArchive
            p[K.retention] = n.retentionDays
            p[K.bio] = n.biometricLock
            p[K.notifyOk] = n.notifySuccess
            p[K.notifyFail] = n.notifyFailure
            p[K.defPaperless] = n.defaultPaperlessProfileId
            p[K.defNas] = n.defaultNasProfileId
            p[K.batchQueue] = n.batchAutoQueue
            p[K.holdUncertain] = n.holdUncertain
            p[K.gallery] = n.scannerGalleryImport
            p[K.counter] = n.counter
            p[K.lastSync] = n.lastSyncAt
            p[K.lastSyncResult] = n.lastSyncResult
        }
    }

    /** Liefert die nächste fortlaufende Nummer und zählt hoch. */
    suspend fun nextCounter(): Int {
        var value = 1
        context.dataStore.edit { p ->
            value = p[K.counter] ?: 1
            p[K.counter] = value + 1
        }
        return value
    }
}
