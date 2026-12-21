package de.scanvault.sync

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.scanvault.core.model.TargetType
import de.scanvault.core.model.UploadStatus
import de.scanvault.core.sync.NetworkState
import de.scanvault.data.db.AppDatabase
import de.scanvault.data.db.DocumentEntity
import de.scanvault.data.db.MetaKind
import de.scanvault.data.db.NasProfileEntity
import de.scanvault.data.db.PaperlessMetaEntity
import de.scanvault.data.db.PaperlessProfileEntity
import de.scanvault.data.db.UploadJobEntity
import de.scanvault.data.files.DocumentStorage
import de.scanvault.data.settings.AppSettings
import de.scanvault.security.PlainSecretCipher
import de.scanvault.transfer.nas.NasClient
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/** In-Memory-NAS für Tests. */
class FakeNas(private val failUpload: Boolean = false) : NasClient {
    val files = mutableMapOf<String, ByteArray>()
    var connected = false
    override fun connect() { connected = true }
    override fun ensureDir(path: String) = Unit
    override fun exists(path: String) = files.containsKey(path)
    override fun size(path: String) = files[path]?.size?.toLong()
    override fun upload(local: File, remotePath: String, onProgress: (Float) -> Unit) {
        if (failUpload) throw IOException("Datenträger voll")
        files[remotePath] = local.readBytes(); onProgress(1f)
    }
    override fun rename(from: String, to: String) { files[to] = files.remove(from)!! }
    override fun delete(path: String) { files.remove(path) }
    override fun close() { connected = false }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SyncEngineTest {

    private lateinit var db: AppDatabase
    private lateinit var storage: DocumentStorage
    private lateinit var server: MockWebServer
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private var settings = AppSettings()
    private var net = NetworkState(connected = true, wifi = true)
    private var now = 1_000_000L

    // Steuerbare Paperless-Antworten
    private var apiStatus = 200
    private var postStatus = 200
    private var taskStatus = "SUCCESS"
    private var taskResult = "Success. New document id 42 created"
    private var taskRelated: String? = "42"
    private var checksumHit: Long? = null
    private var tasksListJson = "[]"

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        storage = DocumentStorage(ctx)
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val path = request.url.encodedPath
                return when {
                    path == "/api/ui_settings/" -> resp(apiStatus, "{}", mapOf("X-Api-Version" to "9", "X-Version" to "2.20.0"))
                    path == "/api/documents/post_document/" -> resp(postStatus, "\"task-uuid-1\"")
                    path == "/api/tasks/" && request.url.queryParameter("task_id") != null ->
                        resp(200, """[{"task_id":"task-uuid-1","status":"$taskStatus","result":${taskResult.let { "\"$it\"" }},"related_document":${taskRelated?.let { "\"$it\"" } ?: "null"},"task_file_name":"x.pdf"}]""")
                    path == "/api/tasks/" -> resp(200, tasksListJson)
                    path == "/api/documents/" -> resp(200, checksumHit?.let { """{"count":1,"results":[{"id":$it}]}""" } ?: """{"count":0,"results":[]}""")
                    path.startsWith("/api/tags/") -> resp(200, """{"count":1,"next":null,"results":[{"id":5,"name":"Rechnung"}]}""")
                    path.startsWith("/api/") -> resp(200, """{"count":0,"next":null,"results":[]}""")
                    else -> resp(404, "")
                }
            }
        }
        server.start()
    }

    @After fun tearDown() {
        server.close()
        db.close()
    }

    private fun resp(code: Int, body: String, headers: Map<String, String> = emptyMap()) =
        MockResponse.Builder().code(code).body(body).apply { headers.forEach { (k, v) -> addHeader(k, v) } }.build()

    private fun engine(nas: NasClient = FakeNas(), nasReachable: Boolean = true) = SyncEngine(
        db = db, storage = storage, secrets = PlainSecretCipher(), settings = { settings }, networkState = { net },
        nasFactory = { nas }, nasReachable = { _, _ -> nasReachable }, clock = { now }, pollDelayMs = 0, pollAttempts = 2,
    )

    private fun paperlessProfile(): Long = runBlocking {
        val url = server.url("/")
        db.profiles().upsertPaperless(
            PaperlessProfileEntity(name = "NAS", https = false, host = url.host, port = url.port, tokenCipher = "secret-token", lastMetaSync = now)
        )
    }

    private fun document(name: String = "2026-12-17_Amazon_Rechnung.pdf"): Long = runBlocking {
        val id = db.documents().insert(DocumentEntity(title = "Rechnung", fileName = name, paperlessTags = "Rechnung\nUnbekannt"))
        val pdf = storage.pdfFile(id, name).apply { writeText("%PDF-1.4 test $id") }
        db.documents().update(db.documents().get(id)!!.copy(pdfPath = pdf.path, pdfSha256 = DocumentStorage.sha256(pdf), pdfMd5 = DocumentStorage.md5(pdf)))
        id
    }

    private fun job(docId: Long, type: TargetType, profileId: Long, status: UploadStatus = UploadStatus.WAITING_FOR_CONNECTION, uncertain: Boolean = false) =
        runBlocking { db.jobs().insert(UploadJobEntity(documentId = docId, targetType = type, profileId = profileId, status = status, uncertain = uncertain)) }

    private fun jobById(id: Long) = runBlocking { db.jobs().get(id)!! }
    private fun posts() = requests.count { it.url.encodedPath == "/api/documents/post_document/" }

    @Test fun `erfolgreicher Upload wird erst nach Task-Pruefung archiviert`() = runBlocking {
        val p = paperlessProfile()
        db.meta().insertAll(listOf(PaperlessMetaEntity(p, MetaKind.TAG, 5, "Rechnung")))
        val d = document()
        val j = job(d, TargetType.PAPERLESS, p)
        val report = engine().run(manual = false)
        val after = jobById(j)
        assertEquals(UploadStatus.ARCHIVED, after.status)
        assertEquals(42L, after.remoteDocumentId)
        assertEquals("task-uuid-1", after.remoteTaskId)
        assertEquals(1, report.archived)
        assertEquals(UploadStatus.ARCHIVED, db.documents().get(d)!!.status)
        val post = requests.first { it.url.encodedPath == "/api/documents/post_document/" }
        assertEquals("Token secret-token", post.headers["Authorization"])
        assertTrue(post.headers["Accept"]!!.startsWith("application/json"))
        val body = post.body!!.utf8()
        assertTrue(body.contains("name=\"title\""))
        assertTrue(body.contains("name=\"tags\"\r\nContent-Length: 1\r\n\r\n5") || body.contains("\r\n\r\n5\r\n"))
        // Nicht gefundener Tag wird als Hinweis vermerkt, nicht erfunden
        assertTrue(after.lastError == null || after.lastError!!.contains("Unbekannt"))
    }

    @Test fun `ohne Netz bleibt alles lokal und wartet`() = runBlocking {
        net = NetworkState(connected = false)
        val j = job(document(), TargetType.PAPERLESS, paperlessProfile(), UploadStatus.READY)
        engine().run(manual = false)
        assertEquals(UploadStatus.WAITING_FOR_CONNECTION, jobById(j).status)
        assertEquals(0, requests.size)
    }

    @Test fun `mobile Daten werden ohne Freigabe nicht genutzt`() = runBlocking {
        net = NetworkState(connected = true, cellular = true)
        val j = job(document(), TargetType.PAPERLESS, paperlessProfile())
        engine().run(manual = false)
        assertEquals(UploadStatus.WAITING_FOR_CONNECTION, jobById(j).status)
        assertEquals(0, requests.size)
    }

    @Test fun `nicht erreichbarer Server zaehlt nicht als Fehlversuch`() = runBlocking {
        val p = paperlessProfile()
        server.close()
        val j = job(document(), TargetType.PAPERLESS, p)
        engine().run(manual = false)
        val after = jobById(j)
        assertEquals(UploadStatus.WAITING_FOR_CONNECTION, after.status)
        assertEquals(0, after.attempts)
    }

    @Test fun `falsches oder abgelaufenes Token fuehrt zu manueller Pruefung`() = runBlocking {
        postStatus = 401
        val j = job(document(), TargetType.PAPERLESS, paperlessProfile())
        engine().run(manual = false)
        val after = jobById(j)
        assertEquals(UploadStatus.MANUAL_REVIEW, after.status)
        assertTrue(after.lastError!!.contains("Token"))
    }

    @Test fun `unterbrochener Upload wird per Pruefsumme erkannt statt doppelt hochgeladen`() = runBlocking {
        checksumHit = 77
        val j = job(document(), TargetType.PAPERLESS, paperlessProfile(), UploadStatus.UPLOADING)
        engine().run(manual = false)
        val after = jobById(j)
        assertEquals(UploadStatus.ARCHIVED, after.status)
        assertEquals(77L, after.remoteDocumentId)
        assertEquals(0, posts())
    }

    @Test fun `unklares Ergebnis ohne Spur auf dem Server wird erneut hochgeladen`() = runBlocking {
        val j = job(document(), TargetType.PAPERLESS, paperlessProfile(), UploadStatus.READY, uncertain = true)
        engine().run(manual = false)
        assertEquals(1, posts())
        assertEquals(UploadStatus.ARCHIVED, jobById(j).status)
        assertFalse(jobById(j).uncertain)
    }

    @Test fun `unklares Ergebnis mit laufendem Task wartet statt neu hochzuladen`() = runBlocking {
        tasksListJson = """[{"task_id":"t9","status":"STARTED","result":null,"related_document":null,"task_file_name":"2026-12-17_Amazon_Rechnung.pdf"}]"""
        val j = job(document(), TargetType.PAPERLESS, paperlessProfile(), UploadStatus.READY, uncertain = true)
        engine().run(manual = false)
        assertEquals(0, posts())
        assertEquals(UploadStatus.PROCESSING, jobById(j).status)
    }

    @Test fun `Paperless-Verarbeitung laeuft noch und wird spaeter abgeschlossen`() = runBlocking {
        taskStatus = "STARTED"; taskResult = ""; taskRelated = null
        val j = job(document(), TargetType.PAPERLESS, paperlessProfile())
        engine().run(manual = false)
        assertEquals(UploadStatus.PROCESSING, jobById(j).status)
        taskStatus = "SUCCESS"; taskResult = "Success"; taskRelated = "43"
        engine().run(manual = false)
        assertEquals(UploadStatus.ARCHIVED, jobById(j).status)
        assertEquals(43L, jobById(j).remoteDocumentId)
        assertEquals(1, posts())
    }

    @Test fun `Duplikat-Meldung von Paperless fuehrt zur manuellen Pruefung`() = runBlocking {
        taskStatus = "FAILURE"; taskResult = "Not consuming x.pdf: It is a duplicate of Rechnung (#12)"; taskRelated = null
        val j = job(document(), TargetType.PAPERLESS, paperlessProfile())
        engine().run(manual = false)
        val after = jobById(j)
        assertEquals(UploadStatus.MANUAL_REVIEW, after.status)
        assertEquals(12L, after.remoteDocumentId)
    }

    @Test fun `Serverfehler 500 wird mit Backoff wiederholt`() = runBlocking {
        postStatus = 500
        val j = job(document(), TargetType.PAPERLESS, paperlessProfile())
        engine().run(manual = false)
        var after = jobById(j)
        assertEquals(UploadStatus.FAILED, after.status)
        assertEquals(1, after.attempts)
        assertEquals(now + 60_000, after.nextAttemptAt)
        // Vor Ablauf der Wartezeit kein neuer Versuch
        engine().run(manual = false)
        assertEquals(1, posts())
        // Nach Ablauf erneuter Versuch
        now += 61_000; postStatus = 200
        engine().run(manual = false)
        after = jobById(j)
        assertEquals(UploadStatus.ARCHIVED, after.status)
        assertEquals(2, posts())
    }

    @Test fun `mehrere Ziele werden getrennt verwaltet`() = runBlocking {
        val p = paperlessProfile()
        val nasId = db.profiles().upsertNas(NasProfileEntity(name = "SMB", protocol = TargetType.SMB, host = "nas", port = 445, baseDir = "Dokumente", pathTemplate = "{Typordner}/{Jahr}"))
        val d = document()
        val jp = job(d, TargetType.PAPERLESS, p)
        val jn = job(d, TargetType.SMB, nasId)
        val nas = FakeNas()
        engine(nas).run(manual = false)
        assertEquals(UploadStatus.ARCHIVED, jobById(jp).status)
        assertEquals(UploadStatus.ARCHIVED, jobById(jn).status)
        val remote = jobById(jn).remotePath!!
        assertTrue(remote.startsWith("Dokumente/Sonstiges/"))
        assertTrue(nas.files.containsKey(remote))
        assertTrue(nas.files.keys.none { it.endsWith(".part") })
        assertEquals(UploadStatus.ARCHIVED, db.documents().get(d)!!.status)
    }

    @Test fun `ein fehlgeschlagenes Ziel blockiert das andere nicht`() = runBlocking {
        val p = paperlessProfile()
        val nasId = db.profiles().upsertNas(NasProfileEntity(name = "SFTP", protocol = TargetType.SFTP, host = "nas", port = 22))
        val d = document()
        val jp = job(d, TargetType.PAPERLESS, p)
        val jn = job(d, TargetType.SFTP, nasId)
        engine(FakeNas(failUpload = true)).run(manual = false)
        assertEquals(UploadStatus.ARCHIVED, jobById(jp).status)
        assertEquals(UploadStatus.FAILED, jobById(jn).status)
        assertEquals(UploadStatus.FAILED, db.documents().get(d)!!.status)
    }

    @Test fun `NAS ueberschreibt keine fremden Dateien`() = runBlocking {
        val nasId = db.profiles().upsertNas(NasProfileEntity(name = "SMB", protocol = TargetType.SMB, host = "nas", port = 445, baseDir = "in"))
        val d = document("a.pdf")
        val j = job(d, TargetType.SMB, nasId)
        val nas = FakeNas().apply { files["in/a.pdf"] = "fremd".toByteArray() }
        engine(nas).run(manual = false)
        assertEquals("in/a_2.pdf", jobById(j).remotePath)
        assertEquals("fremd", String(nas.files["in/a.pdf"]!!))
    }

    @Test fun `NAS-Wiederaufnahme nach Abbruch zwischen Umbenennen und Datenbank`() = runBlocking {
        val nasId = db.profiles().upsertNas(NasProfileEntity(name = "SMB", protocol = TargetType.SMB, host = "nas", port = 445, baseDir = "in"))
        val d = document("b.pdf")
        val pdf = File(db.documents().get(d)!!.pdfPath!!)
        val nas = FakeNas().apply { files["in/b.pdf"] = pdf.readBytes() }
        val j = runBlocking {
            db.jobs().insert(UploadJobEntity(documentId = d, targetType = TargetType.SMB, profileId = nasId, status = UploadStatus.UPLOADING, remotePath = "in/b.pdf"))
        }
        engine(nas).run(manual = false)
        assertEquals(UploadStatus.ARCHIVED, jobById(j).status)
        assertEquals(1, nas.files.size) // keine Kopie b_2.pdf
    }

    @Test fun `atomares Claiming verhindert parallele Uploads`() = runBlocking {
        val j = job(document(), TargetType.PAPERLESS, paperlessProfile(), UploadStatus.READY)
        assertEquals(1, db.jobs().claim(j, now))
        assertEquals(0, db.jobs().claim(j, now))
    }

    @Test fun `lokale Dateien erst nach bestaetigter Archivierung aller Ziele loeschen`() = runBlocking {
        settings = settings.copy(deleteAfterArchive = true)
        val p = paperlessProfile()
        val nasId = db.profiles().upsertNas(NasProfileEntity(name = "SFTP", protocol = TargetType.SFTP, host = "nas", port = 22))
        val d = document()
        job(d, TargetType.PAPERLESS, p)
        job(d, TargetType.SFTP, nasId)
        val pdf = File(db.documents().get(d)!!.pdfPath!!)
        engine(FakeNas(failUpload = true)).run(manual = false)
        assertTrue("PDF muss bleiben, solange ein Ziel fehlt", pdf.exists())
        now += Long.MAX_VALUE / 4
        engine(FakeNas()).run(manual = true)
        assertFalse(pdf.exists())
        assertTrue(db.documents().get(d)!!.localFilesDeleted)
        assertNull(db.documents().get(d)!!.pdfPath)
    }

    @Test fun `manuelle Synchronisierung ignoriert Nur-manuell-Einstellung`() = runBlocking {
        settings = settings.copy(manualOnly = true)
        val j = job(document(), TargetType.PAPERLESS, paperlessProfile())
        engine().run(manual = false)
        assertEquals(UploadStatus.WAITING_FOR_CONNECTION, jobById(j).status)
        engine().run(manual = true)
        assertEquals(UploadStatus.ARCHIVED, jobById(j).status)
    }
}
