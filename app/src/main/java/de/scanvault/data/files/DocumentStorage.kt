package de.scanvault.data.files

import android.content.Context
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

/**
 * App-interner Dokumentenspeicher unter filesDir/documents (nicht für andere Apps lesbar,
 * nicht im Backup). Struktur: documents/<docId>/pages/<uuid>.jpg und documents/<docId>/out/<name>.pdf
 */
class DocumentStorage(context: Context) {
    val root: File = File(context.filesDir, "documents").apply { mkdirs() }
    val cache: File = File(context.cacheDir, "work").apply { mkdirs() }
    private val shareDir: File = File(context.cacheDir, "share").apply { mkdirs() }

    fun docDir(docId: Long) = File(root, docId.toString()).apply { mkdirs() }
    fun pagesDir(docId: Long) = File(docDir(docId), "pages").apply { mkdirs() }
    fun outDir(docId: Long) = File(docDir(docId), "out").apply { mkdirs() }

    fun newPageFile(docId: Long, ext: String = "jpg") = File(pagesDir(docId), "${UUID.randomUUID()}.$ext")

    fun savePage(docId: Long, input: InputStream): File {
        val f = newPageFile(docId)
        val tmp = File(f.parentFile, f.name + ".tmp")
        input.use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
        check(tmp.renameTo(f)) { "Seite konnte nicht gespeichert werden" }
        return f
    }

    fun pdfFile(docId: Long, fileName: String) = File(outDir(docId), fileName)

    /** Kopie mit dem gewünschten Namen für Teilen/Export (FileProvider). */
    fun shareCopy(source: File, fileName: String): File {
        shareDir.listFiles()?.forEach { it.delete() }
        return File(shareDir, fileName).also { source.copyTo(it, overwrite = true) }
    }

    fun deleteDocument(docId: Long) {
        File(root, docId.toString()).deleteRecursively()
    }

    /** Löscht nur erzeugte PDFs, Originalseiten bleiben (für "nach Upload aufräumen" nutzen wir deleteDocument). */
    fun deleteOutputs(docId: Long) = File(docDir(docId), "out").deleteRecursively()

    fun usageBytes(): Long = root.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    fun clearCache() {
        cache.deleteRecursively(); cache.mkdirs()
        shareDir.deleteRecursively(); shareDir.mkdirs()
    }

    companion object {
        fun sha256(file: File): String = digest(file, "SHA-256")
        fun md5(file: File): String = digest(file, "MD5")

        private fun digest(file: File, algo: String): String {
            val md = MessageDigest.getInstance(algo)
            file.inputStream().use { inp ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
