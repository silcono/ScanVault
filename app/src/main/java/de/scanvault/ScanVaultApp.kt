package de.scanvault

import android.app.Application
import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import de.scanvault.data.db.AppDatabase
import de.scanvault.data.db.ProcessingState
import de.scanvault.data.files.DocumentStorage
import de.scanvault.data.repo.DocumentRepository
import de.scanvault.data.repo.ProfileRepository
import de.scanvault.data.settings.SettingsRepository
import de.scanvault.ocr.MlKitOcrEngine
import de.scanvault.pdf.PdfBuilder
import de.scanvault.security.KeystoreSecretCipher
import de.scanvault.security.SecretCipher
import de.scanvault.sync.NetworkMonitor
import de.scanvault.sync.Notifier
import de.scanvault.sync.SyncEngine
import de.scanvault.sync.SyncScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/** Manuelle Dependency Injection – ein Container pro Prozess. */
class AppContainer(val context: Context) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val db: AppDatabase by lazy { AppDatabase.create(context) }
    val storage by lazy { DocumentStorage(context) }
    val settings by lazy { SettingsRepository(context) }
    val secrets: SecretCipher by lazy { KeystoreSecretCipher() }
    val network by lazy { NetworkMonitor(context) }
    private val pdf by lazy { PdfBuilder(context) }
    val documents by lazy { DocumentRepository(context, db, storage, settings, MlKitOcrEngine()) { pdf } }
    val profiles by lazy { ProfileRepository(db, secrets) }
    val syncMutex = Mutex()

    fun syncEngine(onProgress: suspend (String, Float) -> Unit = { _, _ -> }) = SyncEngine(
        db = db, storage = storage, secrets = secrets, settings = { settings.current() },
        networkState = { network.state() }, onProgress = onProgress,
    )

    fun requestSync(manual: Boolean) = appScope.launch {
        SyncScheduler.syncNow(context, settings.current(), manual)
    }

    fun requestProcessing() = ProcessingWorker.enqueue(context)
}

class ScanVaultApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        Notifier.ensureChannels(this)
        container.appScope.launch {
            // Periodischen Sync an Einstellungen koppeln (Netz, Laden, manuell)
            container.settings.flow
                .map { Triple(it.allowMobile, it.requireCharging, it.manualOnly) }
                .distinctUntilChanged()
                .collect { SyncScheduler.schedulePeriodic(this@ScanVaultApp, container.settings.current()) }
        }
        container.appScope.launch {
            // Nach Prozess-Kill unfertige Verarbeitung fortsetzen und ausstehende Uploads anstoßen
            if (container.db.documents().pendingProcessing().isNotEmpty()) container.requestProcessing()
            SyncScheduler.syncNow(this@ScanVaultApp, container.settings.current(), manual = false)
        }
    }
}

/** Verarbeitet alle Dokumente mit Status PENDING (OCR, Benennung, PDF). Überlebt Prozessende. */
class ProcessingWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as ScanVaultApp).container
        var anyQueued = false
        repeat(3) { // neue Dokumente können während der Verarbeitung hinzukommen
            val pending = c.db.documents().pendingProcessing()
            if (pending.isEmpty()) return@repeat
            for (d in pending) {
                c.documents.process(d.id)
                val doc = c.db.documents().get(d.id) ?: continue
                // Stapelscan: automatisch einreihen (unsichere Dokumente optional zurückhalten)
                val s = c.settings.current()
                if (doc.batchId != null && !doc.confirmed && s.batchAutoQueue && doc.processing == ProcessingState.DONE &&
                    !(s.holdUncertain && doc.needsReview)
                ) {
                    val withRules = c.documents.applyRuleMetadata(doc)
                    c.db.documents().update(withRules.copy(confirmed = true))
                    val targets = c.documents.suggestedTargets(withRules)
                    if (targets.isNotEmpty()) { c.documents.enqueue(doc.id, targets); anyQueued = true }
                }
            }
        }
        if (anyQueued) SyncScheduler.syncNow(applicationContext, c.settings.current(), manual = false)
        return Result.success()
    }

    companion object {
        fun enqueue(context: Context) {
            val req = OneTimeWorkRequestBuilder<ProcessingWorker>().setConstraints(Constraints.NONE).build()
            WorkManager.getInstance(context).enqueueUniqueWork("processing", ExistingWorkPolicy.APPEND_OR_REPLACE, req)
        }
    }
}
