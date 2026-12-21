package de.scanvault.core.model

import kotlinx.serialization.Serializable

/** Dokumententypen. [label] für die Anzeige, [fileToken] für Dateinamen, [folder] für dynamische NAS-Pfade. */
@Serializable
enum class DocType(val label: String, val fileToken: String, val folder: String) {
    RECHNUNG("Rechnung", "Rechnung", "Rechnungen"),
    KASSENBELEG("Kassenbeleg", "Kassenbeleg", "Kassenbelege"),
    VERTRAG("Vertrag", "Vertrag", "Vertraege"),
    VERSICHERUNG("Versicherung", "Versicherung", "Versicherungen"),
    KONTOAUSZUG("Kontoauszug", "Kontoauszug", "Kontoauszuege"),
    BEHOERDE("Behördenschreiben", "Behoerde", "Behoerden"),
    STEUER("Steuerunterlagen", "Steuer", "Steuern"),
    LIEFERSCHEIN("Lieferschein", "Lieferschein", "Lieferscheine"),
    GARANTIE("Garantie", "Garantie", "Garantien"),
    MEDIZIN("Medizinische Unterlagen", "Medizin", "Medizin"),
    SONSTIGES("Sonstiges", "Dokument", "Sonstiges");
}

/**
 * Status eines Upload-Jobs (ein Dokument × ein Ziel).
 * [severity]: höher = "schlechter"; daraus wird der Gesamtstatus eines Dokuments gebildet.
 */
enum class UploadStatus(val label: String, val severity: Int, val terminal: Boolean) {
    ARCHIVED("Erfolgreich archiviert", 0, true),
    PROCESSING("Wird von Paperless verarbeitet", 3, false),
    UPLOADING("Upload läuft", 4, false),
    READY("Bereit zum Upload", 5, false),
    WAITING_FOR_CONNECTION("Wartet auf Verbindung", 6, false),
    LOCAL_SAVED("Lokal gespeichert", 1, false),
    FAILED("Upload fehlgeschlagen", 8, false),
    MANUAL_REVIEW("Manuelle Prüfung erforderlich", 9, false);

    companion object {
        /** Gesamtstatus aus allen Ziel-Jobs; ohne Jobs gilt das Dokument als lokal gespeichert. */
        fun aggregate(statuses: Collection<UploadStatus>): UploadStatus =
            statuses.maxByOrNull { it.severity } ?: LOCAL_SAVED

        val PENDING = setOf(WAITING_FOR_CONNECTION, READY, UPLOADING, PROCESSING, FAILED)
    }
}

enum class TargetType(val label: String, val defaultPort: Int) {
    PAPERLESS("Paperless-ngx", 8000),
    SMB("SMB 2/3", 445),
    SFTP("SFTP", 22),
    FTPS("FTPS (explizit TLS)", 21),
    FTP("FTP (unverschlüsselt)", 21);

    val isNas: Boolean get() = this != PAPERLESS
}
