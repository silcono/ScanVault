package de.scanvault.transfer.paperless

import de.scanvault.security.PinningTrustManager
import de.scanvault.security.UntrustedCertificateException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.source
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Verbindungsdaten eines Paperless-Profils (Token bereits entschlüsselt, nur im Speicher). */
data class PaperlessConnection(
    val baseUrl: String,
    val token: String,
    val pinnedCertSha256: String? = null,
    /** API-Version für den Accept-Header; null = Server-Standard. */
    val apiVersion: Int? = null,
)

data class ServerInfo(val apiVersion: Int?, val serverVersion: String?)

data class MetaItem(val id: Long, val name: String, val extra: String? = null)

data class PaperlessMetadata(
    val tags: List<MetaItem>,
    val correspondents: List<MetaItem>,
    val documentTypes: List<MetaItem>,
    val storagePaths: List<MetaItem>,
    val customFields: List<MetaItem>,
)

data class UploadFields(
    val title: String?,
    val created: String?,
    val correspondentId: Long?,
    val documentTypeId: Long?,
    val storagePathId: Long?,
    val tagIds: List<Long>,
    /** Custom-Field-ID → Wert (leer = Feld nur zuweisen). */
    val customFields: Map<Long, String>,
)

data class TaskInfo(val status: String?, val result: String?, val relatedDocument: String?, val fileName: String?)

/** Fehlerklassen, die der Sync-Engine sagen, wie weiter verfahren wird. */
sealed class PaperlessException(message: String, cause: Throwable? = null) : IOException(message, cause) {
    /** Token ungültig/abgelaufen oder keine Berechtigung – Wiederholen ist sinnlos. */
    class Auth(code: Int) : PaperlessException("Anmeldung fehlgeschlagen (HTTP $code). API-Token prüfen.")
    /** Server nicht erreichbar, bevor etwas gesendet wurde – gefahrlos wiederholbar. */
    class Unreachable(cause: Throwable) : PaperlessException("Server nicht erreichbar: ${cause.message ?: cause.javaClass.simpleName}", cause)
    /** Zertifikat unbekannt; Fingerabdruck zur Bestätigung durch den Nutzer. */
    class Certificate(val error: UntrustedCertificateException) : PaperlessException("Unbekanntes Zertifikat (SHA-256 ${error.sha256})", error)
    /** Verbindung brach ab, nachdem die Datei (teilweise) gesendet wurde – Ergebnis unklar. */
    class Uncertain(cause: Throwable) : PaperlessException("Upload-Ergebnis unklar: ${cause.message ?: cause.javaClass.simpleName}", cause)
    class Http(val code: Int, body: String) : PaperlessException("HTTP $code: ${body.take(300)}")
}

/**
 * Schlanker Client für die offizielle Paperless-ngx-REST-API.
 * Endpunkte: /api/ui_settings/ (Verbindungstest; /api/ leitet bei neueren Versionen auf HTML um) , /api/documents/post_document/ , /api/tasks/ , /api/documents/ , Metadatenlisten.
 */
class PaperlessClient(
    private val conn: PaperlessConnection,
    baseClient: OkHttpClient = DEFAULT_CLIENT,
) {
    val trustManager = PinningTrustManager(conn.pinnedCertSha256)

    private val client: OkHttpClient = baseClient.newBuilder().apply {
        if (conn.baseUrl.startsWith("https", ignoreCase = true)) {
            sslSocketFactory(trustManager.socketFactory(), trustManager)
            hostnameVerifier(trustManager.hostnameVerifier())
        }
    }.build()

    /**
     * Lesende Abrufe dürfen bei einer vom Server geschlossenen Keep-Alive-Verbindung wiederholt werden (idempotent).
     * Uploads laufen über [client] (ohne automatische Wiederholung) und immer über eine frische Verbindung,
     * damit eine veraltete Pool-Verbindung nie zu einem unklaren Upload-Ergebnis führt.
     */
    private val readClient: OkHttpClient = client.newBuilder().retryOnConnectionFailure(true).build()
    private val uploadClient: OkHttpClient = client.newBuilder().connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS)).build()

    private val base: HttpUrl = conn.baseUrl.trimEnd('/').toHttpUrl()

    private fun url(path: String): HttpUrl.Builder = base.newBuilder().addPathSegments(path.trim('/')).addPathSegment("")

    private fun request(u: HttpUrl) = Request.Builder().url(u)
        .header("Authorization", "Token ${conn.token}")
        .header("Accept", "application/json" + (conn.apiVersion?.let { "; version=$it" } ?: ""))

    /** Verbindungstest: erreicht den Server, prüft das Token und liest API-/Server-Version. */
    suspend fun testConnection(): ServerInfo {
        val resp = execute(request(url("api/ui_settings").build()).get().build(), sending = false)
        resp.use {
            checkStatus(it)
            return ServerInfo(
                apiVersion = it.header("X-Api-Version")?.trim()?.toIntOrNull(),
                serverVersion = it.header("X-Version"),
            )
        }
    }

    /** Schnelle Erreichbarkeitsprüfung mit kurzem Timeout. */
    suspend fun isReachable(): Boolean = runCatching {
        val quick = readClient.newBuilder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(6, TimeUnit.SECONDS).build()
        quick.newCall(request(url("api/ui_settings").build()).get().build()).await().use { true }
    }.getOrDefault(false)

    suspend fun fetchMetadata(): PaperlessMetadata = PaperlessMetadata(
        tags = list("api/tags"),
        correspondents = list("api/correspondents"),
        documentTypes = list("api/document_types"),
        storagePaths = list("api/storage_paths"),
        customFields = list("api/custom_fields") { it["data_type"]?.jsonPrimitive?.contentOrNull },
    )

    private suspend fun list(path: String, extra: (JsonObject) -> String? = { null }): List<MetaItem> {
        val out = mutableListOf<MetaItem>()
        var next: HttpUrl? = url(path).addQueryParameter("page_size", "1000").build()
        var guard = 0
        while (next != null && guard++ < 50) {
            val json = getJson(next).jsonObject
            json["results"]?.jsonArray?.forEach { el ->
                val o = el.jsonObject
                val id = o["id"]?.jsonPrimitive?.longOrNull ?: return@forEach
                val name = o["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                out += MetaItem(id, name, extra(o))
            }
            next = json["next"]?.jsonPrimitive?.contentOrNull?.let { runCatching { it.toHttpUrl() }.getOrNull() }
        }
        return out
    }

    /**
     * Lädt ein Dokument hoch. Liefert die Task-UUID.
     * Bricht die Verbindung ab, nachdem Daten gesendet wurden, wird [PaperlessException.Uncertain] geworfen.
     */
    suspend fun upload(file: File, fileName: String, fields: UploadFields, onProgress: (Float) -> Unit = {}): String {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM).apply {
            addFormDataPart("document", fileName, ProgressBody(file, "application/pdf", onProgress))
            fields.title?.takeIf { it.isNotBlank() }?.let { addFormDataPart("title", it) }
            fields.created?.let { addFormDataPart("created", it) }
            fields.correspondentId?.let { addFormDataPart("correspondent", it.toString()) }
            fields.documentTypeId?.let { addFormDataPart("document_type", it.toString()) }
            fields.storagePathId?.let { addFormDataPart("storage_path", it.toString()) }
            fields.tagIds.forEach { addFormDataPart("tags", it.toString()) }
            if (fields.customFields.isNotEmpty()) {
                if (fields.customFields.values.all { it.isEmpty() }) {
                    fields.customFields.keys.forEach { addFormDataPart("custom_fields", it.toString()) }
                } else {
                    val obj = JsonObject(fields.customFields.mapKeys { it.key.toString() }.mapValues { JsonPrimitive(it.value) })
                    addFormDataPart("custom_fields", obj.toString())
                }
            }
        }.build()
        val req = request(url("api/documents/post_document").build()).post(body).build()
        val resp = execute(req, sending = true)
        resp.use {
            checkStatus(it)
            val text = it.body.string().trim()
            // Antwort ist ein JSON-String mit der Task-UUID
            val id = runCatching { Json.parseToJsonElement(text).jsonPrimitive.content }.getOrElse { text.trim('"') }
            if (id.isBlank()) throw PaperlessException.Uncertain(IOException("Leere Antwort ohne Task-ID"))
            return id
        }
    }

    suspend fun task(taskId: String): TaskInfo? {
        val arr = getJson(url("api/tasks").addQueryParameter("task_id", taskId).build())
        val list = (arr as? JsonArray) ?: (arr as? JsonObject)?.get("results")?.jsonArray ?: return null
        return list.firstOrNull()?.let { parseTask(it.jsonObject) }
    }

    /** Sucht ein bereits archiviertes Dokument über die MD5-Prüfsumme des Originals. */
    suspend fun findDocumentByChecksum(md5: String): Long? {
        val json = getJson(url("api/documents").addQueryParameter("checksum__iexact", md5)
            .addQueryParameter("fields", "id").build()).jsonObject
        val count = json["count"]?.jsonPrimitive?.longOrNull ?: 0
        if (count == 0L) return null
        return json["results"]?.jsonArray?.firstOrNull()?.jsonObject?.get("id")?.jsonPrimitive?.longOrNull
    }

    /** Sucht Tasks zu einem Dateinamen (Fallback, wenn die Task-ID verloren ging). */
    suspend fun tasksForFile(fileName: String): List<TaskInfo> {
        val u = url("api/tasks").addQueryParameter("page_size", "100").addQueryParameter("ordering", "-date_created").build()
        val arr = getJson(u)
        val list = (arr as? JsonArray) ?: (arr as? JsonObject)?.get("results")?.jsonArray ?: return emptyList()
        return list.map { parseTask(it.jsonObject) }.filter { it.fileName == fileName }
    }

    fun documentWebUrl(documentId: Long): String = "${conn.baseUrl.trimEnd('/')}/documents/$documentId/details"

    private suspend fun getJson(u: HttpUrl): JsonElement {
        execute(request(u).get().build(), sending = false).use {
            checkStatus(it)
            return Json.parseToJsonElement(it.body.string())
        }
    }

    private fun checkStatus(r: Response) {
        if (r.code == 401 || r.code == 403) throw PaperlessException.Auth(r.code)
        if (!r.isSuccessful) throw PaperlessException.Http(r.code, runCatching { r.body.string() }.getOrDefault(""))
    }

    private suspend fun execute(req: Request, sending: Boolean): Response {
        val call = (if (sending) uploadClient else readClient).newCall(req)
        return try {
            call.await()
        } catch (e: IOException) {
            val cert = generateSequence(e as Throwable) { it.cause }.filterIsInstance<UntrustedCertificateException>().firstOrNull()
            when {
                cert != null -> throw PaperlessException.Certificate(cert)
                e is PaperlessException -> throw e
                // Kein Byte gesendet → gefahrlos wiederholbar. Sonst unklar.
                !sending || !(req.body as? MultipartBody)?.let { bodyStarted(it) }.orFalse() -> throw PaperlessException.Unreachable(e)
                else -> throw PaperlessException.Uncertain(e)
            }
        }
    }

    private fun bodyStarted(body: MultipartBody): Boolean =
        body.parts.any { (it.body as? ProgressBody)?.started == true }

    private fun Boolean?.orFalse() = this ?: false

    companion object {
        val DEFAULT_CLIENT: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false) // Wiederholungen steuert die Warteschlange, nicht OkHttp
            .build()
    }
}

/** Datei-Body mit Fortschritt; merkt sich, ob schon Bytes geschrieben wurden. */
class ProgressBody(private val file: File, contentType: String, private val onProgress: (Float) -> Unit) : RequestBody() {
    private val type = contentType.toMediaType()
    @Volatile var started = false
        private set

    override fun contentType() = type
    override fun contentLength() = file.length()
    override fun writeTo(sink: BufferedSink) {
        val total = file.length().coerceAtLeast(1)
        var sent = 0L
        file.source().use { src ->
            val buf = okio.Buffer()
            while (true) {
                val n = src.read(buf, 64 * 1024)
                if (n < 0) break
                started = true
                sink.write(buf, n)
                sent += n
                onProgress(sent.toFloat() / total)
            }
        }
    }
}

suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) = cont.resume(response)
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }
    })
    cont.invokeOnCancellation { runCatching { cancel() } }
}

suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }

/**
 * Liest einen Task aus der Paperless-API, egal ob im Format bis API v9
 * (`result`, `related_document`, `task_file_name`) oder ab v10
 * (`result_data`, `related_document_ids`, `input_data.filename`).
 *
 * Ab v10 liefert Paperless ein abgelehntes Duplikat bzw. einen gestoppten Import als *Ergebnis*
 * (`duplicate_of` / `reason`), nicht zwingend mit Status FAILURE. Beides wird hier als FAILURE
 * mit lesbarer Meldung zurückgegeben, damit es nie als „archiviert“ gilt.
 */
internal fun parseTask(o: JsonObject): TaskInfo {
    fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.contentOrNull
    var status = o["status"].str()
    var result = o["result"].str()
    var related = o["related_document"].str()
        ?: (o["related_document_ids"] as? JsonArray)?.firstOrNull().str()
    val fileName = o["task_file_name"].str() ?: (o["input_data"] as? JsonObject)?.get("filename").str()
    (o["result_data"] as? JsonObject)?.let { rd ->
        val docId = rd["document_id"].str()
        val dup = rd["duplicate_of"].str()
        val reason = rd["reason"].str()
        val error = rd["error_message"].str() ?: rd["error"].str() ?: rd["message"].str()
        when {
            docId != null -> { related = related ?: docId; result = result ?: "Success. New document id $docId created" }
            dup != null -> { status = "FAILURE"; related = dup; result = "Not consuming: It is a duplicate of document #$dup" }
            reason != null -> { status = "FAILURE"; result = reason }
            error != null -> result = result ?: error
        }
    }
    return TaskInfo(status = status, result = result, relatedDocument = related, fileName = fileName)
}
