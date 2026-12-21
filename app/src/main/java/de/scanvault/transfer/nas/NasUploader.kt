package de.scanvault.transfer.nas

import de.scanvault.core.naming.FileNamer
import java.io.File

data class NasUploadResult(val remotePath: String)

/**
 * Sicherer NAS-Upload:
 * 1. Endgültigen Namen festlegen (nie fremde Dateien überschreiben) und über [persistTarget] speichern,
 *    bevor ein Byte übertragen wird.
 * 2. In eine versteckte Temp-Datei `.<name>.part` schreiben (Paperless & Co. ignorieren Punkt-Dateien).
 * 3. Größe prüfen, dann umbenennen.
 * Nach einem Abbruch erkennt der nächste Lauf über den gespeicherten Zielpfad, ob die Datei schon vollständig da ist.
 */
class NasUploader(private val client: NasClient) {

    fun upload(
        local: File,
        dir: String,
        fileName: String,
        previousTarget: String?,
        persistTarget: (String) -> Unit,
        onProgress: (Float) -> Unit,
    ): NasUploadResult {
        val localSize = local.length()

        // Wiederaufnahme: Datei dieses Jobs liegt bereits vollständig am Ziel?
        if (previousTarget != null && client.size(previousTarget) == localSize) {
            cleanupTemp(previousTarget)
            return NasUploadResult(previousTarget)
        }

        client.ensureDir(dir)
        val target = if (previousTarget != null && !client.exists(previousTarget) && previousTarget.startsWith(prefix(dir))) {
            previousTarget
        } else {
            joinPath(dir, FileNamer.unique(fileName) { client.exists(joinPath(dir, it)) })
        }
        persistTarget(target)

        val temp = tempPath(target)
        client.delete(temp)
        client.upload(local, temp, onProgress)

        val uploaded = client.size(temp)
        if (uploaded != localSize) {
            client.delete(temp)
            throw java.io.IOException("Größe stimmt nicht (lokal $localSize, Ziel ${uploaded ?: "?"} Bytes)")
        }
        if (client.exists(target)) {
            // Zwischenzeitlich von anderer Seite angelegt → nicht überschreiben
            client.delete(temp)
            throw java.io.IOException("Zieldatei existiert bereits: $target")
        }
        client.rename(temp, target)
        if (client.size(target) != localSize) throw java.io.IOException("Datei nach dem Umbenennen nicht auffindbar")
        return NasUploadResult(target)
    }

    private fun prefix(dir: String) = if (dir.isEmpty()) "" else "$dir/"

    private fun cleanupTemp(target: String) = runCatching { client.delete(tempPath(target)) }

    companion object {
        fun tempPath(target: String): String {
            val slash = target.lastIndexOf('/')
            val dir = if (slash >= 0) target.substring(0, slash + 1) else ""
            return "$dir.${target.substring(slash + 1)}.part"
        }
    }
}
