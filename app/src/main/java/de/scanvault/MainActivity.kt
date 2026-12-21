package de.scanvault

import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Box
import androidx.activity.compose.BackHandler
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import de.scanvault.data.settings.ThemeMode
import de.scanvault.ui.ScanVaultRoot
import de.scanvault.ui.theme.ScanVaultTheme
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {

    private val locked = mutableStateOf(false)
    private val shared = mutableStateOf<List<Uri>>(emptyList())
    private var backgroundSince = 0L
    private var firstStart = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val c = (application as ScanVaultApp).container
        handleShare(intent)
        val openUploads = intent?.getBooleanExtra(EXTRA_OPEN_UPLOADS, false) == true
        setContent {
            val settings by c.settings.flow.collectAsState(initial = null)
            ScanVaultTheme(settings?.theme ?: ThemeMode.SYSTEM) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    if (settings == null) return@Surface
                    // App bleibt unter der Sperre aufgebaut: laufende Scans/Stapel und Ergebnisse gehen beim Sperren nicht verloren.
                    Box(Modifier.fillMaxSize()) {
                        ScanVaultRoot(c, openUploads, shared.value) { shared.value = emptyList() }
                        if (locked.value) {
                            BackHandler { moveTaskToBack(true) }
                            Surface(
                                Modifier.fillMaxSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } },
                                color = MaterialTheme.colorScheme.background,
                            ) { LockScreen { authenticate() } }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    override fun onStart() {
        super.onStart()
        val c = (application as ScanVaultApp).container
        lifecycleScope.launch {
            val s = c.settings.current()
            val away = SystemClock.elapsedRealtime() - backgroundSince
            if (s.biometricLock && (firstStart || away > LOCK_AFTER_MS)) {
                locked.value = true
                authenticate()
            }
            firstStart = false
            // Beim Öffnen sofort prüfen, ob ausstehende Dokumente übertragen werden können
            c.requestSync(manual = false)
        }
    }

    override fun onStop() {
        super.onStop()
        backgroundSince = SystemClock.elapsedRealtime()
    }

    private fun authenticate() {
        val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { locked.value = false }
        })
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(getString(R.string.unlock_title))
            .setSubtitle(getString(R.string.unlock_subtitle))
            .setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL)
            .build()
        prompt.authenticate(info)
    }

    /** Dateien aus dem Android-Teilen-Menü übernehmen. */
    private fun handleShare(intent: Intent?) {
        intent ?: return
        val uris = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        if (uris.isNotEmpty()) shared.value = uris
    }

    companion object {
        const val EXTRA_OPEN_UPLOADS = "open_uploads"
        private const val LOCK_AFTER_MS = 30_000L
    }
}

@Composable
private fun LockScreen(onUnlock: () -> Unit) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Filled.Lock, null, tint = MaterialTheme.colorScheme.primary)
        Text("ScanVault ist gesperrt", style = MaterialTheme.typography.titleLarge)
        Button(onClick = onUnlock) { Text("Entsperren") }
    }
}
