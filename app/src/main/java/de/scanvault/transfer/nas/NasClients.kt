package de.scanvault.transfer.nas

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2Dialect
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.UserInfo
import de.scanvault.core.model.TargetType
import de.scanvault.security.PinningTrustManager
import de.scanvault.security.UntrustedCertificateException
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.net.ftp.FTPSClient
import java.io.Closeable
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.EnumSet
import java.util.concurrent.TimeUnit

/** Entschlüsselte Verbindungsdaten eines NAS-Profils (nur im Speicher). */
data class NasConnection(
    val protocol: TargetType,
    val host: String,
    val port: Int,
    val username: String,
    val password: String,
    val privateKey: String = "",
    val shareName: String = "",
    val smbEncrypt: Boolean = false,
    val pinnedCertSha256: String? = null,
    val hostKeyFingerprint: String? = null,
)

class HostKeyUnknownException(val fingerprint: String, val keyType: String) :
    IOException("Unbekannter SSH-Host-Schlüssel ($keyType SHA256:$fingerprint)")

class NasAuthException(message: String) : IOException(message)

/** Gemeinsame Schnittstelle aller Dateiprotokolle. Pfade immer mit '/' und relativ zur Freigabe/zum Login-Verzeichnis. */
interface NasClient : Closeable {
    fun connect()
    fun ensureDir(path: String)
    fun exists(path: String): Boolean
    fun size(path: String): Long?
    fun upload(local: File, remotePath: String, onProgress: (Float) -> Unit)
    fun rename(from: String, to: String)
    fun delete(path: String)
}

object NasClientFactory {
    fun create(c: NasConnection): NasClient = when (c.protocol) {
        TargetType.SMB -> SmbNasClient(c)
        TargetType.SFTP -> SftpNasClient(c)
        TargetType.FTPS, TargetType.FTP -> FtpNasClient(c)
        TargetType.PAPERLESS -> error("Kein NAS-Protokoll")
    }

    /** TCP-Erreichbarkeit des Ports (keine Anmeldung). */
    fun isReachable(host: String, port: Int, timeoutMs: Int = 3000): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs) }
        true
    }.getOrDefault(false)
}

internal class ProgressInputStream(inp: InputStream, private val total: Long, private val cb: (Float) -> Unit) : FilterInputStream(inp) {
    private var read = 0L
    override fun read(): Int = super.read().also { if (it >= 0) tick(1) }
    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) tick(it.toLong()) }
    private fun tick(n: Long) { read += n; cb((read.toFloat() / total.coerceAtLeast(1)).coerceAtMost(1f)) }
}

/** Verbindet Pfadteile mit „/“. Ein führender „/“ des ersten Teils bleibt erhalten (absolute SFTP-Pfade); „.“ und „..“ werden verworfen. */
fun joinPath(vararg parts: String): String {
    val absolute = parts.firstOrNull { it.isNotBlank() }?.trim()?.let { it.startsWith("/") || it.startsWith("\\") } == true
    val joined = parts.flatMap { it.replace('\\', '/').split('/') }.filter { it.isNotBlank() && it != "." && it != ".." }.joinToString("/")
    return if (absolute) "/$joined" else joined
}

// ------------------------------------------------------------------------------------------ SMB

class SmbNasClient(private val c: NasConnection) : NasClient {
    private var client: SMBClient? = null
    private var connection: Connection? = null
    private var session: Session? = null
    private lateinit var share: DiskShare

    override fun connect() {
        val config = SmbConfig.builder()
            .withDialects(SMB2Dialect.SMB_3_1_1, SMB2Dialect.SMB_3_0_2, SMB2Dialect.SMB_3_0, SMB2Dialect.SMB_2_1, SMB2Dialect.SMB_2_0_2)
            .withEncryptData(c.smbEncrypt)
            .withSigningRequired(true)
            .withSecurityProvider(BCSecurityProvider())
            .withTimeout(30, TimeUnit.SECONDS)
            .withSoTimeout(60, TimeUnit.SECONDS)
            .build()
        val cl = SMBClient(config).also { client = it }
        val conn = cl.connect(c.host, c.port).also { connection = it }
        val (domain, user) = c.username.split('\\', limit = 2).let { if (it.size == 2) it[0] to it[1] else null to it[0] }
        try {
            val s = conn.authenticate(AuthenticationContext(user, c.password.toCharArray(), domain)).also { session = it }
            share = s.connectShare(c.shareName) as? DiskShare ?: throw IOException("'${c.shareName}' ist keine Datei-Freigabe")
        } catch (e: SMBApiException) {
            if (e.status == NtStatus.STATUS_LOGON_FAILURE || e.status == NtStatus.STATUS_ACCESS_DENIED) {
                throw NasAuthException("SMB-Anmeldung fehlgeschlagen (${e.status})")
            }
            throw e
        }
    }

    private fun p(path: String) = path.trimStart('/').replace('/', '\\') // SMB-Pfade sind immer relativ zur Freigabe

    override fun ensureDir(path: String) {
        var cur = ""
        for (seg in path.split('/').filter { it.isNotBlank() }) {
            cur = if (cur.isEmpty()) seg else "$cur/$seg"
            if (!share.folderExists(p(cur))) share.mkdir(p(cur))
        }
    }

    override fun exists(path: String) = runCatching { share.fileExists(p(path)) }.getOrDefault(false)

    override fun size(path: String): Long? = runCatching {
        share.getFileInformation(p(path)).standardInformation.endOfFile
    }.getOrNull()

    override fun upload(local: File, remotePath: String, onProgress: (Float) -> Unit) {
        val f = share.openFile(
            p(remotePath), EnumSet.of(AccessMask.GENERIC_WRITE), EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
            SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OVERWRITE_IF, EnumSet.noneOf(SMB2CreateOptions::class.java),
        )
        f.use { file ->
            ProgressInputStream(local.inputStream(), local.length(), onProgress).use { inp ->
                file.outputStream.use { out -> inp.copyTo(out, 64 * 1024) }
            }
        }
    }

    override fun rename(from: String, to: String) {
        share.openFile(
            p(from), EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_WRITE), null, SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN, null,
        ).use { it.rename(p(to), false) }
    }

    override fun delete(path: String) { runCatching { share.rm(p(path)) } }

    override fun close() {
        runCatching { share.close() }
        runCatching { session?.close() }
        runCatching { connection?.close() }
        runCatching { client?.close() }
    }
}

// ------------------------------------------------------------------------------------------ SFTP

class SftpNasClient(private val c: NasConnection) : NasClient {
    private val jsch = JSch()
    private var session: com.jcraft.jsch.Session? = null
    private lateinit var sftp: ChannelSftp
    private var home = ""

    /** Prüft den Host-Schlüssel gegen den gespeicherten SHA-256-Fingerabdruck (TOFU mit Bestätigung). */
    private inner class PinnedHostKeys : HostKeyRepository {
        var seen: Pair<String, String>? = null
        override fun check(host: String?, key: ByteArray?): Int {
            val fp = Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(key))
            seen = fp to (runCatching { HostKey(host, key).type }.getOrDefault("?"))
            return if (c.hostKeyFingerprint != null && c.hostKeyFingerprint == fp) HostKeyRepository.OK else HostKeyRepository.NOT_INCLUDED
        }
        override fun add(hostkey: HostKey?, ui: UserInfo?) = Unit
        override fun remove(host: String?, type: String?) = Unit
        override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
        override fun getKnownHostsRepositoryID() = "scanvault"
        override fun getHostKey(): Array<HostKey> = emptyArray()
        override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
    }

    override fun connect() {
        val repo = PinnedHostKeys()
        jsch.hostKeyRepository = repo
        if (c.privateKey.isNotBlank()) {
            jsch.addIdentity("scanvault", c.privateKey.toByteArray(), null, c.password.takeIf { it.isNotEmpty() }?.toByteArray())
        }
        val s = jsch.getSession(c.username, c.host, c.port).also { session = it }
        if (c.privateKey.isBlank()) s.setPassword(c.password)
        s.setConfig("StrictHostKeyChecking", "yes")
        s.setConfig("PreferredAuthentications", if (c.privateKey.isBlank()) "password,keyboard-interactive" else "publickey")
        try {
            s.connect(15_000)
        } catch (e: com.jcraft.jsch.JSchException) {
            val seen = repo.seen
            if (seen != null && seen.first != c.hostKeyFingerprint) throw HostKeyUnknownException(seen.first, seen.second)
            if (e.message?.contains("Auth fail", true) == true) throw NasAuthException("SFTP-Anmeldung fehlgeschlagen")
            throw IOException(e.message, e)
        }
        sftp = (s.openChannel("sftp") as ChannelSftp).apply { connect(15_000) }
        home = sftp.pwd().trimEnd('/')
    }

    private fun abs(path: String) = if (path.startsWith("/")) path else "$home/$path"

    override fun ensureDir(path: String) {
        var cur = if (path.startsWith("/")) "" else home
        for (seg in path.split('/').filter { it.isNotBlank() }) {
            cur = "$cur/$seg"
            try { sftp.stat(cur) } catch (_: SftpException) { sftp.mkdir(cur) }
        }
    }

    override fun exists(path: String) = size(path) != null

    override fun size(path: String): Long? = try { sftp.stat(abs(path)).size } catch (_: SftpException) { null }

    override fun upload(local: File, remotePath: String, onProgress: (Float) -> Unit) {
        ProgressInputStream(local.inputStream(), local.length(), onProgress).use { sftp.put(it, abs(remotePath), ChannelSftp.OVERWRITE) }
    }

    override fun rename(from: String, to: String) = sftp.rename(abs(from), abs(to))

    override fun delete(path: String) { runCatching { sftp.rm(abs(path)) } }

    override fun close() {
        runCatching { sftp.disconnect() }
        runCatching { session?.disconnect() }
    }
}

// ------------------------------------------------------------------------------------------ FTP / FTPS

class FtpNasClient(private val c: NasConnection) : NasClient {
    private val tls = c.protocol == TargetType.FTPS
    private val trust = PinningTrustManager(c.pinnedCertSha256)
    private lateinit var ftp: FTPClient

    override fun connect() {
        ftp = if (tls) FTPSClient("TLS", false).apply {
            trustManager = trust
            // Hostname wird über die Systemprüfung bzw. den exakten Zertifikats-Pin abgesichert
            isEndpointCheckingEnabled = c.pinnedCertSha256 == null
        } else FTPClient()
        ftp.connectTimeout = 15_000
        ftp.defaultTimeout = 30_000
        ftp.controlEncoding = "UTF-8"
        try {
            ftp.connect(c.host, c.port)
        } catch (e: IOException) {
            val cert = generateSequence(e as Throwable) { it.cause }.filterIsInstance<UntrustedCertificateException>().firstOrNull()
            if (cert != null) throw cert.let { IOException(it.message, it) }
            throw e
        }
        if (!FTPReply.isPositiveCompletion(ftp.replyCode)) throw IOException("FTP-Server lehnt ab: ${ftp.replyString}")
        if (!ftp.login(c.username, c.password)) throw NasAuthException("FTP-Anmeldung fehlgeschlagen")
        if (ftp is FTPSClient) {
            (ftp as FTPSClient).execPBSZ(0)
            (ftp as FTPSClient).execPROT("P") // Datenkanal verschlüsseln
        }
        ftp.enterLocalPassiveMode()
        ftp.setFileType(FTP.BINARY_FILE_TYPE)
        runCatching { ftp.sendCommand("OPTS UTF8 ON") }
    }

    override fun ensureDir(path: String) {
        var cur = ""
        for (seg in path.split('/').filter { it.isNotBlank() }) {
            cur = if (cur.isEmpty()) seg else "$cur/$seg"
            if (!ftp.changeWorkingDirectory("/$cur")) {
                if (!ftp.makeDirectory("/$cur")) throw IOException("Ordner konnte nicht angelegt werden: $cur (${ftp.replyString.trim()})")
            }
        }
        ftp.changeWorkingDirectory("/")
    }

    private fun fp(path: String) = "/" + path.trimStart('/')

    override fun exists(path: String) = size(path) != null

    override fun size(path: String): Long? {
        val files = runCatching { ftp.listFiles(fp(path)) }.getOrNull() ?: return null
        return files.firstOrNull { it.isFile }?.size
    }

    override fun upload(local: File, remotePath: String, onProgress: (Float) -> Unit) {
        val ok = ProgressInputStream(local.inputStream(), local.length(), onProgress).use { ftp.storeFile(fp(remotePath), it) }
        if (!ok) throw IOException("Upload fehlgeschlagen: ${ftp.replyString.trim()}")
    }

    override fun rename(from: String, to: String) {
        if (!ftp.rename(fp(from), fp(to))) throw IOException("Umbenennen fehlgeschlagen: ${ftp.replyString.trim()}")
    }

    override fun delete(path: String) { runCatching { ftp.deleteFile(fp(path)) } }

    override fun close() {
        runCatching { ftp.logout() }
        runCatching { ftp.disconnect() }
    }
}
