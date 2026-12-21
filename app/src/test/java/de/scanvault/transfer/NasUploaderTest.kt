package de.scanvault.transfer

import de.scanvault.transfer.nas.NasClient
import de.scanvault.transfer.nas.NasUploader
import de.scanvault.transfer.nas.joinPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** Speicher-NAS, die Aufrufe protokolliert und gezielt Fehler erzeugen kann. */
private class RecordingNas : NasClient {
    val files = mutableMapOf<String, ByteArray>()
    val log = mutableListOf<String>()
    var truncateUpload = false
    var failRename = false
    override fun connect() = Unit
    override fun ensureDir(path: String) { log += "mkdir $path" }
    override fun exists(path: String) = files.containsKey(path)
    override fun size(path: String) = files[path]?.size?.toLong()
    override fun upload(local: File, remotePath: String, onProgress: (Float) -> Unit) {
        log += "put $remotePath"
        val bytes = local.readBytes()
        files[remotePath] = if (truncateUpload) bytes.copyOf(bytes.size / 2) else bytes
    }
    override fun rename(from: String, to: String) {
        if (failRename) throw IOException("Verbindung verloren")
        log += "mv $from $to"; files[to] = files.remove(from)!!
    }
    override fun delete(path: String) { files.remove(path) }
    override fun close() = Unit
}

class NasUploaderTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun pdf(size: Int = 1000) = tmp.newFile().apply { writeBytes(ByteArray(size) { it.toByte() }) }

    @Test fun `schreibt zuerst Punkt-part-Datei und benennt dann um`() {
        val nas = RecordingNas()
        var persisted: String? = null
        val r = NasUploader(nas).upload(pdf(), "Scans/Rechnungen", "a.pdf", null, { persisted = it }, {})
        assertEquals("Scans/Rechnungen/a.pdf", r.remotePath)
        assertEquals("Ziel wird vor dem Upload gespeichert", "Scans/Rechnungen/a.pdf", persisted)
        assertTrue(nas.log.contains("put Scans/Rechnungen/.a.pdf.part"))
        assertTrue(nas.log.contains("mv Scans/Rechnungen/.a.pdf.part Scans/Rechnungen/a.pdf"))
        assertFalse(nas.files.keys.any { it.endsWith(".part") })
    }

    @Test fun `ueberschreibt nie fremde Dateien`() {
        val nas = RecordingNas().apply { files["Scans/a.pdf"] = byteArrayOf(1); files["Scans/a_2.pdf"] = byteArrayOf(2) }
        val r = NasUploader(nas).upload(pdf(), "Scans", "a.pdf", null, {}, {})
        assertEquals("Scans/a_3.pdf", r.remotePath)
        assertEquals(1, nas.files["Scans/a.pdf"]!!.size)
    }

    @Test fun `unvollstaendige Uebertragung wird erkannt und Temp-Datei entfernt`() {
        val nas = RecordingNas().apply { truncateUpload = true }
        try {
            NasUploader(nas).upload(pdf(), "Scans", "a.pdf", null, {}, {})
            fail("Größenfehler erwartet")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("Größe"))
        }
        assertTrue(nas.files.isEmpty())
    }

    @Test fun `Wiederaufnahme erkennt bereits vollstaendig hochgeladene Datei`() {
        val local = pdf()
        val nas = RecordingNas().apply { failRename = true }
        var persisted: String? = null
        runCatching { NasUploader(nas).upload(local, "Scans", "a.pdf", null, { persisted = it }, {}) }
        // Abbruch nach dem Upload: Temp-Datei liegt vor, Ziel noch nicht. Zweiter Lauf mit gespeichertem Ziel:
        nas.failRename = false
        val r = NasUploader(nas).upload(local, "Scans", "a.pdf", persisted, {}, {})
        assertEquals("Scans/a.pdf", r.remotePath)
        assertEquals(1, nas.files.size)

        // Dritter Lauf (z. B. Bestätigung ging verloren): kein zweiter Upload, kein a_2.pdf
        nas.log.clear()
        val again = NasUploader(nas).upload(local, "Scans", "a.pdf", persisted, {}, {})
        assertEquals("Scans/a.pdf", again.remotePath)
        assertFalse(nas.log.any { it.startsWith("put") })
        assertEquals(1, nas.files.size)
    }

    @Test fun `joinPath behaelt absolute Pfade und verwirft Punkte`() {
        assertEquals("/volume1/Dokumente/Rechnungen/2026", joinPath("/volume1/Dokumente/", "Rechnungen/2026"))
        assertEquals("Dokumente/Scans", joinPath("Dokumente", "", "Scans/"))
        assertEquals("a/b", joinPath("a/../b"))
        assertEquals("Freigabe/x", joinPath("Freigabe\\x"))
        assertEquals("", joinPath("", ""))
    }

    @Test fun `absolutes Zielverzeichnis bleibt absolut`() {
        val nas = RecordingNas()
        val r = NasUploader(nas).upload(pdf(), joinPath("/volume1/consume"), "a.pdf", null, {}, {})
        assertEquals("/volume1/consume/a.pdf", r.remotePath)
        assertTrue(nas.log.contains("put /volume1/consume/.a.pdf.part"))
    }
}
