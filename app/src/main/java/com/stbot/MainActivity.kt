package com.stbot

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.stbot.ui.FilesScreen
import com.stbot.ui.ItemScreen
import com.stbot.ui.RecorderScreen
import com.stbot.ui.SettingsScreen
import com.stbot.ui.theme.STBotTheme

class MainActivity : ComponentActivity() {

    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            STBotTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    AppNav(vm)
                }
            }
        }
    }
}

private data class Tab(val route: String, val label: String, val icon: @Composable () -> Unit)

@Composable
private fun AppNav(vm: MainViewModel) {
    val navController = rememberNavController()
    val items by vm.items.collectAsState()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route

    val tabs = listOf(
        Tab("recorder", "ضبط") { Icon(Icons.Filled.Mic, null) },
        Tab("files", "فایل‌ها") { Icon(Icons.Filled.LibraryMusic, null) },
        Tab("settings", "تنظیمات") { Icon(Icons.Filled.Settings, null) },
    )

    Scaffold(
        bottomBar = {
            if (currentRoute in tabs.map { it.route }) {
                NavigationBar {
                    tabs.forEach { tab ->
                        NavigationBarItem(
                            selected = currentRoute == tab.route,
                            onClick = {
                                navController.navigate(tab.route) {
                                    popUpTo(navController.graph.startDestinationId) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = tab.icon,
                            label = { Text(tab.label) }
                        )
                    }
                }
            }
        }
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = "recorder",
            modifier = Modifier.padding(padding)
        ) {
            composable("recorder") {
                RecorderScreen(
                    onOpenItem = { id -> navController.navigate("item/$id") },
                    recentItems = items
                )
            }
            composable("files") {
                FilesScreen(
                    vm = vm,
                    onOpenItem = { id -> navController.navigate("item/$id") }
                )
            }
            composable("settings") { SettingsScreen(vm) }
            composable("item/{id}") { entry ->
                val id = entry.arguments?.getString("id") ?: return@composable
                ItemScreen(
                    vm = vm,
                    itemId = id,
                    onBack = { navController.popBackStack() }
                )
            }
        }
    }
}
