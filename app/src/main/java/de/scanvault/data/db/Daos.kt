package de.scanvault.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import de.scanvault.core.model.UploadStatus
import kotlinx.coroutines.flow.Flow

@Dao
interface DocumentDao {
    @Insert suspend fun insert(doc: DocumentEntity): Long
    @Update suspend fun update(doc: DocumentEntity)
    @Delete suspend fun delete(doc: DocumentEntity)

    @Query("SELECT * FROM documents WHERE id = :id") suspend fun get(id: Long): DocumentEntity?
    @Query("SELECT * FROM documents WHERE id = :id") fun observe(id: Long): Flow<DocumentEntity?>
    @Query("SELECT * FROM documents ORDER BY createdAt DESC") fun observeAll(): Flow<List<DocumentEntity>>
    @Query("SELECT * FROM documents ORDER BY createdAt DESC LIMIT :limit") fun observeRecent(limit: Int): Flow<List<DocumentEntity>>
    @Query("SELECT * FROM documents") suspend fun all(): List<DocumentEntity>
    @Query("SELECT * FROM documents WHERE processing = 'PENDING'") suspend fun pendingProcessing(): List<DocumentEntity>
    @Query("SELECT * FROM documents WHERE pdfSha256 = :sha AND id != :exceptId LIMIT 1")
    suspend fun findBySha(sha: String, exceptId: Long): DocumentEntity?
    @Query("SELECT * FROM documents WHERE sourceSha256 = :sha AND id != :exceptId ORDER BY createdAt LIMIT 1")
    suspend fun findBySourceSha(sha: String, exceptId: Long): DocumentEntity?
    @Query("SELECT fileName FROM documents WHERE id != :exceptId") suspend fun fileNames(exceptId: Long): List<String>
    @Query("UPDATE documents SET status = :status, updatedAt = :now WHERE id = :id")
    suspend fun setStatus(id: Long, status: UploadStatus, now: Long = System.currentTimeMillis())
}

@Dao
interface PageDao {
    @Insert suspend fun insert(page: PageEntity): Long
    @Update suspend fun update(page: PageEntity)
    @Update suspend fun updateAll(pages: List<PageEntity>)
    @Delete suspend fun delete(page: PageEntity)
    @Query("SELECT * FROM pages WHERE id = :id") suspend fun get(id: Long): PageEntity?
    @Query("SELECT * FROM pages WHERE documentId = :docId ORDER BY position") suspend fun forDocument(docId: Long): List<PageEntity>
    @Query("SELECT * FROM pages WHERE documentId = :docId ORDER BY position") fun observeForDocument(docId: Long): Flow<List<PageEntity>>
    @Query("SELECT COUNT(*) FROM pages WHERE documentId = :docId") suspend fun count(docId: Long): Int
}

/** Job + Dokument für die Anzeige in der Warteschlange. */
data class JobWithDocument(
    @androidx.room.Embedded val job: UploadJobEntity,
    @androidx.room.Relation(parentColumn = "documentId", entityColumn = "id") val document: DocumentEntity?,
)

@Dao
interface UploadJobDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(job: UploadJobEntity): Long
    @Update suspend fun update(job: UploadJobEntity)
    @Delete suspend fun delete(job: UploadJobEntity)

    @Query("SELECT * FROM upload_jobs WHERE id = :id") suspend fun get(id: Long): UploadJobEntity?
    @Query("SELECT * FROM upload_jobs WHERE documentId = :docId") suspend fun forDocument(docId: Long): List<UploadJobEntity>
    @Query("SELECT * FROM upload_jobs WHERE documentId = :docId") fun observeForDocument(docId: Long): Flow<List<UploadJobEntity>>
    @Query("SELECT * FROM upload_jobs WHERE status IN (:statuses)") suspend fun withStatus(statuses: List<UploadStatus>): List<UploadJobEntity>

    @Transaction
    @Query("SELECT * FROM upload_jobs ORDER BY CASE WHEN status = 'ARCHIVED' THEN 1 ELSE 0 END, updatedAt DESC")
    fun observeAllWithDocument(): Flow<List<JobWithDocument>>

    @Query("SELECT COUNT(DISTINCT documentId) FROM upload_jobs WHERE status NOT IN ('ARCHIVED', 'LOCAL_SAVED')")
    fun observePendingCount(): Flow<Int>

    /**
     * Atomares Beanspruchen: nur wer die Zeile tatsächlich ändert, darf hochladen.
     * Verhindert parallele Uploads desselben Jobs.
     */
    @Query(
        "UPDATE upload_jobs SET status = 'UPLOADING', claimedAt = :now, updatedAt = :now, progress = 0 " +
            "WHERE id = :id AND status IN ('READY', 'FAILED', 'WAITING_FOR_CONNECTION')"
    )
    suspend fun claim(id: Long, now: Long): Int

    @Query("UPDATE upload_jobs SET progress = :progress, updatedAt = :now WHERE id = :id")
    suspend fun setProgress(id: Long, progress: Float, now: Long = System.currentTimeMillis())

    @Query("UPDATE upload_jobs SET status = :to, updatedAt = :now WHERE status IN (:from)")
    suspend fun moveAll(from: List<UploadStatus>, to: UploadStatus, now: Long = System.currentTimeMillis())
}

@Dao
interface ProfileDao {
    @Upsert suspend fun upsertPaperless(p: PaperlessProfileEntity): Long
    @Delete suspend fun deletePaperless(p: PaperlessProfileEntity)
    @Query("SELECT * FROM paperless_profiles ORDER BY name") fun observePaperless(): Flow<List<PaperlessProfileEntity>>
    @Query("SELECT * FROM paperless_profiles ORDER BY name") suspend fun paperless(): List<PaperlessProfileEntity>
    @Query("SELECT * FROM paperless_profiles WHERE id = :id") suspend fun paperless(id: Long): PaperlessProfileEntity?

    @Upsert suspend fun upsertNas(p: NasProfileEntity): Long
    @Delete suspend fun deleteNas(p: NasProfileEntity)
    @Query("SELECT * FROM nas_profiles ORDER BY name") fun observeNas(): Flow<List<NasProfileEntity>>
    @Query("SELECT * FROM nas_profiles ORDER BY name") suspend fun nas(): List<NasProfileEntity>
    @Query("SELECT * FROM nas_profiles WHERE id = :id") suspend fun nas(id: Long): NasProfileEntity?
}

@Dao
interface PaperlessMetaDao {
    @Query("SELECT * FROM paperless_meta WHERE profileId = :profileId AND kind = :kind ORDER BY name COLLATE NOCASE")
    fun observe(profileId: Long, kind: MetaKind): Flow<List<PaperlessMetaEntity>>
    @Query("SELECT * FROM paperless_meta WHERE profileId = :profileId")
    suspend fun forProfile(profileId: Long): List<PaperlessMetaEntity>
    @Query("DELETE FROM paperless_meta WHERE profileId = :profileId") suspend fun clear(profileId: Long)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertAll(items: List<PaperlessMetaEntity>)

    @Transaction
    suspend fun replace(profileId: Long, items: List<PaperlessMetaEntity>) {
        clear(profileId)
        insertAll(items)
    }
}

@Dao
interface RuleDao {
    @Query("SELECT * FROM rules ORDER BY position") fun observe(): Flow<List<RuleEntity>>
    @Query("SELECT * FROM rules ORDER BY position") suspend fun all(): List<RuleEntity>
    @Upsert suspend fun upsert(r: RuleEntity)
    @Query("DELETE FROM rules WHERE id = :id") suspend fun delete(id: String)
}
