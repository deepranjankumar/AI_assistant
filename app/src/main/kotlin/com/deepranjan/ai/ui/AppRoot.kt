package com.deepranjan.ai.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.outlined.ListAlt
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.deepranjan.ai.ui.screens.AssistantScreen
import com.deepranjan.ai.ui.screens.DashboardScreen
import com.deepranjan.ai.ui.screens.GoalsScreen
import com.deepranjan.ai.ui.screens.MeetingDetailScreen
import com.deepranjan.ai.ui.screens.MeetingsScreen
import com.deepranjan.ai.ui.screens.MemoryScreen
import com.deepranjan.ai.ui.screens.ModelsScreen
import com.deepranjan.ai.ui.screens.OnboardingScreen
import com.deepranjan.ai.ui.screens.PlannerScreen
import com.deepranjan.ai.ui.screens.ProjectsScreen
import com.deepranjan.ai.ui.screens.ReportDetailScreen
import com.deepranjan.ai.ui.screens.ReportsScreen
import com.deepranjan.ai.ui.screens.ReviewScreen
import com.deepranjan.ai.ui.screens.SettingsScreen
import com.deepranjan.ai.ui.screens.TasksScreen
import com.deepranjan.ai.ui.theme.Accent
import kotlinx.coroutines.launch

data class Section(val route: String, val title: String, val icon: ImageVector)

/** The ten sections of the app, in the order they appear in the menu. */
val Sections = listOf(
    Section("dashboard", "Dashboard", Icons.Outlined.Dashboard),
    Section("assistant", "AI Assistant", Icons.AutoMirrored.Outlined.Chat),
    Section("planner", "Daily Planner", Icons.Outlined.CalendarToday),
    Section("tasks", "Tasks", Icons.Outlined.CheckCircle),
    Section("meetings", "Meetings", Icons.Outlined.Groups),
    Section("memory", "Memory", Icons.Outlined.Psychology),
    Section("projects", "Projects", Icons.Outlined.Folder),
    Section("reports", "Reports", Icons.AutoMirrored.Outlined.ListAlt),
    Section("goals", "Goals", Icons.Outlined.Flag),
    Section("settings", "Settings", Icons.Outlined.Settings)
)

fun NavHostController.go(route: String) = navigate(route) {
    popUpTo(graph.startDestinationId) { saveState = true }
    launchSingleTop = true
    restoreState = true
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot(vm: AppViewModel, requestedRoute: String?, onRouteConsumed: () -> Unit) {
    val settings by vm.settings.collectAsState()
    val recording by vm.recording.collectAsState()
    val nav = rememberNavController()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    val entry by nav.currentBackStackEntryAsState()
    val current = entry?.destination?.route ?: "dashboard"

    LaunchedEffect(Unit) { vm.messages.collect { snack.showSnackbar(it) } }
    LaunchedEffect(requestedRoute) {
        if (requestedRoute != null) { runCatching { nav.navigate(requestedRoute) { launchSingleTop = true } }; onRouteConsumed() }
    }

    if (!settings.onboarded) { OnboardingScreen(vm); return }

    val top = Sections.firstOrNull { current.startsWith(it.route) }
    val title = when {
        current.startsWith("meeting/") -> "Meeting"
        current.startsWith("report/") -> "Report"
        current == "models" -> "AI models"
        current == "review" -> "Evening review"
        else -> top?.title ?: "Deepranjan AI"
    }
    val isRoot = Sections.any { it.route == current }

    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            ModalDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp)) {
                    Text("DEEPRANJAN AI", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
                    Sections.forEach { s ->
                        NavigationDrawerItem(
                            label = { Text(s.title) }, icon = { Icon(s.icon, null) }, selected = current == s.route,
                            onClick = { nav.go(s.route); scope.launch { drawer.close() } }, modifier = Modifier.padding(vertical = 2.dp).testTag("drawer-${s.route}"))
                    }
                    Spacer(Modifier.height(12.dp))
                    Muted("Private and offline. Nothing you save leaves this phone.", Modifier.padding(16.dp))
                }
            }
        }
    ) {
        Scaffold(
            topBar = {
                Column {
                    TopAppBar(
                        title = { Text(title) },
                        navigationIcon = {
                            if (isRoot) IconButton(onClick = { scope.launch { drawer.open() } }, modifier = Modifier.testTag("menu")) { Icon(Icons.Outlined.Menu, "Menu") }
                            else IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
                    )
                    // Always visible while the microphone is recording a meeting, on every screen.
                    if (recording.recording) {
                        Row(Modifier.fillMaxWidth().background(Accent).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Dot(androidx.compose.ui.graphics.Color.White, 10)
                            Spacer(Modifier.width(10.dp))
                            Text("RECORDING  %d:%02d".format(recording.seconds / 60, recording.seconds % 60), color = androidx.compose.ui.graphics.Color.White,
                                style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                            androidx.compose.material3.TextButton(onClick = { vm.stopRecording() }) { Text("STOP", color = androidx.compose.ui.graphics.Color.White) }
                        }
                    }
                }
            },
            bottomBar = {
                if (isRoot) NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Sections.take(5).forEach { s ->
                        NavigationBarItem(selected = current == s.route, onClick = { nav.go(s.route) }, icon = { Icon(s.icon, s.title) },
                            label = { Text(s.title.removePrefix("AI ").removePrefix("Daily "), maxLines = 1) })
                    }
                }
            },
            snackbarHost = { SnackbarHost(snack) },
            containerColor = MaterialTheme.colorScheme.background
        ) { pad ->
            Box(Modifier.fillMaxSize().padding(pad)) {
                NavHost(nav, startDestination = "dashboard") {
                    composable("dashboard") { Tagged("dashboard") { DashboardScreen(vm, nav) } }
                    composable("assistant") { Tagged("assistant") { AssistantScreen(vm, nav) } }
                    composable("planner") { Tagged("planner") { PlannerScreen(vm) } }
                    composable("tasks") { Tagged("tasks") { TasksScreen(vm) } }
                    composable("meetings") { Tagged("meetings") { MeetingsScreen(vm, nav) } }
                    composable("meeting/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) { e ->
                        MeetingDetailScreen(vm, e.arguments?.getLong("id") ?: 0)
                    }
                    composable("memory") { Tagged("memory") { MemoryScreen(vm) } }
                    composable("projects") { Tagged("projects") { ProjectsScreen(vm) } }
                    composable("reports") { Tagged("reports") { ReportsScreen(vm, nav) } }
                    composable("report/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) { e ->
                        ReportDetailScreen(vm, e.arguments?.getLong("id") ?: 0)
                    }
                    composable("goals") { Tagged("goals") { GoalsScreen(vm) } }
                    composable("settings") { Tagged("settings") { SettingsScreen(vm, nav) } }
                    composable("models") { Tagged("models") { ModelsScreen(vm) } }
                    composable("review") { Tagged("review") { ReviewScreen(vm, nav) } }
                }
            }
        }
    }
}

/** Marks which screen is showing, so the on-device acceptance run can confirm each one really opened. */
@Composable
private fun Tagged(route: String, content: @Composable () -> Unit) = Box(Modifier.fillMaxSize().testTag("screen-$route")) { content() }
