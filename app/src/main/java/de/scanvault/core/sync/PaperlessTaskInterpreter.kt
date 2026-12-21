package de.scanvault.core.sync

/** Was ein Paperless-Task-Status für den Upload-Job bedeutet. */
sealed interface TaskOutcome {
    data object StillProcessing : TaskOutcome
    data class Archived(val documentId: Long?) : TaskOutcome
    /** Paperless meldet: Datei existiert bereits. Kein neuer Upload; Nutzer soll prüfen. */
    data class Duplicate(val message: String, val existingDocumentId: Long?) : TaskOutcome
    data class Failed(val message: String) : TaskOutcome
    data object Unknown : TaskOutcome
}

object PaperlessTaskInterpreter {
    private val DUPLICATE = Regex("""(?i)duplicate|already exists|existiert bereits""")
    private val DOC_ID = Regex("""#(\d+)""")

    /**
     * @param status Celery-Status: PENDING, STARTED, RETRY, SUCCESS, FAILURE, REVOKED
     * @param result Freitext von Paperless (z. B. "Success. New document id 42 created" oder Fehlermeldung)
     * @param relatedDocument Feld `related_document` der Task-API
     */
    fun interpret(status: String?, result: String?, relatedDocument: String?): TaskOutcome {
        val related = relatedDocument?.toLongOrNull()
        return when (status?.uppercase()) {
            null -> TaskOutcome.Unknown
            "PENDING", "STARTED", "RETRY", "RECEIVED" -> TaskOutcome.StillProcessing
            "SUCCESS" -> TaskOutcome.Archived(related ?: parseNewId(result))
            "FAILURE", "REVOKED" -> {
                val msg = result?.take(500) ?: "Verarbeitung in Paperless fehlgeschlagen"
                if (DUPLICATE.containsMatchIn(msg)) {
                    TaskOutcome.Duplicate(msg, related ?: DOC_ID.find(msg)?.groupValues?.get(1)?.toLongOrNull())
                } else TaskOutcome.Failed(msg)
            }
            else -> TaskOutcome.Unknown
        }
    }

    private fun parseNewId(result: String?): Long? =
        result?.let { Regex("""(?i)document id (\d+)""").find(it)?.groupValues?.get(1)?.toLongOrNull() }
}
