package de.scanvault.sync

import de.scanvault.core.model.TargetType
import de.scanvault.core.model.UploadStatus
import de.scanvault.core.naming.NamingFacts
import de.scanvault.core.naming.PathTemplate
import de.scanvault.core.sync.Backoff
import de.scanvault.core.sync.NetworkState
import de.scanvault.core.sync.PaperlessTaskInterpreter
import de.scanvault.core.sync.PolicyDecision
import de.scanvault.core.sync.SyncPolicyEvaluator
import de.scanvault.core.sync.TaskOutcome
import de.scanvault.data.db.AppDatabase
import de.scanvault.data.db.DocumentEntity
import de.scanvault.data.db.MetaKind
import de.scanvault.data.db.NasProfileEntity
import de.scanvault.data.db.PaperlessMetaEntity
import de.scanvault.data.db.PaperlessMode
import de.scanvault.data.db.PaperlessProfileEntity
import de.scanvault.data.db.UploadJobEntity
import de.scanvault.data.files.DocumentStorage
import de.scanvault.data.settings.AppSettings
import de.scanvault.security.SafeLog
import de.scanvault.security.SecretCipher
import de.scanvault.security.UntrustedCertificateException
import de.scanvault.transfer.Connections
import de.scanvault.transfer.refreshPaperlessMetadata
import de.scanvault.transfer.nas.HostKeyUnknownException
import de.scanvault.transfer.nas.NasAuthException
import de.scanvault.transfer.nas.NasClient
import de.scanvault.transfer.nas.NasClientFactory
import de.scanvault.transfer.nas.NasConnection
import de.scanvault.transfer.nas.NasUploader
import de.scanvault.transfer.nas.joinPath
import de.scanvault.transfer.paperless.PaperlessClient
import de.scanvault.transfer.paperless.PaperlessConnection
import de.scanvault.transfer.paperless.PaperlessException
import de.scanvault.transfer.paperless.TaskInfo
import de.scanvault.transfer.paperless.UploadFields
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class SyncReport(
    val archived: Int = 0,
    val processing: Int = 0,
    val failed: Int = 0,
    val waiting: Int = 0,
    val review: Int = 0,
    val message: String = "",
    val archivedTitles: List<String> = emptyList(),
    val failedTitles: List<String> = emptyList(),
)

/**
 * Herzstück der Offline-Warteschlange. Läuft im [SyncWorker] (unique work → nie parallel).
 * Alle Zustandswechsel stehen sofort in Room, sodass ein Prozess-Kill jederzeit sicher ist.
 */
class SyncEngine(
    private val db: AppDatabase,
    private val storage: DocumentStorage,
    private val secrets: SecretCipher,
    private val settings: suspend () -> AppSettings,
    private val networkState: () -> NetworkState,
    private val paperlessFactory: (PaperlessConnection) -> PaperlessClient = { PaperlessClient(it) },
    private val nasFactory: (NasConnection) -> NasClient = { NasClientFactory.create(it) },
    private val nasReachable: (String, Int) -> Boolean = { h, p -> NasClientFactory.isReachable(h, p) },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val pollDelayMs: Long = 2_000,
    private val pollAttempts: Int = 5,
    private val onProgress: suspend (String, Float) -> Unit = { _, _ -> },
) {
    private val jobs get() = db.jobs()
    private val docs get() = db.documents()

    private class Tally {
        var archived = 0; var processing = 0; var failed = 0; var waiting = 0; var review = 0
        val archivedTitles = mutableListOf<String>(); val failedTitles = mutableListOf<String>()
    }

    suspend fun run(manual: Boolean): SyncReport = withContext(Dispatchers.IO) {
        recoverInterrupted()
        val s = settings()
        val pending = jobs.withStatus(
            listOf(UploadStatus.READY, UploadStatus.WAITING_FOR_CONNECTION, UploadStatus.FAILED, UploadStatus.PROCESSING)
        )
        val tally = Tally()
        if (pending.isEmpty()) {
            cleanup(s)
            return@withContext SyncReport(message = "Keine ausstehenden Uploads")
        }

        val decision = SyncPolicyEvaluator.evaluate(s.syncPolicy, networkState(), manual)
        if (decision is PolicyDecision.Blocked) {
            jobs.moveAll(listOf(UploadStatus.READY), UploadStatus.WAITING_FOR_CONNECTION)
            refreshDocuments(pending.map { it.documentId }.toSet())
            return@withContext SyncReport(waiting = pending.size, message = decision.reason)
        }

        val groups = pending.groupBy { it.targetType to it.profileId }
        for ((key, groupJobs) in groups) {
            val (type, profileId) = key
            if (type == TargetType.PAPERLESS) processPaperlessGroup(profileId, groupJobs, manual, tally)
            else processNasGroup(profileId, groupJobs, manual, tally)
        }
        refreshDocuments(pending.map { it.documentId }.toSet())
        cleanup(s)
        SyncReport(
            tally.archived, tally.processing, tally.failed, tally.waiting, tally.review,
            message = buildString {
                append("${tally.archived} archiviert")
                if (tally.processing > 0) append(", ${tally.processing} in Verarbeitung")
                if (tally.waiting > 0) append(", ${tally.waiting} wartend")
                if (tally.failed > 0) append(", ${tally.failed} fehlgeschlagen")
                if (tally.review > 0) append(", ${tally.review} zur Prüfung")
            },
            archivedTitles = tally.archivedTitles, failedTitles = tally.failedTitles,
        )
    }

    /** Jobs, die beim letzten Lauf mitten im Upload abgebrochen wurden (Prozess-Kill, Neustart). */
    private suspend fun recoverInterrupted() {
        for (j in jobs.withStatus(listOf(UploadStatus.UPLOADING))) {
            jobs.update(
                j.copy(
                    status = UploadStatus.READY,
                    uncertain = j.targetType == TargetType.PAPERLESS || j.uncertain,
                    lastError = "Upload wurde unterbrochen – Ergebnis wird geprüft",
                    updatedAt = clock(),
                )
            )
        }
    }

    private fun due(j: UploadJobEntity, manual: Boolean) =
        manual || j.status != UploadStatus.FAILED || j.nextAttemptAt <= clock()

    // ======================================================================== Paperless

    private suspend fun processPaperlessGroup(profileId: Long, group: List<UploadJobEntity>, manual: Boolean, t: Tally) {
        val profile = db.profiles().paperless(profileId)
        if (profile == null) {
            group.forEach { review(it, "Paperless-Profil wurde gelöscht", t) }
            return
        }
        val client = paperlessFactory(connection(profile))
        if (!client.isReachable()) {
            group.filter { it.status != UploadStatus.PROCESSING }.forEach { waiting(it, "${profile.name} nicht erreichbar", t) }
            group.filter { it.status == UploadStatus.PROCESSING }.forEach { t.processing++ }
            return
        }
        // Metadaten-Cache auffrischen, wenn älter als 12 h
        if ((profile.lastMetaSync ?: 0) < clock() - 12 * 3600_000L) runCatching { refreshMetadata(profile, client) }

        for (job in group.sortedBy { it.createdAt }) {
            if (job.status == UploadStatus.PROCESSING) {
                job.remoteTaskId?.let { pollTask(job, client, t, attempts = 1) } ?: verifyAndUpload(job, profile, client, t)
                continue
            }
            if (!due(job, manual)) { t.failed++; continue }
            verifyAndUpload(job, profile, client, t)
        }
    }

    suspend fun refreshMetadata(profile: PaperlessProfileEntity, client: PaperlessClient) =
        refreshPaperlessMetadata(db, profile, client, clock())

    private suspend fun verifyAndUpload(job0: UploadJobEntity, profile: PaperlessProfileEntity, client: PaperlessClient, t: Tally) {
        if (jobs.claim(job0.id, clock()) == 0) return // anderer Lauf / Nutzer hat den Job bereits geändert
        var job = jobs.get(job0.id) ?: return
        val doc = docs.get(job.documentId) ?: return
        val pdf = doc.pdfPath?.let(::File)
        if (pdf == null || !pdf.exists()) { review(job, "PDF fehlt lokal – Dokument neu erzeugen", t); return }

        try {
            // 1. Unklares Ergebnis aus früherem Versuch? Erst prüfen, nie blind ein zweites Dokument erzeugen.
            if (job.uncertain) {
                when (val v = verifyPrevious(job, doc, client, pdf)) {
                    Verification.NotFound -> Unit // sicher nicht angekommen → neu hochladen
                    is Verification.Resolved -> { applyOutcome(job, v.outcome, client, t, doc); return }
                    is Verification.Unclear -> { review(job, v.reason, t); return }
                }
            }

            // 2. Upload
            val fields = buildFields(doc, profile)
            val sha = doc.pdfSha256 ?: DocumentStorage.sha256(pdf)
            job = job.copy(uploadedName = doc.fileName, uploadedSha256 = sha, lastError = fields.second, updatedAt = clock())
            jobs.update(job)
            val taskId = client.upload(pdf, doc.fileName, fields.first, progressUpdater(job.id))
            job = job.copy(
                status = UploadStatus.PROCESSING, remoteTaskId = taskId, uncertain = false, progress = 1f,
                attempts = 0, updatedAt = clock(),
            )
            jobs.update(job)
            onProgress(doc.title.ifBlank { doc.fileName }, 1f)

            // 3. Verarbeitung abwarten (kurz); sonst übernimmt der nächste Lauf
            pollTask(job, client, t, pollAttempts)
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                jobs.update(job.copy(status = UploadStatus.READY, uncertain = true, lastError = "Abgebrochen – Ergebnis wird beim nächsten Lauf geprüft", updatedAt = clock()))
            }
            throw e
        } catch (e: PaperlessException.Auth) {
            review(job, e.message!!, t)
        } catch (e: PaperlessException.Certificate) {
            review(job, "Zertifikat nicht vertrauenswürdig (SHA-256 ${e.error.sha256}). Im Profil prüfen und bestätigen.", t)
        } catch (e: PaperlessException.Unreachable) {
            waiting(job, e.message!!, t)
        } catch (e: PaperlessException.Uncertain) {
            fail(job.copy(uncertain = true), e.message!!, t, doc)
        } catch (e: PaperlessException.Http) {
            if (e.code in 400..499) review(job, e.message!!, t) else fail(job, e.message!!, t, doc)
        } catch (e: IOException) {
            fail(job, e.message ?: e.javaClass.simpleName, t, doc)
        }
    }

    private sealed interface Verification {
        data object NotFound : Verification
        data class Resolved(val outcome: TaskOutcome) : Verification
        data class Unclear(val reason: String) : Verification
    }

    private suspend fun verifyPrevious(job: UploadJobEntity, doc: DocumentEntity, client: PaperlessClient, pdf: File): Verification {
        job.remoteTaskId?.let { id ->
            client.task(id)?.let { return Verification.Resolved(interpret(it)) }
        }
        val md5 = doc.pdfMd5 ?: DocumentStorage.md5(pdf)
        client.findDocumentByChecksum(md5)?.let { return Verification.Resolved(TaskOutcome.Archived(it)) }
        val name = job.uploadedName ?: doc.fileName
        val tasks = client.tasksForFile(name)
        if (tasks.isEmpty()) return Verification.NotFound
        val outcomes = tasks.map { interpret(it) }
        outcomes.firstOrNull { it is TaskOutcome.Archived }?.let { return Verification.Resolved(it) }
        outcomes.firstOrNull { it is TaskOutcome.StillProcessing }?.let { return Verification.Resolved(it) }
        outcomes.firstOrNull { it is TaskOutcome.Duplicate }?.let { return Verification.Resolved(it) }
        return Verification.Unclear("Paperless kennt einen Task zu '$name', das Ergebnis ist aber nicht eindeutig. Bitte in Paperless prüfen.")
    }

    private fun interpret(ti: TaskInfo) = PaperlessTaskInterpreter.interpret(ti.status, ti.result, ti.relatedDocument)

    private suspend fun pollTask(job: UploadJobEntity, client: PaperlessClient, t: Tally, attempts: Int) {
        val doc = docs.get(job.documentId)
        val taskId = job.remoteTaskId ?: return
        try {
            repeat(attempts) { i ->
                val info = client.task(taskId)
                val outcome = info?.let(::interpret) ?: TaskOutcome.Unknown
                if (outcome !is TaskOutcome.StillProcessing && outcome !is TaskOutcome.Unknown) {
                    applyOutcome(job, outcome, client, t, doc); return
                }
                if (outcome is TaskOutcome.Unknown && clock() - job.updatedAt > 3600_000L) {
                    review(job, "Paperless kennt den Task $taskId nicht (mehr). Bitte in Paperless prüfen.", t); return
                }
                if (i < attempts - 1) delay(pollDelayMs)
            }
            if (jobs.get(job.id)?.status != UploadStatus.PROCESSING) jobs.update(job.copy(status = UploadStatus.PROCESSING, updatedAt = clock()))
            t.processing++
        } catch (e: PaperlessException.Auth) {
            review(job, e.message!!, t)
        } catch (e: IOException) {
            // Netzwerkfehler beim Abfragen: Status bleibt "in Verarbeitung", nächster Lauf fragt erneut
            t.processing++
        }
    }

    private suspend fun applyOutcome(job: UploadJobEntity, outcome: TaskOutcome, client: PaperlessClient, t: Tally, doc: DocumentEntity?) {
        val title = doc?.title?.ifBlank { doc.fileName } ?: "Dokument"
        when (outcome) {
            is TaskOutcome.Archived -> {
                jobs.update(job.copy(status = UploadStatus.ARCHIVED, remoteDocumentId = outcome.documentId, uncertain = false,
                    lastError = null, progress = 1f, completedAt = clock(), updatedAt = clock()))
                t.archived++; t.archivedTitles += title
            }
            TaskOutcome.StillProcessing, TaskOutcome.Unknown -> {
                jobs.update(job.copy(status = UploadStatus.PROCESSING, uncertain = false, updatedAt = clock()))
                t.processing++
            }
            is TaskOutcome.Duplicate -> {
                jobs.update(job.copy(status = UploadStatus.MANUAL_REVIEW, remoteDocumentId = outcome.existingDocumentId, uncertain = false,
                    lastError = "Paperless meldet ein Duplikat${outcome.existingDocumentId?.let { " (Dokument #$it)" } ?: ""}. Kein weiterer Upload. ${outcome.message.take(200)}",
                    updatedAt = clock()))
                t.review++
            }
            is TaskOutcome.Failed -> review(job, "Verarbeitung in Paperless fehlgeschlagen: ${outcome.message.take(300)}", t)
        }
    }

    /** Namen aus Dokument/Regeln → IDs aus dem Metadaten-Cache. Liefert Felder + Hinweis zu nicht gefundenen Namen. */
    private suspend fun buildFields(doc: DocumentEntity, profile: PaperlessProfileEntity): Pair<UploadFields, String?> {
        val title = doc.title.ifBlank { doc.fileName.removeSuffix(".pdf") }
        if (doc.paperlessMode == PaperlessMode.AUTO) {
            return UploadFields(title, null, null, null, null, emptyList(), emptyMap()) to null
        }
        val meta = db.meta().forProfile(profile.id)
        val missing = mutableListOf<String>()
        fun find(kind: MetaKind, name: String?): Long? {
            if (name.isNullOrBlank()) return null
            return meta.firstOrNull { it.kind == kind && it.name.equals(name.trim(), true) }?.remoteId
                ?: run { missing += name; null }
        }
        val tags = doc.tagList.mapNotNull { find(MetaKind.TAG, it) }
        val custom = runCatching { Json.parseToJsonElement(doc.paperlessCustomFields) as JsonObject }.getOrNull()
            ?.mapNotNull { (name, v) -> find(MetaKind.CUSTOM_FIELD, name)?.let { it to v.jsonPrimitive.content } }?.toMap().orEmpty()
        val fields = UploadFields(
            title = title,
            created = doc.documentDate?.toString(),
            correspondentId = find(MetaKind.CORRESPONDENT, doc.paperlessCorrespondent),
            documentTypeId = find(MetaKind.DOCUMENT_TYPE, doc.paperlessDocumentType),
            storagePathId = find(MetaKind.STORAGE_PATH, doc.paperlessStoragePath),
            tagIds = tags,
            customFields = custom,
        )
        val note = missing.takeIf { it.isNotEmpty() }?.let { "Hinweis: in Paperless nicht gefunden: ${it.joinToString()}" }
        return fields to note
    }

    // ======================================================================== NAS

    private suspend fun processNasGroup(profileId: Long, group: List<UploadJobEntity>, manual: Boolean, t: Tally) {
        val profile = db.profiles().nas(profileId)
        if (profile == null) {
            group.forEach { review(it, "NAS-Profil wurde gelöscht", t) }
            return
        }
        if (!nasReachable(profile.host, profile.port)) {
            group.forEach { waiting(it, "${profile.name} nicht erreichbar", t) }
            return
        }
        val dueJobs = group.filter { due(it, manual) }
        t.failed += group.size - dueJobs.size
        if (dueJobs.isEmpty()) return
        val client = nasFactory(nasConnection(profile))
        try {
            client.connect()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = nasError(e)
            dueJobs.forEach { j ->
                when {
                    e is NasAuthException || e is HostKeyUnknownException || e.hasCause<UntrustedCertificateException>() -> review(j, msg, t)
                    e.isConnectivity() -> waiting(j, msg, t)
                    else -> fail(j, msg, t, null)
                }
            }
            runCatching { client.close() }
            return
        }
        try {
            for (job in dueJobs.sortedBy { it.createdAt }) uploadNas(job, profile, client, t)
        } finally {
            runCatching { client.close() }
        }
    }

    private suspend fun uploadNas(job0: UploadJobEntity, profile: NasProfileEntity, client: NasClient, t: Tally) {
        if (jobs.claim(job0.id, clock()) == 0) return
        var job = jobs.get(job0.id) ?: return
        val doc = docs.get(job.documentId) ?: return
        val pdf = doc.pdfPath?.let(::File)
        if (pdf == null || !pdf.exists()) { review(job, "PDF fehlt lokal – Dokument neu erzeugen", t); return }
        try {
            val facts = NamingFacts(
                doc.documentDate, Instant.ofEpochMilli(doc.createdAt).atZone(ZoneId.systemDefault()).toLocalDate(),
                doc.sender, doc.docType, doc.invoiceNumber, customText = doc.customText,
            )
            val sub = PathTemplate.render(job.nasPathTemplate ?: profile.pathTemplate, facts)
            val dir = joinPath(profile.baseDir, sub)
            val result = NasUploader(client).upload(
                local = pdf, dir = dir, fileName = doc.fileName, previousTarget = job.remotePath,
                persistTarget = { path ->
                    job = job.copy(remotePath = path, uploadedName = path.substringAfterLast('/'), uploadedSha256 = doc.pdfSha256, updatedAt = clock())
                    kotlinx.coroutines.runBlocking { jobs.update(job) }
                },
                onProgress = progressUpdater(job.id),
            )
            jobs.update(job.copy(status = UploadStatus.ARCHIVED, remotePath = result.remotePath, progress = 1f, lastError = null,
                attempts = 0, completedAt = clock(), updatedAt = clock()))
            t.archived++; t.archivedTitles += doc.title.ifBlank { doc.fileName }
        } catch (e: CancellationException) {
            withContext(NonCancellable) { jobs.update(job.copy(status = UploadStatus.READY, lastError = "Abgebrochen", updatedAt = clock())) }
            throw e
        } catch (e: Exception) {
            val msg = nasError(e)
            when {
                e is NasAuthException -> review(job, msg, t)
                e.isConnectivity() -> waiting(job, msg, t)
                else -> fail(job, msg, t, doc)
            }
        }
    }

    private fun nasError(e: Throwable): String = when (e) {
        is HostKeyUnknownException -> "SSH-Host-Schlüssel unbekannt (SHA256:${e.fingerprint}). Im Profil per Verbindungstest bestätigen."
        is NasAuthException -> e.message ?: "Anmeldung fehlgeschlagen"
        else -> generateSequence(e) { it.cause }.filterIsInstance<UntrustedCertificateException>().firstOrNull()
            ?.let { "Zertifikat nicht vertrauenswürdig (SHA-256 ${it.sha256}). Im Profil bestätigen." }
            ?: (e.message ?: e.javaClass.simpleName)
    }

    private inline fun <reified T : Throwable> Throwable.hasCause() = generateSequence(this) { it.cause }.any { it is T }

    private fun Throwable.isConnectivity() = generateSequence(this) { it.cause }.any {
        it is ConnectException || it is UnknownHostException || it is NoRouteToHostException || it is SocketTimeoutException
    }

    // ======================================================================== Zustandshelfer

    /** Fortschritt höchstens alle 2 % in die Datenbank schreiben. */
    private fun progressUpdater(jobId: Long): (Float) -> Unit {
        var last = -1f
        return { p ->
            if (p - last >= 0.02f || p >= 1f) {
                last = p
                kotlinx.coroutines.runBlocking { jobs.setProgress(jobId, p) }
            }
        }
    }

    private suspend fun waiting(j: UploadJobEntity, msg: String, t: Tally) {
        jobs.update(j.copy(status = UploadStatus.WAITING_FOR_CONNECTION, lastError = msg, progress = 0f, updatedAt = clock()))
        t.waiting++
    }

    private suspend fun review(j: UploadJobEntity, msg: String, t: Tally) {
        jobs.update(j.copy(status = UploadStatus.MANUAL_REVIEW, lastError = msg, progress = 0f, updatedAt = clock()))
        t.review++
        docs.get(j.documentId)?.let { t.failedTitles += it.title.ifBlank { it.fileName } }
    }

    private suspend fun fail(j: UploadJobEntity, msg: String, t: Tally, doc: DocumentEntity?) {
        val attempts = j.attempts + 1
        jobs.update(j.copy(status = UploadStatus.FAILED, attempts = attempts, nextAttemptAt = clock() + Backoff.delayMs(attempts),
            lastError = msg, progress = 0f, updatedAt = clock()))
        t.failed++
        (doc ?: docs.get(j.documentId))?.let { t.failedTitles += it.title.ifBlank { it.fileName } }
        SafeLog.w("Upload fehlgeschlagen (Job ${j.id}, Versuch $attempts)")
    }

    suspend fun refreshDocuments(ids: Set<Long>) {
        for (id in ids) {
            val statuses = jobs.forDocument(id).map { it.status }
            docs.setStatus(id, UploadStatus.aggregate(statuses), clock())
        }
    }

    /** Lokale Dateien nur löschen, wenn ALLE Ziele bestätigt archiviert sind. */
    private suspend fun cleanup(s: AppSettings) {
        if (!s.deleteAfterArchive && s.retentionDays <= 0) return
        for (doc in docs.all()) {
            if (doc.localFilesDeleted) continue
            val js = jobs.forDocument(doc.id)
            if (js.isEmpty() || js.any { it.status != UploadStatus.ARCHIVED }) continue
            val lastDone = js.maxOf { it.completedAt ?: 0 }
            val expired = s.retentionDays > 0 && lastDone < clock() - s.retentionDays * 86_400_000L
            if (s.deleteAfterArchive || expired) {
                storage.deleteDocument(doc.id)
                db.pages().forDocument(doc.id).forEach { db.pages().delete(it) }
                docs.update(doc.copy(localFilesDeleted = true, pdfPath = null, updatedAt = clock()))
            }
        }
    }

    // ======================================================================== Verbindungen

    private val connections = Connections(secrets)
    fun connection(p: PaperlessProfileEntity) = connections.paperless(p)
    fun nasConnection(p: NasProfileEntity) = connections.nas(p)

    companion object {
        fun scanDate(doc: DocumentEntity): LocalDate = Instant.ofEpochMilli(doc.createdAt).atZone(ZoneId.systemDefault()).toLocalDate()
    }
}
