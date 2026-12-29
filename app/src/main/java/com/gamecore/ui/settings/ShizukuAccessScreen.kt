package com.gamecore.ui.settings

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.gamecore.core.shizuku.ShizukuController
import rikka.shizuku.Shizuku

private const val SHIZUKU_REQUEST_CODE = 4101
private const val SHIZUKU_MANAGER_PACKAGE = "moe.shizuku.privileged.api"

private enum class AccessState {
    NOT_INSTALLED, SERVICE_UNREACHABLE, PERMISSION_REQUIRED, READY, UNSUPPORTED
}

@Composable
fun ShizukuAccessScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf(AccessState.SERVICE_UNREACHABLE) }
    var checking by remember { mutableStateOf(false) }
    var permissionRequestAttempted by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("Checking Shizuku availability…") }

    fun refresh() {
        scope.launch {
            checking = true
            val managerInstalled = withContext(Dispatchers.IO) {
                try {
                    context.packageManager.getPackageInfo(SHIZUKU_MANAGER_PACKAGE, 0)
                    true
                } catch (_: PackageManager.NameNotFoundException) {
                    false
                } catch (_: Exception) {
                    false
                }
            }

            // pingBinder() is the service reachability check. Do it BEFORE
            // querying the server version: a missing binder must not be
            // mistaken for an old server version.
            val next = try {
                when {
                    !Shizuku.pingBinder() ->
                        if (managerInstalled) AccessState.SERVICE_UNREACHABLE else AccessState.NOT_INSTALLED
                    Shizuku.isPreV11() -> AccessState.UNSUPPORTED
                    Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> AccessState.READY
                    else -> AccessState.PERMISSION_REQUIRED
                }
            } catch (_: Throwable) {
                if (managerInstalled) AccessState.SERVICE_UNREACHABLE else AccessState.NOT_INSTALLED
            }
            state = next
            message = when (next) {
                AccessState.NOT_INSTALLED -> "Shizuku manager was not found. Install Shizuku before connecting."
                AccessState.SERVICE_UNREACHABLE -> "GameCore cannot reach the Shizuku service binder. The manager can be installed while its service is stopped, starting, or unavailable. Restart the Shizuku service, return here, and refresh."
                AccessState.PERMISSION_REQUIRED -> "Shizuku service is reachable. GameCore still needs your explicit permission; the authorization popup should appear."
                AccessState.READY -> "Shizuku service is reachable and GameCore permission is granted."
                AccessState.UNSUPPORTED -> "This Shizuku server version is too old. Update Shizuku and try again."
            }
            // Allowed here means GameCore's own connection can start now (readers, Game Mode).
            if (next == AccessState.READY) ShizukuController.ensureConnected(force = true)
            checking = false
        }
    }

    val binderReceived = remember { Shizuku.OnBinderReceivedListener { refresh() } }
    val binderDead = remember { Shizuku.OnBinderDeadListener { refresh() } }
    val permissionResult = remember {
        Shizuku.OnRequestPermissionResultListener { requestCode, _ ->
            if (requestCode == SHIZUKU_REQUEST_CODE) refresh()
        }
    }

    DisposableEffect(Unit) {
        Shizuku.addBinderReceivedListenerSticky(binderReceived)
        Shizuku.addBinderDeadListener(binderDead)
        Shizuku.addRequestPermissionResultListener(permissionResult)
        onDispose {
            Shizuku.removeBinderReceivedListener(binderReceived)
            Shizuku.removeBinderDeadListener(binderDead)
            Shizuku.removeRequestPermissionResultListener(permissionResult)
        }
    }

    LaunchedEffect(Unit) { refresh() }

    LaunchedEffect(state) {
        if (state == AccessState.PERMISSION_REQUIRED && !permissionRequestAttempted) {
            permissionRequestAttempted = true
            try {
                Shizuku.requestPermission(SHIZUKU_REQUEST_CODE)
            } catch (_: Throwable) {
                message = "Could not open the Shizuku authorization popup. Check the service, then tap Request permission again."
            }
        }
    }

    val title = when (state) {
        AccessState.NOT_INSTALLED -> "SHIZUKU NOT INSTALLED"
        AccessState.SERVICE_UNREACHABLE -> "SHIZUKU SERVICE NOT REACHABLE"
        AccessState.PERMISSION_REQUIRED -> "PERMISSION REQUIRED"
        AccessState.READY -> "SHIZUKU CONNECTED"
        AccessState.UNSUPPORTED -> "UPDATE SHIZUKU"
    }

    Column(
        Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text("SHIZUKU ACCESS", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black)
                Text("Android-level access provider", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedButton(onClick = onBack) { Text("Back") }
        }

        Card(shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(message, style = MaterialTheme.typography.bodyMedium)
                Button(
                    onClick = {
                        try {
                            if (state == AccessState.PERMISSION_REQUIRED) {
                                permissionRequestAttempted = true
                                Shizuku.requestPermission(SHIZUKU_REQUEST_CODE)
                            } else {
                                refresh()
                            }
                        } catch (_: Throwable) {
                            message = "Could not contact Shizuku. Restart its service, then refresh."
                            refresh()
                        }
                    },
                    enabled = !checking && state != AccessState.READY && state != AccessState.NOT_INSTALLED && state != AccessState.UNSUPPORTED,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (state == AccessState.PERMISSION_REQUIRED) "Request permission again" else "Refresh connection")
                }
                OutlinedButton(
                    onClick = {
                        val launch = context.packageManager.getLaunchIntentForPackage(SHIZUKU_MANAGER_PACKAGE)
                        if (launch != null) context.startActivity(launch)
                        else context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$SHIZUKU_MANAGER_PACKAGE"))
                        )
                    },
                    enabled = state != AccessState.NOT_INSTALLED,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Open Shizuku manager") }
                OutlinedButton(onClick = { refresh() }, enabled = !checking, modifier = Modifier.fillMaxWidth()) {
                    Text(if (checking) "Checking…" else "Check status")
                }
            }
        }

        Card(shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("ACCESS MODEL", style = MaterialTheme.typography.titleMedium)
                Text("Root shell and Shizuku are checked independently. This screen detects the Shizuku service and requests its permission; it does not execute privileged commands or change device settings.", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(2.dp))
                Text(
                    "A connected status confirms permission only. Each future operation must still check whether the Android API is supported and handle failure safely.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
