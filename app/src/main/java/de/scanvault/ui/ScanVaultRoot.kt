package de.scanvault.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import de.scanvault.AppContainer
import de.scanvault.R
import de.scanvault.ui.documents.DocumentsScreen
import de.scanvault.ui.editor.CropScreen
import de.scanvault.ui.editor.EditorScreen
import de.scanvault.ui.home.HomeScreen
import de.scanvault.ui.settings.NasProfileEditScreen
import de.scanvault.ui.settings.PaperlessProfileEditScreen
import de.scanvault.ui.settings.RuleEditScreen
import de.scanvault.ui.settings.SettingsDetailScreen
import de.scanvault.ui.settings.SettingsScreen
import de.scanvault.ui.uploads.UploadsScreen
import de.scanvault.ui.viewer.ViewerScreen

object Routes {
    const val HOME = "home"
    const val DOCS = "docs"
    const val UPLOADS = "uploads"
    const val SETTINGS = "settings"
    fun editor(id: Long) = "editor/$id"
    fun crop(pageId: Long) = "crop/$pageId"
    fun viewer(id: Long) = "viewer/$id"
    fun settingsDetail(section: String) = "settings/$section"
    fun paperless(id: Long) = "paperless/$id"
    fun nas(id: Long) = "nas/$id"
    fun rule(id: String) = "rule/$id"
}

/** Wechsel zu einem Haupt-Tab (Tableiste und Kurzwege von der Startseite). */
internal fun NavHostController.navigateToTab(route: String) {
    // Start ist die Wurzel: einfach dorthin zurück. Ein navigate(HOME) mit restoreState
    // würde den zuvor gesicherten Stapel (z. B. „Dokumente“) wiederherstellen.
    if (route == Routes.HOME) {
        if (!popBackStack(Routes.HOME, inclusive = false)) navigate(Routes.HOME) { launchSingleTop = true }
        return
    }
    navigate(route) {
        popUpTo(Routes.HOME) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

private data class Tab(val route: String, val label: Int, val icon: androidx.compose.ui.graphics.vector.ImageVector)

@Composable
fun ScanVaultRoot(container: AppContainer, startOnUploads: Boolean, pendingShared: List<android.net.Uri>, onSharedConsumed: () -> Unit) {
    val nav = rememberNavController()
    val pending by container.db.jobs().observePendingCount().collectAsState(initial = 0)
    val tabs = remember {
        listOf(
            Tab(Routes.HOME, R.string.nav_home, Icons.Filled.Home),
            Tab(Routes.DOCS, R.string.nav_documents, Icons.AutoMirrored.Filled.List),
            Tab(Routes.UPLOADS, R.string.nav_uploads, Icons.Filled.Refresh),
            Tab(Routes.SETTINGS, R.string.nav_settings, Icons.Filled.Settings),
        )
    }
    val backStack by nav.currentBackStackEntryAsState()
    val current = backStack?.destination?.route
    val scan = rememberScanActions(container) { id -> nav.navigate(Routes.editor(id)) }

    // Benachrichtigungen (Android 13+) einmalig anfragen
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(
                container.context, Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        if (startOnUploads) nav.navigateToTab(Routes.UPLOADS)
    }
    // Über das Teilen-Menü empfangene Dateien importieren
    LaunchedEffect(pendingShared) {
        if (pendingShared.isNotEmpty()) {
            val result = importUris(container, pendingShared)
            onSharedConsumed()
            result.message()?.let { android.widget.Toast.makeText(container.context, it, android.widget.Toast.LENGTH_LONG).show() }
            when {
                result.ids.size == 1 -> nav.navigate(Routes.editor(result.ids.first()))
                result.ids.isNotEmpty() -> nav.navigateToTab(Routes.DOCS)
            }
        }
    }

    Scaffold(
        bottomBar = {
            if (current in tabs.map { it.route }) {
                NavigationBar {
                    tabs.forEach { t ->
                        NavigationBarItem(
                            selected = current == t.route,
                            onClick = { nav.navigateToTab(t.route) },
                            icon = {
                                if (t.route == Routes.UPLOADS && pending > 0) {
                                    BadgedBox(badge = { Badge { Text("$pending") } }) { Icon(t.icon, null) }
                                } else Icon(t.icon, null)
                            },
                            label = { Text(stringResource(t.label)) },
                        )
                    }
                }
            }
        },
    ) { pad ->
        AppNavHost(nav, container, scan, Modifier.padding(pad))
    }
}

@Composable
private fun AppNavHost(nav: NavHostController, c: AppContainer, scan: ScanActions, modifier: Modifier) {
    NavHost(nav, startDestination = Routes.HOME, modifier = modifier) {
        composable(Routes.HOME) {
            HomeScreen(c, scan, onOpen = { nav.navigate(Routes.editor(it)) }, onUploads = { nav.navigateToTab(Routes.UPLOADS) }, onAll = { nav.navigateToTab(Routes.DOCS) })
        }
        composable(Routes.DOCS) { DocumentsScreen(c, onOpen = { nav.navigate(Routes.editor(it)) }, onView = { nav.navigate(Routes.viewer(it)) }) }
        composable(Routes.UPLOADS) { UploadsScreen(c, onOpen = { nav.navigate(Routes.editor(it)) }) }
        composable(Routes.SETTINGS) { SettingsScreen(c, onSection = { nav.navigate(Routes.settingsDetail(it)) }) }
        composable("editor/{id}", listOf(navArgument("id") { type = NavType.LongType })) { e ->
            EditorScreen(
                c, e.arguments!!.getLong("id"), scan,
                onBack = { nav.popBackStack() },
                onCrop = { nav.navigate(Routes.crop(it)) },
                onView = { nav.navigate(Routes.viewer(it)) },
                onOpenOther = { nav.navigate(Routes.editor(it)) { popUpTo(Routes.HOME) } },
                onSaved = { if (!nav.popBackStack(Routes.HOME, inclusive = false)) nav.navigate(Routes.HOME) { launchSingleTop = true } },
            )
        }
        composable("crop/{id}", listOf(navArgument("id") { type = NavType.LongType })) { e ->
            CropScreen(c, e.arguments!!.getLong("id"), onDone = { nav.popBackStack() })
        }
        composable("viewer/{id}", listOf(navArgument("id") { type = NavType.LongType })) { e ->
            ViewerScreen(c, e.arguments!!.getLong("id"), onBack = { nav.popBackStack() }, onEdit = { nav.navigate(Routes.editor(it)) })
        }
        composable("settings/{section}") { e ->
            SettingsDetailScreen(
                c, e.arguments!!.getString("section")!!, onBack = { nav.popBackStack() },
                onPaperless = { nav.navigate(Routes.paperless(it)) }, onNas = { nav.navigate(Routes.nas(it)) }, onRule = { nav.navigate(Routes.rule(it)) },
            )
        }
        composable("paperless/{id}", listOf(navArgument("id") { type = NavType.LongType })) { e ->
            PaperlessProfileEditScreen(c, e.arguments!!.getLong("id"), onBack = { nav.popBackStack() })
        }
        composable("nas/{id}", listOf(navArgument("id") { type = NavType.LongType })) { e ->
            NasProfileEditScreen(c, e.arguments!!.getLong("id"), onBack = { nav.popBackStack() })
        }
        composable("rule/{id}") { e -> RuleEditScreen(c, e.arguments!!.getString("id")!!, onBack = { nav.popBackStack() }) }
    }
}
