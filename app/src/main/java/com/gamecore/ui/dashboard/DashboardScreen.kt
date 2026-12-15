package com.gamecore.ui.dashboard

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.gamecore.data.local.ManualClassificationStore
import com.gamecore.data.models.AppCategory
import com.gamecore.data.models.DetectedApp
import com.gamecore.domain.models.PerformanceMode
import com.gamecore.recognition.ForegroundAppTracker
import com.gamecore.recognition.InstalledAppScanner
import com.gamecore.ui.settings.RootShellScreen
import com.gamecore.ui.settings.ShizukuAccessScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class LibraryFilter(val title: String, val category: AppCategory?) {
    ALL("All", null),
    GAMES("Games", AppCategory.GAME),
    NORMAL("Normal", AppCategory.NORMAL),
    UNKNOWN("Unrecognized", AppCategory.UNRECOGNIZED)
}

@Composable
fun DashboardScreen() {
    val context = LocalContext.current
    val lifecycleOwner = context as? LifecycleOwner
    val scope = rememberCoroutineScope()
    val store = remember { ManualClassificationStore(context) }
    val scanner = remember { InstalledAppScanner(context) }
    val foregroundTracker = remember { ForegroundAppTracker(context) }

    var apps by remember { mutableStateOf<List<DetectedApp>>(emptyList()) }
    var selectedFilter by remember { mutableStateOf(LibraryFilter.ALL) }
    var libraryOpen by remember { mutableStateOf(false) }
    var rootShellOpen by remember { mutableStateOf(false) }
    var shizukuOpen by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var scanMessage by remember { mutableStateOf("Scan your launcher apps to build your library.") }
    var usageAccess by remember { mutableStateOf(false) }
    var foregroundPackage by remember { mutableStateOf<String?>(null) }
    var resumed by remember {
        mutableStateOf(lifecycleOwner?.lifecycle?.currentState == Lifecycle.State.RESUMED)
    }

    fun scanApps() {
        scope.launch {
            scanning = true
            scanMessage = "Scanning installed launcher apps…"
            try {
                val result = withContext(Dispatchers.IO) { scanner.scan() }
                apps = result
                scanMessage = if (result.isEmpty()) {
                    "No launcher apps were visible. Android may be filtering this device's app list."
                } else {
                    "Found ${result.size} launchable apps. Review any uncertain game labels in Library."
                }
            } catch (error: Exception) {
                scanMessage = "App scan failed: ${error.javaClass.simpleName}"
            } finally {
                scanning = false
            }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> resumed = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> resumed = false
                else -> Unit
            }
        }
        lifecycleOwner?.lifecycle?.addObserver(observer)
        onDispose { lifecycleOwner?.lifecycle?.removeObserver(observer) }
    }

    LaunchedEffect(Unit) { scanApps() }

    LaunchedEffect(resumed) {
        if (resumed) {
            usageAccess = withContext(Dispatchers.IO) { foregroundTracker.hasUsageAccess() }
        }
    }

    LaunchedEffect(resumed, usageAccess, apps) {
        if (resumed && usageAccess) {
            while (true) {
                foregroundPackage = withContext(Dispatchers.IO) {
                    foregroundTracker.currentForegroundPackage()
                }
                delay(1_250L)
            }
        } else {
            foregroundPackage = null
        }
    }

    val gameCount = remember(apps) { apps.count { it.category == AppCategory.GAME } }
    val visibleApps = remember(apps, selectedFilter) {
        apps.filter { selectedFilter.category == null || it.category == selectedFilter.category }
    }
    val activeGame = remember(apps, foregroundPackage) {
        apps.firstOrNull {
            it.packageName == foregroundPackage && it.category == AppCategory.GAME
        }
    }

    if (rootShellOpen) {
        RootShellScreen(onBack = { rootShellOpen = false })
        return
    }
    if (shizukuOpen) {
        ShizukuAccessScreen(onBack = { shizukuOpen = false })
        return
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    Text("GAMECORE", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black)
                    Text(
                        if (libraryOpen) "APP LIBRARY" else "GAMING CONTROL CENTER",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { rootShellOpen = true }) { Text("Root shell") }
                    TextButton(onClick = { shizukuOpen = true }) { Text("Shizuku") }
                    TextButton(onClick = { libraryOpen = !libraryOpen }) {
                        Text(if (libraryOpen) "Dashboard" else "Library")
                    }
                }
            }

            if (!libraryOpen) {
                Card(shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("LIVE GAME RECOGNITION", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        if (activeGame != null) {
                            Text(activeGame.label, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                            Text(activeGame.packageName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("Foreground game detected", color = MaterialTheme.colorScheme.primary)
                        } else {
                            Text("No game detected", style = MaterialTheme.typography.titleLarge)
                            Text(
                                if (!usageAccess) "Enable Usage Access so GameCore can identify the app currently on screen."
                                else "Open a game classified in your library to see it here.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (!usageAccess) {
                            OutlinedButton(
                                onClick = { context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Grant Usage Access") }
                        }
                    }
                }
                Card(shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("YOUR LIBRARY", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                            CountTile("APPS", apps.size.toString())
                            CountTile("GAMES", gameCount.toString())
                        }
                        Text(scanMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(onClick = { scanApps() }, enabled = !scanning, modifier = Modifier.fillMaxWidth()) {
                            Text(if (scanning) "Scanning…" else "Scan installed apps")
                        }
                        OutlinedButton(onClick = { libraryOpen = true }, modifier = Modifier.fillMaxWidth()) {
                            Text("Open game library")
                        }
                    }
                }
                Card(shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("PERFORMANCE MODES", style = MaterialTheme.typography.titleMedium)
                        PerformanceMode.entries.sortedByDescending { it.rank }.forEach {
                            Text("• ${it.label}", style = MaterialTheme.typography.bodyMedium)
                        }
                        Text(
                            "Profiles are still placeholders. No CPU/GPU settings are changed by this build.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                OutlinedButton(
                    onClick = {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("App information") }
                Text(
                    "SIGNING KEY UPDATE • GAMECORE 1.0.3",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                Text("Installed launcher apps", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Tap an app to launch it. Use Change to assign a category; manual choices override automatic detection.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                ) {
                    LibraryFilter.entries.forEach { filter ->
                        FilterChip(
                            selected = selectedFilter == filter,
                            onClick = { selectedFilter = filter },
                            label = { Text(filter.title, maxLines = 1) }
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Text("${visibleApps.size} apps", style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { scanApps() }, enabled = !scanning) { Text("Refresh") }
                }
                if (visibleApps.isEmpty()) {
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        Text(if (apps.isEmpty()) "No apps scanned yet." else "Nothing in this category.")
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 20.dp)
                    ) {
                        items(visibleApps, key = { it.packageName }) { app ->
                            AppRow(
                                app = app,
                                onLaunch = {
                                    context.packageManager.getLaunchIntentForPackage(app.packageName)?.let { context.startActivity(it) }
                                },
                                onSetCategory = { category ->
                                    store.set(app.packageName, category)
                                    apps = apps.map {
                                        if (it.packageName == app.packageName) {
                                            it.copy(category = category, isManuallyClassified = true)
                                        } else it
                                    }
                                },
                                onReset = {
                                    store.clear(app.packageName)
                                    scanApps()
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CountTile(label: String, count: String) {
    Column {
        Text(count, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun AppRow(
    app: DetectedApp,
    onLaunch: () -> Unit,
    onSetCategory: (AppCategory) -> Unit,
    onReset: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    val bitmap = remember(app.packageName, app.icon) { app.icon.asImageBitmap() }
    Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Image(bitmap, contentDescription = "${app.label} icon", modifier = Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)))
            Column(Modifier.weight(1f).clickable(onClick = onLaunch)) {
                Text(app.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(
                    app.category.title + if (app.isManuallyClassified) " • Manual" else " • Auto",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Box {
                TextButton(onClick = { menuOpen = true }) { Text("Change") }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    AppCategory.entries.forEach { category ->
                        DropdownMenuItem(
                            text = { Text(category.title) },
                            onClick = { menuOpen = false; onSetCategory(category) }
                        )
                    }
                    if (app.isManuallyClassified) {
                        DropdownMenuItem(text = { Text("Reset automatic") }, onClick = { menuOpen = false; onReset() })
                    }
                }
            }
        }
    }
}