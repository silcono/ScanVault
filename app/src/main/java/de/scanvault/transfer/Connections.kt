package de.scanvault.transfer

import de.scanvault.data.db.AppDatabase
import de.scanvault.data.db.MetaKind
import de.scanvault.data.db.NasProfileEntity
import de.scanvault.data.db.PaperlessMetaEntity
import de.scanvault.data.db.PaperlessProfileEntity
import de.scanvault.security.SecretCipher
import de.scanvault.transfer.nas.NasConnection
import de.scanvault.transfer.paperless.PaperlessClient
import de.scanvault.transfer.paperless.PaperlessConnection

/** Baut Verbindungen aus Profilen; Geheimnisse werden erst hier (im Speicher) entschlüsselt. */
class Connections(private val secrets: SecretCipher) {
    fun paperless(p: PaperlessProfileEntity) =
        PaperlessConnection(p.baseUrl(), secrets.decrypt(p.tokenCipher), p.pinnedCertSha256, p.apiVersion?.coerceAtMost(MAX_API_VERSION))

    fun nas(p: NasProfileEntity) = NasConnection(
        protocol = p.protocol, host = p.host, port = p.port, username = p.username,
        password = secrets.decrypt(p.passwordCipher), privateKey = secrets.decrypt(p.privateKeyCipher),
        shareName = p.shareName, smbEncrypt = p.smbEncrypt, pinnedCertSha256 = p.pinnedCertSha256,
        hostKeyFingerprint = p.hostKeyFingerprint,
    )

    companion object {
        /** Höchste API-Version, gegen die die Felder dieser App geprüft wurden. */
        const val MAX_API_VERSION = 9
    }
}

/** Lädt Tags, Korrespondenten, Dokumententypen, Speicherpfade und Custom Fields in den lokalen Cache (offline nutzbar). */
suspend fun refreshPaperlessMetadata(db: AppDatabase, profile: PaperlessProfileEntity, client: PaperlessClient, now: Long = System.currentTimeMillis()) {
    val m = client.fetchMetadata()
    val items = m.tags.map { PaperlessMetaEntity(profile.id, MetaKind.TAG, it.id, it.name) } +
        m.correspondents.map { PaperlessMetaEntity(profile.id, MetaKind.CORRESPONDENT, it.id, it.name) } +
        m.documentTypes.map { PaperlessMetaEntity(profile.id, MetaKind.DOCUMENT_TYPE, it.id, it.name) } +
        m.storagePaths.map { PaperlessMetaEntity(profile.id, MetaKind.STORAGE_PATH, it.id, it.name) } +
        m.customFields.map { PaperlessMetaEntity(profile.id, MetaKind.CUSTOM_FIELD, it.id, it.name, it.extra) }
    db.meta().replace(profile.id, items)
    val current = db.profiles().paperless(profile.id) ?: profile
    db.profiles().upsertPaperless(current.copy(lastMetaSync = now))
}
