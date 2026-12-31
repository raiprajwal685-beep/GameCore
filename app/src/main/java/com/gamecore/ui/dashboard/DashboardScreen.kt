package com.gamecore.ui.dashboard

import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import com.gamecore.booster.PingProbe
import com.gamecore.overlay.GameOverlayService
import com.gamecore.perf.PerfReading
import com.gamecore.perf.PerfSampler
import com.gamecore.runtime.GameCoreSettings
import com.gamecore.runtime.OverlayController
import com.gamecore.runtime.RootAccess
import com.gamecore.core.shizuku.ShizukuController
import com.gamecore.runtime.TelemetryReader
import com.gamecore.data.local.ManualClassificationStore
import com.gamecore.data.models.AppCategory
import com.gamecore.data.models.DetectedApp
import com.gamecore.domain.models.PerformanceMode
import com.gamecore.recognition.ForegroundAppTracker
import com.gamecore.recognition.InstalledAppScanner
import com.gamecore.ui.settings.BoosterSettingsScreen
import com.gamecore.ui.settings.RootShellScreen
import com.gamecore.ui.settings.ShizukuAccessScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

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
    var boosterOpen by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var scanMessage by remember { mutableStateOf("Scan your launcher apps to build your library.") }
    var usageAccess by remember { mutableStateOf(false) }
    var foregroundPackage by remember { mutableStateOf<String?>(null) }
    var resumed by remember { mutableStateOf(lifecycleOwner?.lifecycle?.currentState == Lifecycle.State.RESUMED) }
    var overlayOn by remember { mutableStateOf(GameOverlayService.running) }
    var overlayPermissionPending by remember { mutableStateOf(false) }
    var liveStatus by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    val gameSettings = remember { GameCoreSettings(context) }
    var savedMode by remember { mutableStateOf(gameSettings.load().selectedMode) }
    var selectedGameLabel by remember { mutableStateOf<String?>(null) }
    var gameDetails by remember { mutableStateOf<GameDetails?>(null) }

    // Custom backgrounds: one per game plus one for all games. The picked file is copied into app storage.
    val backgrounds = remember { DashboardBackgrounds(context) }
    var backgroundRevision by remember { mutableIntStateOf(0) }
    var pickingForAll by remember { mutableStateOf(false) }
    val selectedGamePackage = remember(apps, selectedGameLabel) {
        apps.firstOrNull { it.category == AppCategory.GAME && it.label == selectedGameLabel }?.packageName
    }
    val pickBackground = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = if (pickingForAll) null else selectedGamePackage
        if (uri != null && (pickingForAll || target != null)) {
            scope.launch {
                val problem = withContext(Dispatchers.IO) { backgrounds.set(target, uri) }
                if (problem != null) Toast.makeText(context, problem, Toast.LENGTH_LONG).show()
                backgroundRevision++
            }
        }
    }
    val background = remember(backgroundRevision, selectedGamePackage) { backgrounds.resolve(selectedGamePackage) }
    val gameHasOwnBackground = remember(backgroundRevision, selectedGamePackage) { backgrounds.hasOwn(selectedGamePackage) }
    val allGamesHaveBackground = remember(backgroundRevision) { backgrounds.hasAll() }

    // User-managed dashboard playlist. Persist URI grants and playlist order across launches.
    val audioPrefs = remember { context.getSharedPreferences("gamecore_dashboard_audio", Context.MODE_PRIVATE) }
    var dashboardAudioUris by remember {
        mutableStateOf(audioPrefs.getString("uris", null)?.split("\n")?.filter { it.isNotBlank() } ?: emptyList())
    }
    var dashboardAudioEnabled by remember { mutableStateOf(audioPrefs.getBoolean("enabled", true)) }
    var dashboardRepeatOne by remember { mutableStateOf(audioPrefs.getBoolean("repeat_one", false)) }
    var dashboardTrackIndex by remember { mutableIntStateOf(0) }
    val dashboardAudioNames = remember(dashboardAudioUris) {
        dashboardAudioUris.map { raw ->
            runCatching {
                context.contentResolver.query(Uri.parse(raw), arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            }.getOrNull() ?: "Audio track"
        }
    }
    val pickDashboardAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            val added = uris.mapNotNull { uri ->
                runCatching {
                    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    uri.toString()
                }.getOrNull()
            }
            val updated = (dashboardAudioUris + added).distinct()
            dashboardAudioUris = updated
            dashboardTrackIndex = 0
            dashboardAudioEnabled = true
            audioPrefs.edit().putString("uris", updated.joinToString("\n")).putBoolean("enabled", true).apply()
        }
    }
    val dashboardVisible = resumed && !libraryOpen && !rootShellOpen && !shizukuOpen && !boosterOpen
    DisposableEffect(dashboardAudioUris, dashboardVisible, dashboardAudioEnabled, dashboardRepeatOne, dashboardTrackIndex) {
        var player: MediaPlayer? = null
        if (dashboardVisible && dashboardAudioEnabled && dashboardAudioUris.isNotEmpty()) {
            val index = dashboardTrackIndex.coerceIn(0, dashboardAudioUris.lastIndex)
            player = runCatching {
                MediaPlayer().apply {
                    setDataSource(context, Uri.parse(dashboardAudioUris[index]))
                    isLooping = dashboardRepeatOne
                    setOnCompletionListener {
                        if (!dashboardRepeatOne && dashboardAudioUris.isNotEmpty()) {
                            dashboardTrackIndex = (index + 1) % dashboardAudioUris.size
                        }
                    }
                    setOnPreparedListener { mp -> runCatching { mp.start() } }
                    setOnErrorListener { _, _, _ -> true }
                    prepareAsync()
                }
            }.getOrNull()
        }
        onDispose { runCatching { player?.stop() }; runCatching { player?.release() } }
    }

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
    // Overlay button: start it as soon as the user comes back from granting the permission, and keep
    // the button in step with the real service state.
    LaunchedEffect(resumed) {
        if (!resumed) return@LaunchedEffect
        if (overlayPermissionPending) {
            overlayPermissionPending = false
            if (OverlayController.hasPermission(context)) {
                OverlayController.setAuto(context, true)
                OverlayController.start(context)
            }
        } else if (!GameOverlayService.running && gameSettings.load().autoLaunchOverlay &&
            OverlayController.hasPermission(context) &&
            withContext(Dispatchers.IO) { foregroundTracker.hasUsageAccess() }
        ) {
            // The OVERLAY switch is on: wait for a game, nothing on screen, so the next game opened
            // from anywhere gets the overlay.
            OverlayController.arm(context)
        }
        while (true) {
            overlayOn = GameOverlayService.running
            // The mode is changed from the in-game overlay; the dashboard only shows the saved value.
            savedMode = gameSettings.load().selectedMode
            delay(1_000L)
        }
    }
    // Live status only runs while the dashboard is on screen. Ping is a plain TCP connect time.
    LaunchedEffect(resumed) {
        if (!resumed) return@LaunchedEffect
        while (true) {
            liveStatus = withContext(Dispatchers.IO) { readLiveStatus(context) }
            delay(3_000L)
        }
    }
    // Footer dots: green while root or Shizuku really works. Shizuku is asked to connect whenever the
    // dashboard comes to the front, so granting it in the Shizuku app takes effect at once.
    var rootActive by remember { mutableStateOf(RootAccess.cached() == true) }
    var shizukuActive by remember { mutableStateOf(ShizukuController.isReady()) }
    LaunchedEffect(resumed) {
        if (!resumed) return@LaunchedEffect
        ShizukuController.ensureConnected(force = true)
        while (true) {
            shizukuActive = ShizukuController.isReady()
            rootActive = withContext(Dispatchers.IO) { RootAccess.check() }
            delay(1_500L)
        }
    }
    // CPU and GPU load need Shizuku or root; without them the tiles stay dashes and say why when tapped.
    val perfSampler = remember { PerfSampler() }
    var perfReading by remember { mutableStateOf<PerfReading?>(null) }
    LaunchedEffect(resumed) {
        if (!resumed) return@LaunchedEffect
        while (true) {
            perfReading = withContext(Dispatchers.IO) { runCatching { perfSampler.sample(null) }.getOrNull() }
            delay(2_000L)
        }
    }
    val shownStatus = remember(liveStatus, perfReading) { withPerf(liveStatus, perfReading) }
    LaunchedEffect(resumed) { if (resumed) usageAccess = withContext(Dispatchers.IO) { foregroundTracker.hasUsageAccess() } }
    LaunchedEffect(resumed, usageAccess, apps) {
        if (resumed && usageAccess) while (true) {
            foregroundPackage = withContext(Dispatchers.IO) { foregroundTracker.currentForegroundPackage() }
            delay(1_250L)
        } else foregroundPackage = null
    }
    // Real package details of the game picked on the dashboard; reloaded when the screen comes back.
    LaunchedEffect(selectedGameLabel, apps, usageAccess, resumed) {
        if (!resumed) return@LaunchedEffect
        val app = apps.firstOrNull { it.category == AppCategory.GAME && it.label == selectedGameLabel }
        gameDetails = if (app == null) null else withContext(Dispatchers.IO) { loadGameDetails(context, app, usageAccess) }
    }
    val gameCount = remember(apps) { apps.count { it.category == AppCategory.GAME } }
    val visibleApps = remember(apps, selectedFilter) { apps.filter { selectedFilter.category == null || it.category == selectedFilter.category } }
    val activeGame = remember(apps, foregroundPackage) { apps.firstOrNull { it.packageName == foregroundPackage && it.category == AppCategory.GAME } }

    // Games start a booster session first; other apps just open.
    fun launchApp(app: DetectedApp) {
        val launch = context.packageManager.getLaunchIntentForPackage(app.packageName) ?: return
        if (app.category == AppCategory.GAME) {
            if (!OverlayController.start(context, app.packageName)) {
                Toast.makeText(context, "Booster could not start, launching the game anyway", Toast.LENGTH_SHORT).show()
            } else if (!OverlayController.hasPermission(context)) {
                Toast.makeText(context, "Overlay permission is off: boosting without the overlay", Toast.LENGTH_SHORT).show()
            }
        }
        context.startActivity(launch)
    }

    if (rootShellOpen) { RootShellScreen(onBack = { rootShellOpen = false }); return }
    if (shizukuOpen) { ShizukuAccessScreen(onBack = { shizukuOpen = false }); return }
    if (boosterOpen) { BoosterSettingsScreen(onBack = { boosterOpen = false }); return }
    if (!libraryOpen) {
        GameCoreDashboard(
            games = apps.filter { it.category == AppCategory.GAME }.map { it.label },
            activeGame = activeGame?.label,
            onRoot = { rootShellOpen = true },
            onShizuku = { shizukuOpen = true },
            onBooster = { boosterOpen = true },
            rootActive = rootActive,
            shizukuActive = shizukuActive,
            onRootDot = {
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { RootAccess.check(force = true) }
                    rootActive = ok
                    android.widget.Toast.makeText(
                        context,
                        if (ok) "Root is active." else "No root. Allow GameCore in your root manager (KernelSU or Magisk), then tap again.",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            },
            onShizukuDot = {
                val message = ShizukuController.requestAccess()
                android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show()
            },
            currentMode = savedMode,
            gameDetails = gameDetails,
            hasUsageAccess = usageAccess,
            onGameSelected = { selectedGameLabel = it },
            background = background,
            gameHasOwnBackground = gameHasOwnBackground,
            allGamesHaveBackground = allGamesHaveBackground,
            onPickBackground = { forAll ->
                pickingForAll = forAll
                pickBackground.launch(arrayOf("image/*", "video/*"))
            },
            onClearBackground = { forAll ->
                backgrounds.clear(if (forAll) null else selectedGamePackage)
                backgroundRevision++
            },
            onPickDashboardAudio = { pickDashboardAudio.launch(arrayOf("audio/*")) },
            onClearDashboardAudio = {
                dashboardAudioUris.forEach { raw -> runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(raw), Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
                dashboardAudioUris = emptyList()
                dashboardTrackIndex = 0
                dashboardAudioEnabled = false
                audioPrefs.edit().remove("uris").putBoolean("enabled", false).apply()
            },
            dashboardAudioNames = dashboardAudioNames,
            dashboardAudioCount = dashboardAudioUris.size,
            dashboardRepeatOne = dashboardRepeatOne,
            onToggleDashboardRepeat = {
                dashboardRepeatOne = !dashboardRepeatOne
                audioPrefs.edit().putBoolean("repeat_one", dashboardRepeatOne).apply()
            },
            dashboardAudioEnabled = dashboardAudioEnabled,
            onToggleDashboardAudio = {
                dashboardAudioEnabled = !dashboardAudioEnabled
                audioPrefs.edit().putBoolean("enabled", dashboardAudioEnabled).apply()
            },
            onLibrary = { libraryOpen = true },
            onOverlay = {
                when {
                    GameOverlayService.running -> {
                        // Off for good: GameCore does not switch it on again when it opens.
                        OverlayController.setAuto(context, false)
                        OverlayController.stop(context)
                    }
                    OverlayController.hasPermission(context) -> {
                        // On means: shown now, and brought up for any game you open, from anywhere.
                        OverlayController.setAuto(context, true)
                        OverlayController.start(context)
                        if (!usageAccess) {
                            Toast.makeText(
                                context,
                                "Turn on Usage access for GameCore so it can see when a game opens",
                                Toast.LENGTH_LONG
                            ).show()
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            }
                        }
                    }
                    else -> {
                        overlayPermissionPending = true
                        OverlayController.requestPermission(context)
                    }
                }
            },
            onLaunch = { selectedName ->
                val game = apps.firstOrNull { it.category == AppCategory.GAME && it.label == selectedName } ?: activeGame
                if (game != null && context.packageManager.getLaunchIntentForPackage(game.packageName) != null) {
                    launchApp(game)
                } else {
                    libraryOpen = true
                }
            },
            overlayOn = overlayOn,
            liveStatus = shownStatus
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
                TextButton(onClick = { boosterOpen = true }) { Text("Booster") }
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
                    AppRow(app, onLaunch = { launchApp(app) }, onSetCategory = { category ->
                        store.set(app.packageName, category)
                        apps = apps.map { if (it.packageName == app.packageName) it.copy(category = category, isManuallyClassified = true) else it }
                    }, onReset = { store.clear(app.packageName); scanApps() })
                }
            }
        }
    }
}

/** PING is a TCP connect time, TEMP the battery sensor. CPU and GPU come from [withPerf]. */
private fun readLiveStatus(context: Context): Map<String, String> {
    val telemetry = runCatching { TelemetryReader.read(context) }.getOrNull()
    val ping = PingProbe.measureMs()
    return mapOf(
        "PING" to (ping?.let { "$it ms" } ?: "—"),
        "TEMP" to (telemetry?.batteryTemperatureC?.let { String.format(Locale.US, "%.1f°", it) } ?: "—")
    )
}

/**
 * Adds CPU and GPU load from the privileged readout. A value that could not be read stays a dash
 * and carries its reason under CPU_NOTE / GPU_NOTE, which the tile shows when tapped.
 */
private fun withPerf(status: Map<String, String>, reading: PerfReading?): Map<String, String> {
    if (reading == null) return status
    val out = LinkedHashMap(status)
    out["CPU"] = reading.cpuPercent?.let { "$it%" } ?: "—"
    out["GPU"] = reading.gpuShown ?: "—"
    reading.cpuNote?.takeIf { reading.cpuPercent == null }?.let { out["CPU_NOTE"] = it }
    reading.gpuNote?.takeIf { reading.gpuPercent == null }?.let { out["GPU_NOTE"] = it }
    return out
}

@Composable
private fun BlueprintDashboardScreen(gameName: String?, usageAccess: Boolean, onRoot: () -> Unit, onShizuku: () -> Unit, onLibrary: () -> Unit, onLaunch: () -> Unit) {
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
