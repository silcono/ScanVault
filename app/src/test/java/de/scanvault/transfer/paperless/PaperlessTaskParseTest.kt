package de.scanvault.transfer.paperless

import de.scanvault.core.sync.PaperlessTaskInterpreter
import de.scanvault.core.sync.TaskOutcome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Task-Format API v9 (alt) und v10 (ab Paperless mit API-Version 10). */
class PaperlessTaskParseTest {
    private fun parse(json: String) = parseTask(Json.parseToJsonElement(json).jsonObject)
    private fun outcome(json: String) = parse(json).let { PaperlessTaskInterpreter.interpret(it.status, it.result, it.relatedDocument) }

    @Test fun v9Success() {
        val t = parse("""{"status":"SUCCESS","result":"Success. New document id 42 created","related_document":"42","task_file_name":"a.pdf"}""")
        assertEquals("42", t.relatedDocument); assertEquals("a.pdf", t.fileName)
        assertEquals(TaskOutcome.Archived(42), outcome("""{"status":"SUCCESS","related_document":"42"}"""))
    }

    @Test fun v10Success() {
        val j = """{"status":"success","result_data":{"document_id":57},"related_document_ids":[57],"input_data":{"filename":"b.pdf"}}"""
        assertEquals("b.pdf", parse(j).fileName)
        assertEquals(TaskOutcome.Archived(57), outcome(j))
    }

    @Test fun v10DuplicateAsResultIsNeverArchived() {
        val j = """{"status":"success","result_data":{"duplicate_of":12,"duplicate_in_trash":false},"related_document_ids":[12]}"""
        val o = outcome(j)
        assertTrue("war $o", o is TaskOutcome.Duplicate)
        assertEquals(12L, (o as TaskOutcome.Duplicate).existingDocumentId)
    }

    @Test fun v10StoppedIsFailure() {
        val o = outcome("""{"status":"success","result_data":{"reason":"Workflow hat den Import abgebrochen"},"related_document_ids":[]}""")
        assertEquals(TaskOutcome.Failed("Workflow hat den Import abgebrochen"), o)
    }

    @Test fun v10PendingAndFailure() {
        assertEquals(TaskOutcome.StillProcessing, outcome("""{"status":"pending","result_data":null,"related_document_ids":[]}"""))
        val f = outcome("""{"status":"failure","result_data":{"error_message":"PDF beschädigt"},"related_document_ids":[]}""")
        assertEquals(TaskOutcome.Failed("PDF beschädigt"), f)
        assertTrue(outcome("""{"status":"failure","result_data":null}""") is TaskOutcome.Failed)
    }
}
