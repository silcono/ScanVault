package de.scanvault.data.repo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import de.scanvault.core.extraction.TextAnalyzer
import de.scanvault.core.model.DocType
import de.scanvault.core.model.TargetType
import de.scanvault.core.model.UploadStatus
import de.scanvault.core.naming.FileNamer
import de.scanvault.core.naming.NamingFacts
import de.scanvault.core.rules.Rule
import de.scanvault.core.rules.RuleEngine
import de.scanvault.core.rules.RuleFacts
import de.scanvault.core.rules.RuleOutcome
import de.scanvault.data.db.AppDatabase
import de.scanvault.data.db.DocumentEntity
import de.scanvault.data.db.PageEntity
import de.scanvault.data.db.PaperlessMode
import de.scanvault.data.db.ProcessingState
import de.scanvault.data.db.RuleEntity
import de.scanvault.data.db.UploadJobEntity
import de.scanvault.data.files.DocumentStorage
import de.scanvault.data.settings.AppSettings
import de.scanvault.data.settings.SettingsRepository
import de.scanvault.ocr.OcrJson
import de.scanvault.ocr.TextRecognizerEngine
import de.scanvault.pdf.PdfBuilder
import de.scanvault.pdf.PdfMeta
import de.scanvault.pdf.PdfPageInput
import de.scanvault.scan.ImageProcessor
import de.scanvault.security.SafeLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** Gewünschtes Upload-Ziel eines Dokuments. */
data class TargetRef(val type: TargetType, val profileId: Long, val nasPathTemplate: String? = null)

/**
 * Alles rund um Dokumente: Anlegen aus Scan/Import, OCR + Analyse, Benennung, PDF-Erzeugung,
 * Zuweisen von Upload-Zielen. Original-Seitenbilder werden nie verändert.
 */
class DocumentRepository(
    private val context: Context,
    private val db: AppDatabase,
    private val storage: DocumentStorage,
    private val settings: SettingsRepository,
    private val ocr: TextRecognizerEngine,
    private val pdfBuilder: () -> PdfBuilder,
) {
    private val docs = db.documents()
    private val pages = db.pages()
    private val jobs = db.jobs()
    private val analyzer = TextAnalyzer()
    private val processLock = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    // ------------------------------------------------------------------ Anlegen

    /** Legt ein Dokument aus Bild-URIs an (Scanner-Ergebnis oder Galerie). Seiten werden in den App-Speicher kopiert. */
    suspend fun createFromImages(uris: List<Uri>, batchId: String? = null): Long = withContext(Dispatchers.IO) {
        require(uris.isNotEmpty()) { "Keine Seiten" }
        val id = docs.insert(DocumentEntity(batchId = batchId, title = "", processing = ProcessingState.PENDING))
        try {
            uris.forEachIndexed { i, uri -> addPageFromUri(id, uri, i) }
        } catch (e: Exception) {
            deleteDocument(id) // keine halb angelegten Dokumente zurücklassen
            throw e
        }
        id
    }

    /** Importiert ein PDF: jede Seite wird gerendert und als Seitenbild gespeichert (OCR + neue Textebene). */
    suspend fun createFromPdf(uri: Uri): Long = withContext(Dispatchers.IO) {
        val id = docs.insert(DocumentEntity(processing = ProcessingState.PENDING))
        try {
            if (appendPdfPages(id, uri, 0) == 0) error("PDF enthält keine Seiten")
        } catch (e: Exception) {
            deleteDocument(id)
            throw e
        }
        id
    }

    suspend fun addPages(docId: Long, uris: List<Uri>) = withContext(Dispatchers.IO) {
        var pos = pages.count(docId)
        for (u in uris) {
            if (isPdf(u)) pos += appendPdfPages(docId, u, pos) else addPageFromUri(docId, u, pos++)
        }
        markDirty(docId)
    }

    /** Ersetzt eine Seite durch ein neues Bild; das alte Original wird gelöscht. */
    suspend fun replacePage(pageId: Long, uri: Uri) = withContext(Dispatchers.IO) {
        val old = pages.get(pageId) ?: return@withContext
        val f = context.contentResolver.openInputStream(uri)?.let { storage.savePage(old.documentId, it) } ?: error("Bild nicht lesbar")
        File(old.originalPath).delete()
        pages.update(old.copy(originalPath = f.path, crop = null, rotation = 0, ocrDone = false, ocrText = "", ocrLines = "[]"))
        markDirty(old.documentId)
    }

    /** Hash über die Hashes aller Originalseiten in Reihenfolge; null, wenn eine Seite fehlt. */
    private fun sourceHash(files: List<File>): String? {
        if (files.isEmpty() || files.any { !it.exists() }) return null
        val md = java.security.MessageDigest.getInstance("SHA-256")
        files.forEach { md.update(DocumentStorage.sha256(it).toByteArray()) }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun isPdf(uri: Uri): Boolean = runCatching { context.contentResolver.getType(uri) }.getOrNull() == "application/pdf" ||
        uri.lastPathSegment?.endsWith(".pdf", true) == true

    private suspend fun addPageFromUri(docId: Long, uri: Uri, position: Int) {
        val input = context.contentResolver.openInputStream(uri) ?: error("Datei nicht lesbar")
        val f = storage.savePage(docId, input)
        pages.insert(PageEntity(documentId = docId, position = position, originalPath = f.path))
    }

    private suspend fun appendPdfPages(docId: Long, uri: Uri, startPos: Int): Int {
        val pfd: ParcelFileDescriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: error("PDF nicht lesbar")
        var count = 0
        pfd.use {
            PdfRenderer(it).use { r ->
                for (i in 0 until r.pageCount) {
                    r.openPage(i).use { page ->
                        // ~200 dpi
                        val scale = 200f / 72f
                        val w = (page.width * scale).toInt().coerceAtMost(2480)
                        val h = (page.height * scale * w / (page.width * scale)).toInt()
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(android.graphics.Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                        val f = storage.newPageFile(docId)
                        FileOutputStream(f).use { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 92, out) }
                        pages.insert(PageEntity(documentId = docId, position = startPos + count, originalPath = f.path))
                        count++
                    }
                }
            }
        }
        return count
    }

    // ------------------------------------------------------------------ Verarbeitung

    private suspend fun markDirty(docId: Long) {
        docs.get(docId)?.let { docs.update(it.copy(processing = ProcessingState.PENDING, updatedAt = System.currentTimeMillis())) }
    }

    /**
     * OCR (nur für Seiten ohne aktuelles Ergebnis), Analyse, Dateiname, PDF.
     * Vom Nutzer bereits bearbeitete Felder werden nicht überschrieben.
     */
    suspend fun process(docId: Long, reanalyze: Boolean = true): Unit = processLock.withLock {
        withContext(Dispatchers.Default) {
            val doc0 = docs.get(docId) ?: return@withContext
            val s = settings.current()
            try {
                val pageList = pages.forDocument(docId)
                if (pageList.isEmpty()) error("Dokument hat keine Seiten")

                // 1. OCR je Seite auf eigens aufbereitetem Bild (gleiche Geometrie, Positionen passen zum PDF)
                if (s.ocrEnabled) {
                    for (p in pageList.filter { !it.ocrDone }) {
                        val bmp = ImageProcessor.renderForOcr(p, OCR_EDGE)
                        val res = ocr.recognize(bmp)
                        val codes = if (s.barcodeEnabled) runCatching { ocr.barcodes(bmp) }.getOrDefault(emptyList()) else emptyList()
                        pages.update(p.copy(ocrText = res.text, ocrLines = OcrJson.encode(res.lines), barcodes = codes.joinToString("\n"), ocrDone = true))
                        bmp.recycle()
                    }
                }
                val fresh = pages.forDocument(docId)
                val fullText = fresh.joinToString("\n\n") { it.ocrText }

                // 2. Analyse – nur wenn sich der Text geändert hat bzw. erstmalig
                var doc = docs.get(docId) ?: doc0
                if (reanalyze && (fullText != doc.ocrText || doc.processing == ProcessingState.PENDING && !doc.confirmed)) {
                    doc = applyAnalysis(doc, fullText)
                }
                doc = doc.copy(ocrText = fullText, barcodes = fresh.flatMap { it.barcodes.lines() }.filter { it.isNotBlank() }.distinct().joinToString("\n"))

                // 3. Dateiname (außer der Nutzer hat ihn festgelegt)
                if (!doc.fileNameEdited) doc = doc.copy(fileName = suggestFileName(doc, s))
                if (doc.title.isBlank()) doc = doc.copy(title = doc.fileName.removeSuffix(".pdf"))

                // 4. PDF erzeugen
                doc = buildPdf(doc, fresh, s)
                val sourceSha = sourceHash(fresh.map { File(it.originalPath) })
                val dup = doc.pdfSha256?.let { docs.findBySha(it, doc.id) } ?: sourceSha?.let { docs.findBySourceSha(it, doc.id) }
                docs.update(doc.copy(processing = ProcessingState.DONE, processingError = null, sourceSha256 = sourceSha, duplicateOfId = dup?.id, updatedAt = System.currentTimeMillis()))
            } catch (e: Exception) {
                SafeLog.w("Verarbeitung fehlgeschlagen für Dokument $docId", e)
                docs.get(docId)?.let { docs.update(it.copy(processing = ProcessingState.FAILED, processingError = e.message ?: e.javaClass.simpleName)) }
            }
        }
    }

    private fun applyAnalysis(doc: DocumentEntity, text: String): DocumentEntity {
        val e = analyzer.analyze(text)
        return doc.copy(
            docType = if (doc.confirmed) doc.docType else e.docType,
            typeConfidence = e.typeConfidence,
            sender = doc.sender ?: e.sender,
            documentDate = doc.documentDate ?: e.documentDate,
            invoiceNumber = doc.invoiceNumber ?: e.invoiceNumber,
            customerNumber = doc.customerNumber ?: e.customerNumber,
            contractNumber = doc.contractNumber ?: e.contractNumber,
            orderNumber = doc.orderNumber ?: e.orderNumber,
            amount = doc.amount ?: e.amount?.toPlainString(),
            uncertainFields = e.uncertain.joinToString(","),
            needsReview = e.needsReview,
            paperlessCorrespondent = doc.paperlessCorrespondent ?: e.sender,
            paperlessDocumentType = doc.paperlessDocumentType ?: e.docType.takeIf { it != DocType.SONSTIGES }?.label,
        )
    }

    suspend fun suggestFileName(doc: DocumentEntity, s: AppSettings? = null): String {
        val st = s ?: settings.current()
        val namer = FileNamer(st.transliterate)
        val facts = NamingFacts(
            documentDate = doc.documentDate, scanDate = scanDate(doc), sender = doc.sender, docType = doc.docType,
            invoiceNumber = doc.invoiceNumber, counter = doc.id.toInt(), customText = doc.customText,
        )
        val base = namer.fileName(st.fileNameTemplate, facts)
        val taken = docs.fileNames(doc.id).toSet()
        return FileNamer.unique(base) { it in taken }
    }

    private suspend fun buildPdf(doc: DocumentEntity, pageList: List<PageEntity>, s: AppSettings): DocumentEntity {
        val inputs = pageList.map { p ->
            val bmp = ImageProcessor.render(p, s.pdfQuality.maxEdge)
            val jpeg = PdfBuilder.encodeJpeg(bmp, s.pdfQuality.jpegQuality)
            PdfPageInput(jpeg, bmp.width, bmp.height, OcrJson.decode(p.ocrLines)).also { bmp.recycle() }
        }
        // alte PDFs entfernen, neues unter aktuellem Namen schreiben
        storage.deleteOutputs(doc.id)
        val target = storage.pdfFile(doc.id, doc.fileName)
        pdfBuilder().build(
            inputs,
            PdfMeta(title = doc.title.ifBlank { doc.fileName }, subject = doc.docType.label,
                keywords = listOfNotNull(doc.sender, doc.invoiceNumber).joinToString(", ").ifBlank { null }),
            target,
        )
        return doc.copy(
            pdfPath = target.path, pdfSha256 = DocumentStorage.sha256(target), pdfMd5 = DocumentStorage.md5(target), pdfSize = target.length(),
        )
    }

    /** Nach Änderungen an Metadaten/Dateiname: nur PDF neu erzeugen (keine OCR). */
    suspend fun rebuildPdf(docId: Long) = processLock.withLock {
        withContext(Dispatchers.Default) {
            val doc = docs.get(docId) ?: return@withContext
            val s = settings.current()
            val d = buildPdf(doc, pages.forDocument(docId), s)
            docs.update(d.copy(processing = ProcessingState.DONE, updatedAt = System.currentTimeMillis()))
        }
    }

    // ------------------------------------------------------------------ Ziele / Regeln

    suspend fun rules(): List<Rule> = db.rules().all().mapNotNull { runCatching { json.decodeFromString<Rule>(it.json) }.getOrNull() }

    suspend fun saveRule(rule: Rule, position: Int) = db.rules().upsert(RuleEntity(rule.id, position, json.encodeToString(rule)))

    suspend fun evaluateRules(doc: DocumentEntity): RuleOutcome =
        RuleEngine.evaluate(rules(), RuleFacts(doc.docType, doc.sender, doc.ocrText))

    /** Ziele aus Regeln, sonst Standardziele aus den Einstellungen. */
    suspend fun suggestedTargets(doc: DocumentEntity): List<TargetRef> {
        val out = evaluateRules(doc)
        val s = settings.current()
        val list = out.paperlessProfileIds.map { TargetRef(TargetType.PAPERLESS, it) } +
            out.nasProfileIds.mapNotNull { id ->
                db.profiles().nas(id)?.let { TargetRef(it.protocol, id, out.nasPathTemplates[id]) }
            }
        if (list.isNotEmpty()) return list
        return buildList {
            if (s.defaultPaperlessProfileId > 0 && db.profiles().paperless(s.defaultPaperlessProfileId) != null) {
                add(TargetRef(TargetType.PAPERLESS, s.defaultPaperlessProfileId))
            }
            if (s.defaultNasProfileId > 0) db.profiles().nas(s.defaultNasProfileId)?.let { add(TargetRef(it.protocol, it.id)) }
        }
    }

    /** Übernimmt Paperless-Metadaten aus Regeln (Tags werden ergänzt, Einzelwerte nur wenn leer). */
    suspend fun applyRuleMetadata(doc: DocumentEntity): DocumentEntity {
        val out = evaluateRules(doc)
        if (out.matchedRuleIds.isEmpty()) return doc
        val tags = (doc.tagList + out.paperlessTags).distinct()
        return doc.copy(
            paperlessTags = tags.joinToString("\n"),
            paperlessDocumentType = out.paperlessDocumentType ?: doc.paperlessDocumentType,
            paperlessCorrespondent = out.paperlessCorrespondent ?: doc.paperlessCorrespondent,
        )
    }

    /**
     * Legt Upload-Jobs an (ein Job je Ziel; vorhandene bleiben unverändert, auch archivierte).
     * Danach sind die Jobs persistent und werden vom SyncWorker abgearbeitet.
     */
    suspend fun enqueue(docId: Long, targets: List<TargetRef>) {
        val existing = jobs.forDocument(docId)
        for (t in targets) {
            val prev = existing.firstOrNull { it.targetType == t.type && it.profileId == t.profileId }
            if (prev == null) {
                jobs.insert(UploadJobEntity(documentId = docId, targetType = t.type, profileId = t.profileId, nasPathTemplate = t.nasPathTemplate))
            } else if (prev.status == UploadStatus.LOCAL_SAVED) {
                jobs.update(prev.copy(status = UploadStatus.WAITING_FOR_CONNECTION, updatedAt = System.currentTimeMillis()))
            }
        }
        // Ziele, die abgewählt wurden und noch nicht begonnen haben, entfernen
        existing.filter { e -> targets.none { it.type == e.targetType && it.profileId == e.profileId } }
            .filter { it.status in setOf(UploadStatus.WAITING_FOR_CONNECTION, UploadStatus.READY, UploadStatus.LOCAL_SAVED) && it.remoteTaskId == null && it.remotePath == null }
            .forEach { jobs.delete(it) }
        refreshStatus(docId)
    }

    suspend fun refreshStatus(docId: Long) {
        docs.setStatus(docId, UploadStatus.aggregate(jobs.forDocument(docId).map { it.status }))
    }

    /** Wiederholen: Versuche zurücksetzen. Unklare Jobs bleiben "uncertain" → es wird zuerst geprüft. */
    suspend fun retryJob(jobId: Long) {
        val j = jobs.get(jobId) ?: return
        if (j.status == UploadStatus.PROCESSING || j.status == UploadStatus.UPLOADING || j.status == UploadStatus.ARCHIVED) return
        // Gab es schon einen Paperless-Task, zuerst dessen Ergebnis prüfen statt neu hochzuladen
        val mustVerify = j.uncertain || (j.targetType == TargetType.PAPERLESS && j.remoteTaskId != null)
        jobs.update(j.copy(status = UploadStatus.READY, uncertain = mustVerify, attempts = 0, nextAttemptAt = 0, lastError = null, updatedAt = System.currentTimeMillis()))
        refreshStatus(j.documentId)
    }

    /** Nach manueller Prüfung: bewusst neu hochladen (Nutzer hat bestätigt, dass nichts angekommen ist). */
    suspend fun forceReupload(jobId: Long) {
        val j = jobs.get(jobId) ?: return
        jobs.update(j.copy(status = UploadStatus.READY, uncertain = false, remoteTaskId = null, remoteDocumentId = null, attempts = 0,
            nextAttemptAt = 0, lastError = null, updatedAt = System.currentTimeMillis()))
        refreshStatus(j.documentId)
    }

    /** Nach manueller Prüfung: als erledigt markieren (Dokument ist laut Nutzer am Ziel). */
    suspend fun markJobDone(jobId: Long) {
        val j = jobs.get(jobId) ?: return
        jobs.update(j.copy(status = UploadStatus.ARCHIVED, uncertain = false, lastError = "Manuell als erledigt markiert",
            completedAt = System.currentTimeMillis(), updatedAt = System.currentTimeMillis()))
        refreshStatus(j.documentId)
    }

    /** Abbrechen: Job pausiert (lokal gespeichert), wird nicht automatisch hochgeladen. */
    suspend fun pauseJob(jobId: Long) {
        val j = jobs.get(jobId) ?: return
        val wasUploading = j.status == UploadStatus.UPLOADING
        jobs.update(j.copy(status = UploadStatus.LOCAL_SAVED, uncertain = j.uncertain || (wasUploading && j.targetType == TargetType.PAPERLESS),
            lastError = "Vom Nutzer angehalten", updatedAt = System.currentTimeMillis()))
        refreshStatus(j.documentId)
    }

    suspend fun removeJob(jobId: Long) {
        val j = jobs.get(jobId) ?: return
        jobs.delete(j)
        refreshStatus(j.documentId)
    }

    // ------------------------------------------------------------------ Seiten bearbeiten

    suspend fun updatePage(page: PageEntity, invalidateOcr: Boolean) {
        pages.update(if (invalidateOcr) page.copy(ocrDone = false) else page)
        markDirty(page.documentId)
    }

    suspend fun deletePage(page: PageEntity) {
        pages.delete(page)
        File(page.originalPath).delete()
        val rest = pages.forDocument(page.documentId)
        pages.updateAll(rest.mapIndexed { i, p -> p.copy(position = i) })
        markDirty(page.documentId)
    }

    suspend fun movePage(page: PageEntity, delta: Int) {
        val list = pages.forDocument(page.documentId).toMutableList()
        val i = list.indexOfFirst { it.id == page.id }
        val j = (i + delta).coerceIn(0, list.lastIndex)
        if (i < 0 || i == j) return
        list.add(j, list.removeAt(i))
        pages.updateAll(list.mapIndexed { idx, p -> p.copy(position = idx) })
        markDirty(page.documentId)
    }

    /** Teilt ein mehrseitiges Dokument in einzelne Dokumente (eine PDF-Datei pro Seite). */
    suspend fun splitIntoPages(docId: Long): List<Long> = withContext(Dispatchers.IO) {
        val doc = docs.get(docId) ?: return@withContext emptyList()
        val list = pages.forDocument(docId)
        if (list.size < 2) return@withContext listOf(docId)
        val batch = doc.batchId ?: UUID.randomUUID().toString()
        val ids = mutableListOf(docId)
        for (p in list.drop(1)) {
            val newId = docs.insert(doc.copy(id = 0, fileName = "", fileNameEdited = false, title = "", pdfPath = null, pdfSha256 = null,
                pdfMd5 = null, status = UploadStatus.LOCAL_SAVED, processing = ProcessingState.PENDING, batchId = batch,
                createdAt = System.currentTimeMillis()))
            val f = storage.newPageFile(newId)
            File(p.originalPath).copyTo(f)
            pages.insert(p.copy(id = 0, documentId = newId, position = 0, originalPath = f.path))
            pages.delete(p); File(p.originalPath).delete()
            ids += newId
        }
        docs.update(doc.copy(batchId = batch, processing = ProcessingState.PENDING, title = "", fileNameEdited = false))
        ids
    }

    suspend fun deleteDocument(docId: Long) {
        val d = docs.get(docId) ?: return
        docs.delete(d)
        storage.deleteDocument(docId)
    }

    fun newBatchId(): String = UUID.randomUUID().toString()

    companion object {
        const val OCR_EDGE = 3000
        fun scanDate(doc: DocumentEntity) = Instant.ofEpochMilli(doc.createdAt).atZone(ZoneId.systemDefault()).toLocalDate()
    }
}
