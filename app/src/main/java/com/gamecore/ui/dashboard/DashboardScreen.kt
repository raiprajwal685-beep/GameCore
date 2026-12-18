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
import com.gamecore.overlay.GameOverlayService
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
    ALL("All", null), GAMES("Games", AppCategory.GAME), NORMAL("Normal", AppCategory.NORMAL), UNKNOWN("Unrecognized", AppCategory.UNRECOGNIZED)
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
    var resumed by remember { mutableStateOf(lifecycleOwner?.lifecycle?.currentState == Lifecycle.State.RESUMED) }

    fun scanApps() {
        scope.launch {
            scanning = true
            scanMessage = "Scanning installed launcher apps…"
            try {
                val result = withContext(Dispatchers.IO) { scanner.scan() }
                apps = result
                scanMessage = if (result.isEmpty()) "No launcher apps were visible. Android may be filtering this device's app list." else "Found ${result.size} launchable apps. Review uncertain game labels in Library."
            } catch (error: Exception) {
                scanMessage = "App scan failed: ${error.javaClass.simpleName}"
            } finally { scanning = false }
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
    LaunchedEffect(resumed) { if (resumed) usageAccess = withContext(Dispatchers.IO) { foregroundTracker.hasUsageAccess() } }
    LaunchedEffect(resumed, usageAccess, apps) {
        if (resumed && usageAccess) while (true) {
            foregroundPackage = withContext(Dispatchers.IO) { foregroundTracker.currentForegroundPackage() }
            delay(1_250L)
        } else foregroundPackage = null
    }
    val gameCount = remember(apps) { apps.count { it.category == AppCategory.GAME } }
    val visibleApps = remember(apps, selectedFilter) { apps.filter { selectedFilter.category == null || it.category == selectedFilter.category } }
    val activeGame = remember(apps, foregroundPackage) { apps.firstOrNull { it.packageName == foregroundPackage && it.category == AppCategory.GAME } }

    if (rootShellOpen) { RootShellScreen(onBack = { rootShellOpen = false }); return }
    if (shizukuOpen) { ShizukuAccessScreen(onBack = { shizukuOpen = false }); return }
    if (!libraryOpen) {
        BlueprintDashboardScreen(
            gameName = activeGame?.label,
            usageAccess = usageAccess,
            onRoot = { rootShellOpen = true },
            onShizuku = { shizukuOpen = true },
            onLibrary = { libraryOpen = true },
            onOverlay = {
                if (Settings.canDrawOverlays(context)) {
                    context.startService(Intent(context, GameOverlayService::class.java))
                } else {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                }
            },
            onLaunch = {
                activeGame?.let { game -> context.packageManager.getLaunchIntentForPackage(game.packageName)?.let(context::startActivity) }
                    ?: run { libraryOpen = true }
            }
        )
        return
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("GAMECORE", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black)
                    Text("APP LIBRARY", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                }
                TextButton(onClick = { libraryOpen = false }) { Text("Dashboard") }
                TextButton(onClick = { rootShellOpen = true }) { Text("Root shell") }
                TextButton(onClick = { shizukuOpen = true }) { Text("Shizuku") }
            }
            Text("Installed launcher apps", style = MaterialTheme.typography.titleLarge)
            Text("Tap an app to launch it. Use Change to assign a category; manual choices override automatic detection.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                LibraryFilter.entries.forEach { filter -> FilterChip(selected = selectedFilter == filter, onClick = { selectedFilter = filter }, label = { Text(filter.title, maxLines = 1) }) }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("${visibleApps.size} apps • $gameCount games", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { scanApps() }, enabled = !scanning) { Text("Refresh") }
            }
            Text(scanMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (visibleApps.isEmpty()) Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { Text(if (apps.isEmpty()) "No apps scanned yet." else "Nothing in this category.") }
            else LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
                items(visibleApps, key = { it.packageName }) { app ->
                    AppRow(app, onLaunch = { context.packageManager.getLaunchIntentForPackage(app.packageName)?.let(context::startActivity) }, onSetCategory = { category ->
                        store.set(app.packageName, category)
                        apps = apps.map { if (it.packageName == app.packageName) it.copy(category = category, isManuallyClassified = true) else it }
                    }, onReset = { store.clear(app.packageName); scanApps() })
                }
            }
        }
    }
}

@Composable
private fun BlueprintDashboardScreen(gameName: String?, usageAccess: Boolean, onRoot: () -> Unit, onShizuku: () -> Unit, onLibrary: () -> Unit, onOverlay: () -> Unit, onLaunch: () -> Unit) {
    val crimson = androidx.compose.ui.graphics.Color(0xFFDC143C)
    val panel = androidx.compose.ui.graphics.Color(0xFF171116)
    val border = crimson.copy(alpha = 0.78f)
    val modes = listOf("OVERCLOCK", "DIABLO", "PERFORMANCE", "STANDARD", "POWER SAVER", "ULTRA POWER SAVER")
    MaterialTheme(colorScheme = darkColorScheme(primary = crimson, background = androidx.compose.ui.graphics.Color(0xFF080709), surface = panel)) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(10.dp)) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth().height(42.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("ROOT ACCESS • CHECK REQUIRED", color = crimson, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                        Text("GAMECORE CONTROL CENTER", color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Black)
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                        Text("MADE BY PRAJWAL", color = crimson, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Black)
                        Text("GAMECORE", color = androidx.compose.ui.graphics.Color.LightGray, style = MaterialTheme.typography.labelSmall)
                    }
                    Column(horizontalAlignment = Alignment.End, modifier = Modifier.weight(1f)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = onRoot, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text("ROOT") }
                            TextButton(onClick = onShizuku, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text("SHIZUKU") }
                            TextButton(onClick = onLibrary, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text("SETTINGS / LIBRARY") }
                            TextButton(onClick = onOverlay, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text("OVERLAY") }
                        }
                        Text("SHIZUKU • OPEN ACCESS CHECK", color = androidx.compose.ui.graphics.Color.LightGray, style = MaterialTheme.typography.labelSmall)
                    }
                }
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(Modifier.fillMaxHeight().weight(0.19f), shape = RoundedCornerShape(topStart = 22.dp, bottomEnd = 22.dp), color = panel, border = androidx.compose.foundation.BorderStroke(1.dp, border)) {
                        Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("GAME SESSION", color = crimson, fontWeight = FontWeight.Black, style = MaterialTheme.typography.labelLarge)
                            Text(gameName ?: "NO ACTIVE GAME", color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.titleSmall)
                            Text(if (gameName == null) "Launch a game from Library" else "Foreground game detected", color = androidx.compose.ui.graphics.Color.LightGray, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Box(Modifier.weight(0.58f).fillMaxHeight())
                    Surface(Modifier.fillMaxHeight().weight(0.23f), shape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp), color = panel, border = androidx.compose.foundation.BorderStroke(1.dp, border)) {
                        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 10.dp)) {
                            Text("AVAILABLE MODES", color = crimson, fontWeight = FontWeight.Black, style = MaterialTheme.typography.labelLarge)
                            Text("DISPLAY ONLY • NOT ACTIVE", color = androidx.compose.ui.graphics.Color.Gray, style = MaterialTheme.typography.labelSmall)
                            Spacer(Modifier.height(5.dp))
                            LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp), contentPadding = PaddingValues(bottom = 4.dp)) {
                                items(modes) { mode ->
                                    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp), color = crimson.copy(alpha = 0.10f), border = androidx.compose.foundation.BorderStroke(1.dp, crimson.copy(alpha = 0.42f))) {
                                        Text(mode, Modifier.padding(horizontal = 9.dp, vertical = 9.dp), color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().height(58.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    MonitorPlate("CPU", Modifier.weight(1f), crimson, panel)
                    Button(onClick = onLaunch, modifier = Modifier.weight(1.25f).fillMaxHeight(), shape = RoundedCornerShape(12.dp), colors = ButtonDefaults.buttonColors(containerColor = crimson)) { Text("LAUNCH GAME", fontWeight = FontWeight.Black) }
                    MonitorPlate("GPU", Modifier.weight(1f), crimson, panel)
                }
            }
        }
    }
}

@Composable
private fun MonitorPlate(label: String, modifier: Modifier, accent: androidx.compose.ui.graphics.Color, panel: androidx.compose.ui.graphics.Color) {
    Surface(modifier.height(52.dp), shape = RoundedCornerShape(topStart = 14.dp, bottomEnd = 14.dp), color = panel, border = androidx.compose.foundation.BorderStroke(1.dp, accent.copy(alpha = 0.7f))) {
        Row(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, color = accent, fontWeight = FontWeight.Black)
            Text("— — —", color = androidx.compose.ui.graphics.Color.LightGray)
        }
    }
}

@Composable
private fun AppRow(app: DetectedApp, onLaunch: () -> Unit, onSetCategory: (AppCategory) -> Unit, onReset: () -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    val bitmap = remember(app.packageName, app.icon) { app.icon.asImageBitmap() }
    Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Image(bitmap, contentDescription = "${app.label} icon", modifier = Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)))
            Column(Modifier.weight(1f).clickable(onClick = onLaunch)) {
                Text(app.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(app.category.title + if (app.isManuallyClassified) " • Manual" else " • Auto", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box {
                TextButton(onClick = { menuOpen = true }) { Text("Change") }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    AppCategory.entries.forEach { category -> DropdownMenuItem(text = { Text(category.title) }, onClick = { menuOpen = false; onSetCategory(category) }) }
                    if (app.isManuallyClassified) DropdownMenuItem(text = { Text("Reset automatic") }, onClick = { menuOpen = false; onReset() })
                }
            }
        }
    }
}
