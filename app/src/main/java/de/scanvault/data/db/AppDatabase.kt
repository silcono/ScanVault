package de.scanvault.data.db

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import java.time.LocalDate

class Converters {
    @TypeConverter fun fromDate(d: LocalDate?): String? = d?.toString()
    @TypeConverter fun toDate(s: String?): LocalDate? = s?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
}

@Database(
    entities = [
        DocumentEntity::class, PageEntity::class, UploadJobEntity::class,
        PaperlessProfileEntity::class, NasProfileEntity::class, PaperlessMetaEntity::class, RuleEntity::class,
    ],
    version = 2,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2)], // 2: documents.sourceSha256
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun documents(): DocumentDao
    abstract fun pages(): PageDao
    abstract fun jobs(): UploadJobDao
    abstract fun profiles(): ProfileDao
    abstract fun meta(): PaperlessMetaDao
    abstract fun rules(): RuleDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "scanvault.db")
                // Spätere Schemaänderungen nur mit Migrationen – niemals destruktiv, sonst ginge die Warteschlange verloren.
                .build()
    }
}
