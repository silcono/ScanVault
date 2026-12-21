package de.scanvault.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import de.scanvault.core.model.DocType
import de.scanvault.core.model.TargetType
import de.scanvault.core.model.UploadStatus
import java.time.LocalDate

enum class PaperlessMode(val label: String) {
    AUTO("Paperless klassifiziert automatisch"),
    SUGGESTED("App-Vorschlag / manuelle Metadaten"),
}

enum class ProcessingState { PENDING, DONE, FAILED }

@Entity(tableName = "documents", indices = [Index("status"), Index("pdfSha256"), Index("createdAt")])
data class DocumentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String = "",
    val fileName: String = "",
    /** true, sobald der Nutzer den Dateinamen selbst geändert hat – dann nicht mehr automatisch überschreiben. */
    val fileNameEdited: Boolean = false,
    val docType: DocType = DocType.SONSTIGES,
    val typeConfidence: Float = 0f,
    val sender: String? = null,
    val documentDate: LocalDate? = null,
    val invoiceNumber: String? = null,
    val customerNumber: String? = null,
    val contractNumber: String? = null,
    val orderNumber: String? = null,
    val amount: String? = null,
    val customText: String? = null,
    val ocrText: String = "",
    val barcodes: String = "",
    val uncertainFields: String = "",
    val needsReview: Boolean = false,
    /** Vom Nutzer bestätigt (Editor „Speichern“). */
    val confirmed: Boolean = false,
    val processing: ProcessingState = ProcessingState.PENDING,
    val processingError: String? = null,
    val pdfPath: String? = null,
    val pdfSha256: String? = null,
    val pdfMd5: String? = null,
    val pdfSize: Long = 0,
    val duplicateOfId: Long? = null,
    /** SHA-256 über die unveränderten Ausgangsbilder – erkennt Duplikate unabhängig von PDF-Metadaten. */
    val sourceSha256: String? = null,
    val status: UploadStatus = UploadStatus.LOCAL_SAVED,
    val paperlessMode: PaperlessMode = PaperlessMode.SUGGESTED,
    /** Namen, aufgelöst beim Upload gegen den Metadaten-Cache des jeweiligen Profils. */
    val paperlessTags: String = "",
    val paperlessCorrespondent: String? = null,
    val paperlessDocumentType: String? = null,
    val paperlessStoragePath: String? = null,
    /** JSON-Objekt Feldname → Wert. */
    val paperlessCustomFields: String = "{}",
    val localFilesDeleted: Boolean = false,
    val batchId: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
) {
    val tagList: List<String> get() = paperlessTags.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
}

enum class PageFilter(val label: String) { ORIGINAL("Original"), COLOR("Farbe optimiert"), GRAY("Graustufen"), BW("Schwarz-Weiß") }

@Entity(
    tableName = "pages",
    foreignKeys = [ForeignKey(DocumentEntity::class, ["id"], ["documentId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("documentId")],
)
data class PageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val documentId: Long,
    val position: Int,
    /** Unverändertes Original (wird nie überschrieben). */
    val originalPath: String,
    val filter: PageFilter = PageFilter.ORIGINAL,
    val brightness: Float = 0f,
    val contrast: Float = 1f,
    val shadowReduction: Boolean = false,
    /** 0, 90, 180, 270 im Uhrzeigersinn. */
    val rotation: Int = 0,
    /** 8 normierte Werte x1,y1,…,x4,y4 (oben-links, oben-rechts, unten-rechts, unten-links) oder null. */
    val crop: String? = null,
    val ocrText: String = "",
    /** JSON-Liste von OCR-Zeilen mit normierten Boxen, bezogen auf das bearbeitete Bild. */
    val ocrLines: String = "[]",
    val barcodes: String = "",
    val ocrDone: Boolean = false,
)

@Entity(
    tableName = "upload_jobs",
    foreignKeys = [ForeignKey(DocumentEntity::class, ["id"], ["documentId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["documentId", "targetType", "profileId"], unique = true), Index("status")],
)
data class UploadJobEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val documentId: Long,
    val targetType: TargetType,
    val profileId: Long,
    val status: UploadStatus = UploadStatus.WAITING_FOR_CONNECTION,
    val attempts: Int = 0,
    val nextAttemptAt: Long = 0,
    val lastError: String? = null,
    val progress: Float = 0f,
    /** Ergebnis unklar (Abbruch nach dem Senden) → vor neuem Versuch serverseitig prüfen. */
    val uncertain: Boolean = false,
    val remoteTaskId: String? = null,
    val remoteDocumentId: Long? = null,
    /** NAS: endgültiger Zielpfad, wird vor dem Upload festgelegt. */
    val remotePath: String? = null,
    /** Hochgeladener Dateiname und SHA-256 zum Zeitpunkt des Uploads. */
    val uploadedName: String? = null,
    val uploadedSha256: String? = null,
    val nasPathTemplate: String? = null,
    val claimedAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null,
)

@Entity(tableName = "paperless_profiles")
data class PaperlessProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val https: Boolean = true,
    val host: String,
    val port: Int? = null,
    val basePath: String = "",
    /** Keystore-verschlüsseltes API-Token. */
    val tokenCipher: String = "",
    val pinnedCertSha256: String? = null,
    val apiVersion: Int? = null,
    val serverVersion: String? = null,
    val defaultMode: PaperlessMode = PaperlessMode.SUGGESTED,
    val isDefault: Boolean = false,
    val lastMetaSync: Long? = null,
) {
    fun baseUrl(): String {
        val scheme = if (https) "https" else "http"
        val p = port?.let { ":$it" } ?: ""
        val path = basePath.trim('/').let { if (it.isEmpty()) "" else "/$it" }
        return "$scheme://${host.trim()}$p$path"
    }
}

@Entity(tableName = "nas_profiles")
data class NasProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val protocol: TargetType,
    val host: String,
    val port: Int,
    val username: String = "",
    /** Keystore-verschlüsseltes Passwort. */
    val passwordCipher: String = "",
    /** Keystore-verschlüsselter privater SFTP-Schlüssel (PEM/OpenSSH), optional. */
    val privateKeyCipher: String = "",
    /** SMB: Freigabename. */
    val shareName: String = "",
    /** Basisverzeichnis, z. B. "Dokumente" oder "paperless/consume". */
    val baseDir: String = "",
    /** Dynamischer Unterpfad, z. B. "{Typordner}/{Jahr}". */
    val pathTemplate: String = "",
    val isConsumeFolder: Boolean = false,
    val smbEncrypt: Boolean = false,
    val pinnedCertSha256: String? = null,
    val hostKeyFingerprint: String? = null,
    val isDefault: Boolean = false,
)

enum class MetaKind { TAG, CORRESPONDENT, DOCUMENT_TYPE, STORAGE_PATH, CUSTOM_FIELD }

@Entity(tableName = "paperless_meta", primaryKeys = ["profileId", "kind", "remoteId"])
data class PaperlessMetaEntity(
    val profileId: Long,
    val kind: MetaKind,
    val remoteId: Long,
    val name: String,
    /** Custom Fields: Datentyp (string, integer, monetary …). */
    val extra: String? = null,
)

@Entity(tableName = "rules")
data class RuleEntity(
    @PrimaryKey val id: String,
    val position: Int,
    val json: String,
)
