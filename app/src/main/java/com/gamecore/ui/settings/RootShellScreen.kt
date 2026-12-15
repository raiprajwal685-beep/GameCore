package com.gamecore.ui.settings

import androidx.compose.foundation.background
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.gamecore.core.root.RootAccessChecker
import com.gamecore.core.root.RootCheckResult
import com.gamecore.core.root.RootCheckStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun RootShellScreen(onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<RootCheckResult?>(null) }

    Column(
        Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text("ROOT SHELL", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black)
                Text("Read-only access check", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedButton(onClick = onBack) { Text("Back") }
        }

        Card(shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Permission request", style = MaterialTheme.typography.titleMedium)
                Text(
                    "GameCore will ask your root manager for permission, then run only the identity command below. No device settings or CPU/GPU values will be changed.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Surface(
                    color = Color(0xFF101820),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "$ su -c id",
                        modifier = Modifier.padding(14.dp),
                        color = Color(0xFFB7F7C2),
                        fontFamily = FontFamily.Monospace
                    )
                }
                Button(
                    onClick = {
                        scope.launch {
                            checking = true
                            result = withContext(Dispatchers.IO) { RootAccessChecker.check() }
                            checking = false
                        }
                    },
                    enabled = !checking,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (checking) "Waiting for root manager…" else "Request root access")
                }
            }
        }

        result?.let { check ->
            Card(shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val statusText = when (check.status) {
                        RootCheckStatus.GRANTED -> "ROOT ACCESS GRANTED"
                        RootCheckStatus.DENIED -> "ROOT ACCESS DENIED"
                        RootCheckStatus.UNAVAILABLE -> "SU NOT AVAILABLE"
                        RootCheckStatus.TIMEOUT -> "CHECK TIMED OUT"
                    }
                    Text(statusText, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(check.detail, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(4.dp))
                    Text("OUTPUT", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    Surface(
                        color = Color(0xFF101820),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            check.output,
                            modifier = Modifier.padding(14.dp),
                            color = Color(0xFFB7F7C2),
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }
        Text(
            "This is a capability check, not a general-purpose command terminal. Hardware controls remain separately gated by supported device capabilities and safety checks.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}