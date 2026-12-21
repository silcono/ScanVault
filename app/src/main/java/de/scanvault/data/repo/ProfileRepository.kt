package de.scanvault.data.repo

import de.scanvault.core.model.TargetType
import de.scanvault.data.db.AppDatabase
import de.scanvault.data.db.NasProfileEntity
import de.scanvault.data.db.PaperlessProfileEntity
import de.scanvault.security.SecretCipher
import de.scanvault.security.UntrustedCertificateException
import de.scanvault.transfer.Connections
import de.scanvault.transfer.refreshPaperlessMetadata
import de.scanvault.transfer.nas.HostKeyUnknownException
import de.scanvault.transfer.nas.NasClientFactory
import de.scanvault.transfer.nas.NasConnection
import de.scanvault.transfer.paperless.PaperlessClient
import de.scanvault.transfer.paperless.PaperlessConnection
import de.scanvault.transfer.paperless.PaperlessException
import de.scanvault.security.SafeLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Ergebnis eines Verbindungstests – inkl. Fingerabdrücken, die der Nutzer bestätigen kann. */
sealed interface TestResult {
    data class Ok(val message: String) : TestResult
    data class Failed(val message: String) : TestResult
    data class CertificateUnknown(val sha256: String, val subject: String) : TestResult
    data class HostKeyUnknown(val fingerprint: String, val type: String) : TestResult
}

@Serializable
data class PaperlessProfileExport(val name: String, val https: Boolean, val host: String, val port: Int?, val basePath: String)

@Serializable
data class NasProfileExport(
    val name: String, val protocol: TargetType, val host: String, val port: Int, val username: String,
    val shareName: String, val baseDir: String, val pathTemplate: String, val isConsumeFolder: Boolean, val smbEncrypt: Boolean,
)

class ProfileRepository(private val db: AppDatabase, private val secrets: SecretCipher) {
    private val dao = db.profiles()

    fun encrypt(plain: String) = secrets.encrypt(plain)
    fun hasSecret(cipher: String) = cipher.isNotEmpty()

    suspend fun savePaperless(p: PaperlessProfileEntity, newToken: String?): Long {
        val withToken = if (newToken != null) p.copy(tokenCipher = secrets.encrypt(newToken.trim())) else p
        return if (withToken.id == 0L) dao.upsertPaperless(withToken) else { dao.upsertPaperless(withToken); withToken.id }
    }

    suspend fun saveNas(p: NasProfileEntity, newPassword: String?, newKey: String?): Long {
        var x = p
        if (newPassword != null) x = x.copy(passwordCipher = secrets.encrypt(newPassword))
        if (newKey != null) x = x.copy(privateKeyCipher = secrets.encrypt(newKey.trim()))
        return if (x.id == 0L) dao.upsertNas(x) else { dao.upsertNas(x); x.id }
    }

    suspend fun testPaperless(p: PaperlessProfileEntity, token: String?): TestResult = withContext(Dispatchers.IO) {
        val conn = PaperlessConnection(p.baseUrl(), token ?: secrets.decrypt(p.tokenCipher), p.pinnedCertSha256)
        val client = PaperlessClient(conn)
        try {
            val info = client.testConnection()
            if (p.id != 0L) {
                dao.upsertPaperless(p.copy(apiVersion = info.apiVersion, serverVersion = info.serverVersion))
                runCatching {
                    val prof = dao.paperless(p.id)!!
                    refreshPaperlessMetadata(db, prof, PaperlessClient(connections.paperless(prof)))
                }.onFailure { SafeLog.w("Metadaten nach Test", it) }
            }
            TestResult.Ok("Verbunden. Paperless ${info.serverVersion ?: "?"}, API-Version ${info.apiVersion ?: "?"}")
        } catch (e: PaperlessException.Certificate) {
            TestResult.CertificateUnknown(e.error.sha256, e.error.subject)
        } catch (e: Exception) {
            TestResult.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    suspend fun refreshMetadata(profileId: Long): String = withContext(Dispatchers.IO) {
        val p = dao.paperless(profileId) ?: return@withContext "Profil fehlt"
        try {
            refreshPaperlessMetadata(db, p, PaperlessClient(connections.paperless(p)))
            "Metadaten aktualisiert"
        } catch (e: Exception) {
            SafeLog.w("Metadaten", e)
            "Fehler: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private val connections = Connections(secrets)

    suspend fun testNas(p: NasProfileEntity, password: String?, key: String?): TestResult = withContext(Dispatchers.IO) {
        val conn = NasConnection(
            p.protocol, p.host, p.port, p.username, password ?: secrets.decrypt(p.passwordCipher),
            key ?: secrets.decrypt(p.privateKeyCipher), p.shareName, p.smbEncrypt, p.pinnedCertSha256, p.hostKeyFingerprint,
        )
        if (!NasClientFactory.isReachable(p.host, p.port)) return@withContext TestResult.Failed("${p.host}:${p.port} nicht erreichbar")
        val client = NasClientFactory.create(conn)
        try {
            client.connect()
            val dir = de.scanvault.transfer.nas.joinPath(p.baseDir)
            if (dir.isNotEmpty()) client.ensureDir(dir)
            // Schreibtest mit versteckter Datei
            val probe = de.scanvault.transfer.nas.joinPath(dir, ".scanvault-test")
            val tmp = java.io.File.createTempFile("probe", ".txt").apply { writeText("ScanVault") }
            client.upload(tmp, probe) {}
            val ok = client.size(probe) == tmp.length()
            client.delete(probe); tmp.delete()
            if (ok) TestResult.Ok("Verbunden, Ordner beschreibbar: /${dir}") else TestResult.Failed("Schreibtest fehlgeschlagen")
        } catch (e: HostKeyUnknownException) {
            TestResult.HostKeyUnknown(e.fingerprint, e.keyType)
        } catch (e: Exception) {
            val cert = generateSequence(e as Throwable) { it.cause }.filterIsInstance<UntrustedCertificateException>().firstOrNull()
            if (cert != null) TestResult.CertificateUnknown(cert.sha256, cert.subject) else TestResult.Failed(e.message ?: e.javaClass.simpleName)
        } finally {
            runCatching { client.close() }
        }
    }

    // ---------------------------------------------------------------- Export (ohne Geheimnisse)

    suspend fun exportProfiles(): Pair<List<PaperlessProfileExport>, List<NasProfileExport>> =
        dao.paperless().map { PaperlessProfileExport(it.name, it.https, it.host, it.port, it.basePath) } to
            dao.nas().map { NasProfileExport(it.name, it.protocol, it.host, it.port, it.username, it.shareName, it.baseDir, it.pathTemplate, it.isConsumeFolder, it.smbEncrypt) }

    suspend fun importProfiles(paperless: List<PaperlessProfileExport>, nas: List<NasProfileExport>) {
        val existingP = dao.paperless().map { it.name }.toSet()
        paperless.filter { it.name !in existingP }.forEach {
            dao.upsertPaperless(PaperlessProfileEntity(name = it.name, https = it.https, host = it.host, port = it.port, basePath = it.basePath))
        }
        val existingN = dao.nas().map { it.name }.toSet()
        nas.filter { it.name !in existingN }.forEach {
            dao.upsertNas(NasProfileEntity(name = it.name, protocol = it.protocol, host = it.host, port = it.port, username = it.username,
                shareName = it.shareName, baseDir = it.baseDir, pathTemplate = it.pathTemplate, isConsumeFolder = it.isConsumeFolder, smbEncrypt = it.smbEncrypt))
        }
    }

    companion object { val json = Json { ignoreUnknownKeys = true; prettyPrint = true } }
}
