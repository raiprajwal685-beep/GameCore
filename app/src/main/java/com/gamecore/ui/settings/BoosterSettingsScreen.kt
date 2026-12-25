package com.gamecore.ui.settings

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.gamecore.booster.BoosterEngine
import com.gamecore.core.shizuku.ShizukuController
import com.gamecore.recognition.ForegroundAppTracker
import kotlinx.coroutines.delay

/**
 * Booster options and the access each step needs. Nothing here changes the device by itself;
 * the options are used the next time a game is launched from GameCore.
 */
@Composable
fun BoosterSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val engine = remember { BoosterEngine(context) }
    val tracker = remember { ForegroundAppTracker(context) }
    val notifications = remember { context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager }
    var options by remember { mutableStateOf(engine.options()) }
    var dndAccess by remember { mutableStateOf(notifications.isNotificationPolicyAccessGranted) }
    var usageAccess by remember { mutableStateOf(tracker.hasUsageAccess()) }
    var shizukuReady by remember { mutableStateOf(ShizukuController.isReady()) }
    var lastReport by remember { mutableStateOf(engine.lastReport()) }

    // Access is granted in system settings, so look again while this screen is open.
    LaunchedEffect(Unit) {
        while (true) {
            dndAccess = notifications.isNotificationPolicyAccessGranted
            usageAccess = tracker.hasUsageAccess()
            shizukuReady = ShizukuController.isReady()
            lastReport = engine.lastReport()
            delay(1_000L)
        }
    }

    fun update(next: BoosterEngine.Options) {
        options = next
        engine.saveOptions(next)
    }

    fun openSettings(action: String) {
        runCatching { context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("GAME BOOSTER", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black)
                    Text(
                        "Applied when you launch a game from GameCore, undone when it closes.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(onClick = onBack) { Text("Back") }
            }

            OptionRow(
                title = "Trim background apps",
                detail = "Asks Android to stop cached processes of apps you installed. The result is measured and may be small. System apps and your launcher are never touched.",
                checked = options.trimMemory,
                onChange = { update(options.copy(trimMemory = it)) }
            )
            OptionRow(
                title = "Game Mode",
                detail = if (shizukuReady) {
                    "Sets Android's performance or battery Game Mode for the game. Shizuku is connected. Experimental, Android 12 or newer."
                } else {
                    "Sets Android's performance or battery Game Mode for the game. Needs Shizuku or root, which is not available right now. Experimental, Android 12 or newer."
                },
                checked = options.gameMode,
                onChange = { update(options.copy(gameMode = it)) }
            )
            OptionRow(
                title = "Do Not Disturb",
                detail = if (dndAccess) {
                    "Priority interruptions only while you play, then back to how it was."
                } else {
                    "Needs Do Not Disturb access for GameCore."
                },
                checked = options.doNotDisturb,
                onChange = { update(options.copy(doNotDisturb = it)) },
                actionLabel = if (!dndAccess) "Grant access" else null,
                onAction = { openSettings(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS) }
            )

            HorizontalDivider()
            Text("Access", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            AccessRow(
                title = "Usage access",
                detail = if (usageAccess) "On. The session ends when the game closes." else "Off. Without it the session lasts until you stop the overlay.",
                actionLabel = if (!usageAccess) "Open settings" else null,
                onAction = { openSettings(Settings.ACTION_USAGE_ACCESS_SETTINGS) }
            )

            HorizontalDivider()
            Text("Last session", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                lastReport ?: "No session yet. Launch a game from the dashboard.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun OptionRow(
    title: String,
    detail: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    actionLabel: String? = null,
    onAction: () -> Unit = {}
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (actionLabel != null) TextButton(onClick = onAction) { Text(actionLabel) }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun AccessRow(title: String, detail: String, actionLabel: String?, onAction: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (actionLabel != null) TextButton(onClick = onAction) { Text(actionLabel) }
    }
}
