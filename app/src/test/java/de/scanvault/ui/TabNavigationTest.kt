package de.scanvault.ui

import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TabNavigationTest {

    private fun controller(): NavHostController = NavHostController(ApplicationProvider.getApplicationContext()).apply {
        navigatorProvider.addNavigator(ComposeNavigator())
        graph = createGraph(startDestination = Routes.HOME) {
            composable(Routes.HOME) {}
            composable(Routes.DOCS) {}
            composable(Routes.UPLOADS) {}
            composable(Routes.SETTINGS) {}
        }
    }

    private val NavHostController.route get() = currentBackStackEntry?.destination?.route

    @Test fun homeTabWorksAfterAllFromHome() {
        val nav = controller()
        nav.navigate(Routes.DOCS)          // „Alle“ auf der Startseite (alter Weg)
        nav.navigateToTab(Routes.HOME)
        assertEquals(Routes.HOME, nav.route)
    }

    @Test fun homeTabWorksAfterAllViaTabHelper() {
        val nav = controller()
        nav.navigateToTab(Routes.DOCS)
        nav.navigateToTab(Routes.HOME)
        assertEquals(Routes.HOME, nav.route)
        nav.navigateToTab(Routes.UPLOADS)
        nav.navigateToTab(Routes.DOCS)
        nav.navigateToTab(Routes.HOME)
        assertEquals(Routes.HOME, nav.route)
    }

    @Test fun switchingBetweenTabs() {
        val nav = controller()
        nav.navigateToTab(Routes.SETTINGS)
        assertEquals(Routes.SETTINGS, nav.route)
        nav.navigateToTab(Routes.DOCS)
        assertEquals(Routes.DOCS, nav.route)
        nav.navigateToTab(Routes.UPLOADS)
        assertEquals(Routes.UPLOADS, nav.route)
        nav.navigateToTab(Routes.HOME)
        assertEquals(Routes.HOME, nav.route)
    }
}
