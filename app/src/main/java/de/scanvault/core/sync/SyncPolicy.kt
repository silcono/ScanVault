package de.scanvault.core.sync

import kotlin.math.min

/** Netzwerkmodus für automatische Synchronisierung. */
enum class NetworkMode(val label: String) {
    HOME_ONLY("Nur im Heimnetzwerk (WLAN/LAN ohne VPN, Server erreichbar)"),
    ANY_WIFI("Über jedes WLAN (Server erreichbar)"),
}

data class SyncPolicy(
    val networkMode: NetworkMode = NetworkMode.HOME_ONLY,
    val allowVpn: Boolean = true,
    val allowMobile: Boolean = false,
    val requireCharging: Boolean = false,
    val manualOnly: Boolean = false,
)

/** Momentaufnahme der Netzwerk-/Ladesituation (aus ConnectivityManager/BatteryManager). */
data class NetworkState(
    val connected: Boolean,
    val wifi: Boolean = false,
    val ethernet: Boolean = false,
    val vpn: Boolean = false,
    val cellular: Boolean = false,
    val charging: Boolean = false,
)

sealed interface PolicyDecision {
    data object Allowed : PolicyDecision
    data class Blocked(val reason: String) : PolicyDecision
}

/**
 * Entscheidet, ob grundsätzlich synchronisiert werden darf. Die tatsächliche Erreichbarkeit
 * des Zielservers wird danach separat geprüft – ein beliebiges WLAN reicht nie aus.
 */
object SyncPolicyEvaluator {
    fun evaluate(policy: SyncPolicy, state: NetworkState, manualTrigger: Boolean): PolicyDecision {
        if (!state.connected) return PolicyDecision.Blocked("Keine Netzwerkverbindung")
        // Manuell ausgelöst: Nutzer will jetzt – nur die Erreichbarkeit zählt.
        if (manualTrigger) return PolicyDecision.Allowed
        if (policy.manualOnly) return PolicyDecision.Blocked("Nur manuelle Synchronisierung eingestellt")
        if (policy.requireCharging && !state.charging) return PolicyDecision.Blocked("Wartet auf Ladevorgang")

        val local = state.wifi || state.ethernet
        if (state.vpn) {
            if (!policy.allowVpn) return PolicyDecision.Blocked("VPN-Synchronisierung deaktiviert")
            if (state.cellular && !local && !policy.allowMobile) return PolicyDecision.Blocked("Mobile Daten nicht erlaubt")
            return PolicyDecision.Allowed
        }
        if (local) return PolicyDecision.Allowed // HOME_ONLY: Heimnetz wird über Erreichbarkeit der lokalen Adresse bestätigt
        if (state.cellular) {
            return if (policy.allowMobile && policy.networkMode != NetworkMode.HOME_ONLY) PolicyDecision.Allowed
            else PolicyDecision.Blocked("Mobile Daten nicht erlaubt")
        }
        return PolicyDecision.Blocked("Kein passendes Netzwerk")
    }
}

/** Exponentielle Wartezeit zwischen Fehlversuchen: 1, 2, 4 … Minuten, gedeckelt. */
object Backoff {
    const val BASE_MS = 60_000L
    const val MAX_MS = 6 * 60 * 60_000L

    fun delayMs(attempts: Int): Long {
        if (attempts <= 0) return 0
        val exp = min(attempts - 1, 20)
        return min(BASE_MS shl exp, MAX_MS)
    }
}
