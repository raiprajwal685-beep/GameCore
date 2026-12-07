package com.gamecore.ui.dashboard
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.gamecore.domain.models.PerformanceMode
@Composable fun DashboardScreen() { Surface(Modifier.fillMaxSize()) { Column(Modifier.fillMaxSize().padding(24.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) { Text("GAMECORE",style=MaterialTheme.typography.headlineMedium); Text("Gaming control center"); Card { Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) { Text("CURRENT PROFILE",style=MaterialTheme.typography.labelMedium); Text("Performance",style=MaterialTheme.typography.headlineSmall); Text("UI scaffold only — no system settings are changed yet.") } }; Text("PERFORMANCE MODES",style=MaterialTheme.typography.titleMedium); PerformanceMode.entries.sortedByDescending { it.rank }.forEach { Text("• ${it.label}") }; Text("Metrics will appear only when a reliable source is available.") } } }
