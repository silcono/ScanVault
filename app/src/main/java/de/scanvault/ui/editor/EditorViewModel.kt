package de.scanvault.ui.editor

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.scanvault.AppContainer
import de.scanvault.core.model.TargetType
import de.scanvault.core.naming.FileNamer
import de.scanvault.data.db.DocumentEntity
import de.scanvault.data.db.MetaKind
import de.scanvault.data.db.PageEntity
import de.scanvault.data.db.PaperlessMetaEntity
import de.scanvault.data.db.ProcessingState
import de.scanvault.data.repo.TargetRef
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class EditorViewModel(private val c: AppContainer, val docId: Long) : ViewModel() {
    private val repo = c.documents

    val doc: StateFlow<DocumentEntity?> = c.db.documents().observe(docId).stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val pages: StateFlow<List<PageEntity>> = c.db.pages().observeForDocument(docId).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val jobs = c.db.jobs().observeForDocument(docId).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val paperlessProfiles = c.db.profiles().observePaperless().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val nasProfiles = c.db.profiles().observeNas().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Ausgewählte Upload-Ziele (Typ, Profil). */
    val targets = MutableStateFlow<Set<Pair<TargetType, Long>>>(emptySet())
    private var targetsInitialized = false
    private var rulesApplied = false
    private val nasTemplates = mutableMapOf<Long, String>()

    val selectedPage = MutableStateFlow<Long?>(null)
    val message = MutableStateFlow<String?>(null)

    /** Metadaten-Cache des ersten gewählten Paperless-Profils (offline verfügbar). */
    @OptIn(ExperimentalCoroutinesApi::class)
    val meta: StateFlow<Map<MetaKind, List<PaperlessMetaEntity>>> = targets.flatMapLatest { t ->
        val pid = t.firstOrNull { it.first == TargetType.PAPERLESS }?.second ?: paperlessProfiles.value.firstOrNull()?.id
        if (pid == null) flowOf(emptyMap())
        else combine(MetaKind.entries.map { k -> c.db.meta().observe(pid, k) }) { arr -> MetaKind.entries.zip(arr.toList()).toMap() }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    init {
        viewModelScope.launch {
            doc.collect { d ->
                if (d == null) return@collect
                if (selectedPage.value == null) selectedPage.value = pages.value.firstOrNull()?.id
                if (d.processing == ProcessingState.DONE) initOnce(d)
            }
        }
        viewModelScope.launch { pages.collect { ps -> if (ps.none { it.id == selectedPage.value }) selectedPage.value = ps.firstOrNull()?.id } }
    }

    private suspend fun initOnce(d: DocumentEntity) {
        if (!rulesApplied && !d.confirmed) {
            rulesApplied = true
            val withRules = repo.applyRuleMetadata(d)
            if (withRules != d) c.db.documents().update(withRules)
        }
        if (!targetsInitialized) {
            targetsInitialized = true
            val existing = c.db.jobs().forDocument(docId)
            targets.value = if (existing.isNotEmpty()) existing.map { it.targetType to it.profileId }.toSet()
            else repo.suggestedTargets(d).onEach { r -> r.nasPathTemplate?.let { nasTemplates[r.profileId] = it } }.map { it.type to it.profileId }.toSet()
        }
    }

    fun toggleTarget(type: TargetType, id: Long) {
        val key = type to id
        targets.value = if (key in targets.value) targets.value - key else targets.value + key
    }

    fun updateDoc(transform: (DocumentEntity) -> DocumentEntity) = viewModelScope.launch {
        val d = c.db.documents().get(docId) ?: return@launch
        c.db.documents().update(transform(d).copy(updatedAt = System.currentTimeMillis()))
    }

    fun resetFileName() = viewModelScope.launch {
        val d = c.db.documents().get(docId) ?: return@launch
        c.db.documents().update(d.copy(fileName = repo.suggestFileName(d), fileNameEdited = false))
    }

    // ------------------------------------------------------------------ Seiten

    private var reprocessJob: Job? = null

    /** Nach Seitenänderungen leicht verzögert neu verarbeiten (mehrere Änderungen bündeln). */
    private fun scheduleReprocess() {
        reprocessJob?.cancel()
        reprocessJob = viewModelScope.launch {
            delay(900)
            c.requestProcessing()
        }
    }

    fun updatePage(p: PageEntity) = viewModelScope.launch {
        repo.updatePage(p, invalidateOcr = true)
        scheduleReprocess()
    }

    /** Alle Seiten neu erkennen (z. B. für Dokumente, die mit einer älteren App-Version erfasst wurden). */
    fun rerunOcr() = viewModelScope.launch {
        pages.value.forEach { repo.updatePage(it, invalidateOcr = true) }
        scheduleReprocess()
    }

    fun rotate(p: PageEntity, delta: Int) = updatePage(p.copy(rotation = ((p.rotation + delta) % 360 + 360) % 360))

    fun movePage(p: PageEntity, delta: Int) = viewModelScope.launch { repo.movePage(p, delta); scheduleReprocess() }

    fun deletePage(p: PageEntity) = viewModelScope.launch {
        if (pages.value.size <= 1) { message.value = "Die letzte Seite kann nicht gelöscht werden – lösche stattdessen das Dokument."; return@launch }
        repo.deletePage(p); scheduleReprocess()
    }

    fun addPages(uris: List<Uri>) = viewModelScope.launch {
        runCatching { repo.addPages(docId, uris) }.onFailure { message.value = "Seite konnte nicht gelesen werden: ${it.message}" }
        scheduleReprocess()
    }

    fun replacePage(pageId: Long, uri: Uri) = viewModelScope.launch {
        runCatching { repo.replacePage(pageId, uri) }.onFailure { message.value = "Seite konnte nicht ersetzt werden: ${it.message}" }
        scheduleReprocess()
    }

    fun reprocess() = viewModelScope.launch {
        c.db.documents().get(docId)?.let { c.db.documents().update(it.copy(processing = ProcessingState.PENDING)) }
        c.requestProcessing()
    }

    // ------------------------------------------------------------------ Speichern

    /** true, solange gespeichert wird – verhindert doppeltes Einreihen bei mehrfachem Tippen. */
    val saving = MutableStateFlow(false)

    fun save(onDone: (targetCount: Int) -> Unit) = viewModelScope.launch {
        if (saving.value) return@launch
        saving.value = true
        try { doSave(onDone) } finally { saving.value = false }
    }

    private suspend fun doSave(onDone: (Int) -> Unit) {
        val d0 = c.db.documents().get(docId) ?: return
        if (d0.processing != ProcessingState.DONE) { message.value = "Bitte warten, bis die Verarbeitung abgeschlossen ist."; return }
        val s = c.settings.current()
        val namer = FileNamer(s.transliterate)
        // Dateiname bereinigen und eindeutig machen
        var name = namer.sanitize(d0.fileName.removeSuffix(".pdf").removeSuffix(".PDF")).ifBlank { "Scan_${d0.id}" } + ".pdf"
        val taken = c.db.documents().fileNames(docId).toSet()
        name = FileNamer.unique(name) { it in taken }
        var d = d0.copy(fileName = name, confirmed = true, needsReview = false, title = d0.title.ifBlank { name.removeSuffix(".pdf") })
        c.db.documents().update(d)
        if (d.pdfPath?.substringAfterLast('/') != name) {
            repo.rebuildPdf(docId)
            d = c.db.documents().get(docId) ?: d
        }
        val refs = targets.value.map { (type, id) -> TargetRef(type, id, nasTemplates[id]) }
        repo.enqueue(docId, refs)
        if (refs.isNotEmpty()) c.requestSync(manual = false)
        onDone(refs.size)
    }

    fun split(onDone: (List<Long>) -> Unit) = viewModelScope.launch {
        val ids = repo.splitIntoPages(docId)
        c.requestProcessing()
        onDone(ids)
    }

    fun delete(onDone: () -> Unit) = viewModelScope.launch {
        repo.deleteDocument(docId)
        onDone()
    }
}
