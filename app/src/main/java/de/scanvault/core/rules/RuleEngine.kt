package de.scanvault.core.rules

import de.scanvault.core.model.DocType
import kotlinx.serialization.Serializable

@Serializable
enum class RuleField(val label: String) { TYPE("Dokumententyp"), SENDER("Absender"), KEYWORD("Schlüsselwort im Text") }

@Serializable
data class RuleCondition(val field: RuleField, val value: String)

@Serializable
data class RuleActions(
    val paperlessProfileIds: List<Long> = emptyList(),
    val nasProfileIds: List<Long> = emptyList(),
    val paperlessTags: List<String> = emptyList(),
    val paperlessDocumentType: String? = null,
    val paperlessCorrespondent: String? = null,
    val nasPathTemplate: String? = null,
)

@Serializable
data class Rule(
    val id: String,
    val name: String,
    val enabled: Boolean = true,
    /** true = alle Bedingungen müssen zutreffen, false = mindestens eine. */
    val matchAll: Boolean = true,
    val conditions: List<RuleCondition>,
    val actions: RuleActions,
)

data class RuleFacts(val docType: DocType, val sender: String?, val text: String)

/** Zusammengeführtes Ergebnis aller zutreffenden Regeln. */
data class RuleOutcome(
    val matchedRuleIds: List<String> = emptyList(),
    val paperlessProfileIds: Set<Long> = emptySet(),
    val nasProfileIds: Set<Long> = emptySet(),
    val paperlessTags: Set<String> = emptySet(),
    val paperlessDocumentType: String? = null,
    val paperlessCorrespondent: String? = null,
    /** Pfadvorlage pro NAS-Profil (spätere Regel überschreibt frühere). */
    val nasPathTemplates: Map<Long, String> = emptyMap(),
)

object RuleEngine {

    fun matches(rule: Rule, facts: RuleFacts): Boolean {
        if (!rule.enabled || rule.conditions.isEmpty()) return false
        val results = rule.conditions.map { matches(it, facts) }
        return if (rule.matchAll) results.all { it } else results.any { it }
    }

    private fun matches(c: RuleCondition, f: RuleFacts): Boolean {
        val v = c.value.trim()
        if (v.isEmpty()) return false
        return when (c.field) {
            RuleField.TYPE -> f.docType.name.equals(v, true) || f.docType.label.equals(v, true)
            RuleField.SENDER -> f.sender?.contains(v, ignoreCase = true) == true
            RuleField.KEYWORD -> f.text.contains(v, ignoreCase = true)
        }
    }

    /** Wertet Regeln in Listenreihenfolge aus; Ziele und Tags werden vereinigt, Einzelwerte überschreibt die spätere Regel. */
    fun evaluate(rules: List<Rule>, facts: RuleFacts): RuleOutcome =
        rules.filter { matches(it, facts) }.fold(RuleOutcome()) { acc, r ->
            val a = r.actions
            acc.copy(
                matchedRuleIds = acc.matchedRuleIds + r.id,
                paperlessProfileIds = acc.paperlessProfileIds + a.paperlessProfileIds,
                nasProfileIds = acc.nasProfileIds + a.nasProfileIds,
                paperlessTags = acc.paperlessTags + a.paperlessTags.map { it.trim() }.filter { it.isNotEmpty() },
                paperlessDocumentType = a.paperlessDocumentType?.takeIf { it.isNotBlank() } ?: acc.paperlessDocumentType,
                paperlessCorrespondent = a.paperlessCorrespondent?.takeIf { it.isNotBlank() } ?: acc.paperlessCorrespondent,
                nasPathTemplates = acc.nasPathTemplates + a.nasProfileIds
                    .filter { a.nasPathTemplate != null }
                    .associateWith { a.nasPathTemplate!! },
            )
        }
}
