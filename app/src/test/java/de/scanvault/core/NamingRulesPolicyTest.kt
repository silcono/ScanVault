package de.scanvault.core

import de.scanvault.core.model.DocType
import de.scanvault.core.model.UploadStatus
import de.scanvault.core.naming.FileNamer
import de.scanvault.core.naming.NamingFacts
import de.scanvault.core.naming.PathTemplate
import de.scanvault.core.rules.Rule
import de.scanvault.core.rules.RuleActions
import de.scanvault.core.rules.RuleCondition
import de.scanvault.core.rules.RuleEngine
import de.scanvault.core.rules.RuleFacts
import de.scanvault.core.rules.RuleField
import de.scanvault.core.sync.Backoff
import de.scanvault.core.sync.NetworkMode
import de.scanvault.core.sync.NetworkState
import de.scanvault.core.sync.PaperlessTaskInterpreter
import de.scanvault.core.sync.PolicyDecision
import de.scanvault.core.sync.SyncPolicy
import de.scanvault.core.sync.SyncPolicyEvaluator
import de.scanvault.core.sync.TaskOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class FileNamerTest {
    private val namer = FileNamer()
    private val facts = NamingFacts(
        documentDate = LocalDate.of(2026, 12, 17), scanDate = LocalDate.of(2026, 12, 18),
        sender = "Amazon", docType = DocType.RECHNUNG, invoiceNumber = "DE-123/45", counter = 7,
    )

    @Test fun `Standardvorlage`() =
        assertEquals("2026-12-17_Amazon_Rechnung.pdf", namer.fileName(FileNamer.DEFAULT_TEMPLATE, facts))

    @Test fun `fehlende Werte erzeugen keine doppelten Trenner`() =
        assertEquals("2026-12-17_Rechnung.pdf", namer.fileName("{Datum}_{Absender}_{Typ}", facts.copy(sender = null)))

    @Test fun `ohne Dokumentdatum wird Scandatum genutzt`() =
        assertEquals("2026-12-18_Amazon_Rechnung.pdf", namer.fileName(FileNamer.DEFAULT_TEMPLATE, facts.copy(documentDate = null)))

    @Test fun `unzulaessige Zeichen und Umlaute`() {
        assertEquals("DE-12345", namer.sanitize("DE-123/45"))
        assertEquals("Muell-und-Abfall", namer.sanitize("Müll & Abfall"))
        assertEquals("_CON", namer.sanitize("CON"))
        assertEquals("a-b", namer.sanitize("a:*?\"<>|-b"))
    }

    @Test fun `alle Platzhalter`() = assertEquals(
        "2026-12-Rechnungen-DE-12345-007-Privat-2026-12-18",
        namer.render("{Jahr}-{Monat}-{Typordner}-{Rechnungsnr}-{Nr}-{Text}-{Scandatum}", facts.copy(customText = "Privat")),
    )

    @Test fun `leere Vorlage ergibt trotzdem Namen`() =
        assertEquals("Scan_2026-12-18_007.pdf", namer.fileName("{Absender}", facts.copy(sender = null)))

    @Test fun `keine Ueberschreibung`() {
        val existing = setOf("a.pdf", "a_2.pdf")
        assertEquals("a_3.pdf", FileNamer.unique("a.pdf") { it in existing })
        assertEquals("b.pdf", FileNamer.unique("b.pdf") { it in existing })
    }

    @Test fun `dynamischer Pfad ohne Pfad-Ausbruch`() {
        assertEquals("Dokumente/Rechnungen/2026", PathTemplate.render("Dokumente/{Typordner}/{Jahr}/", facts))
        assertEquals("etc/Rechnungen", PathTemplate.render("../etc/{Typordner}", facts))
        assertEquals("Paperless/consume", PathTemplate.render("Paperless/consume/", facts))
    }
}

class RuleEngineTest {
    private val facts = RuleFacts(DocType.RECHNUNG, "Amazon", "Rechnung über Kabel")

    @Test fun `mehrere Regeln werden zusammengefuehrt`() {
        val rules = listOf(
            Rule("1", "Rechnungen", conditions = listOf(RuleCondition(RuleField.TYPE, "RECHNUNG")),
                actions = RuleActions(paperlessProfileIds = listOf(1), paperlessTags = listOf("Rechnung"))),
            Rule("2", "Amazon", conditions = listOf(RuleCondition(RuleField.SENDER, "amazon")),
                actions = RuleActions(nasProfileIds = listOf(5), nasPathTemplate = "Belege/{Jahr}", paperlessTags = listOf("Online"))),
            Rule("3", "Deaktiviert", enabled = false, conditions = listOf(RuleCondition(RuleField.KEYWORD, "kabel")),
                actions = RuleActions(paperlessTags = listOf("X"))),
        )
        val out = RuleEngine.evaluate(rules, facts)
        assertEquals(listOf("1", "2"), out.matchedRuleIds)
        assertEquals(setOf(1L), out.paperlessProfileIds)
        assertEquals(setOf(5L), out.nasProfileIds)
        assertEquals(setOf("Rechnung", "Online"), out.paperlessTags)
        assertEquals("Belege/{Jahr}", out.nasPathTemplates[5])
    }

    @Test fun `oder-Verknuepfung`() {
        val r = Rule("1", "x", matchAll = false, conditions = listOf(
            RuleCondition(RuleField.SENDER, "REWE"), RuleCondition(RuleField.KEYWORD, "Kabel")), actions = RuleActions())
        assertTrue(RuleEngine.matches(r, facts))
        assertFalse(RuleEngine.matches(r.copy(matchAll = true), facts))
    }
}

class SyncPolicyTest {
    private val home = SyncPolicy(NetworkMode.HOME_ONLY, allowVpn = false, allowMobile = false)

    @Test fun `offline blockiert immer`() =
        assertTrue(SyncPolicyEvaluator.evaluate(home, NetworkState(false), manualTrigger = true) is PolicyDecision.Blocked)

    @Test fun `WLAN erlaubt, mobil nicht`() {
        assertEquals(PolicyDecision.Allowed, SyncPolicyEvaluator.evaluate(home, NetworkState(true, wifi = true), false))
        assertTrue(SyncPolicyEvaluator.evaluate(home, NetworkState(true, cellular = true), false) is PolicyDecision.Blocked)
    }

    @Test fun `VPN nur wenn erlaubt`() {
        val vpnState = NetworkState(true, cellular = true, vpn = true)
        assertTrue(SyncPolicyEvaluator.evaluate(home, vpnState, false) is PolicyDecision.Blocked)
        assertTrue(SyncPolicyEvaluator.evaluate(home.copy(allowVpn = true), vpnState, false) is PolicyDecision.Blocked)
        assertEquals(PolicyDecision.Allowed, SyncPolicyEvaluator.evaluate(home.copy(allowVpn = true, allowMobile = true), vpnState, false))
        assertEquals(PolicyDecision.Allowed, SyncPolicyEvaluator.evaluate(home.copy(allowVpn = true), NetworkState(true, wifi = true, vpn = true), false))
    }

    @Test fun `Laden und manuell`() {
        val p = home.copy(requireCharging = true)
        assertTrue(SyncPolicyEvaluator.evaluate(p, NetworkState(true, wifi = true), false) is PolicyDecision.Blocked)
        assertEquals(PolicyDecision.Allowed, SyncPolicyEvaluator.evaluate(p, NetworkState(true, wifi = true, charging = true), false))
        assertTrue(SyncPolicyEvaluator.evaluate(home.copy(manualOnly = true), NetworkState(true, wifi = true), false) is PolicyDecision.Blocked)
        assertEquals(PolicyDecision.Allowed, SyncPolicyEvaluator.evaluate(home.copy(manualOnly = true), NetworkState(true, cellular = true), true))
    }

    @Test fun `Backoff exponentiell und gedeckelt`() {
        assertEquals(0L, Backoff.delayMs(0))
        assertEquals(60_000L, Backoff.delayMs(1))
        assertEquals(120_000L, Backoff.delayMs(2))
        assertEquals(480_000L, Backoff.delayMs(4))
        assertEquals(Backoff.MAX_MS, Backoff.delayMs(50))
    }

    @Test fun `Gesamtstatus nimmt schlechtesten Zustand`() {
        assertEquals(UploadStatus.LOCAL_SAVED, UploadStatus.aggregate(emptyList()))
        assertEquals(UploadStatus.FAILED, UploadStatus.aggregate(listOf(UploadStatus.ARCHIVED, UploadStatus.FAILED)))
        assertEquals(UploadStatus.ARCHIVED, UploadStatus.aggregate(listOf(UploadStatus.ARCHIVED, UploadStatus.ARCHIVED)))
        assertEquals(UploadStatus.PROCESSING, UploadStatus.aggregate(listOf(UploadStatus.ARCHIVED, UploadStatus.PROCESSING)))
    }

    @Test fun `Paperless-Task auswerten`() {
        assertEquals(TaskOutcome.StillProcessing, PaperlessTaskInterpreter.interpret("STARTED", null, null))
        assertEquals(TaskOutcome.Archived(42), PaperlessTaskInterpreter.interpret("SUCCESS", "Success. New document id 42 created", null))
        assertEquals(TaskOutcome.Archived(7), PaperlessTaskInterpreter.interpret("SUCCESS", null, "7"))
        val dup = PaperlessTaskInterpreter.interpret("FAILURE", "Not consuming x.pdf: It is a duplicate of Rechnung (#12)", null)
        assertEquals(TaskOutcome.Duplicate("Not consuming x.pdf: It is a duplicate of Rechnung (#12)", 12), dup)
        assertTrue(PaperlessTaskInterpreter.interpret("FAILURE", "OCR failed", null) is TaskOutcome.Failed)
    }
}
