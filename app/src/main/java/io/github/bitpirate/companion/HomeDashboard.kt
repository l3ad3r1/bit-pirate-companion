package io.github.bitpirate.companion

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeDashboard(
    connected: Boolean, status: String, transport: String, events: List<String>,
    onConnect: (String) -> Unit, onTerminal: () -> Unit, onTool: (Int) -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text("Bit Pirate", style = MaterialTheme.typography.titleLarge) },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface))
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Workbench", style = MaterialTheme.typography.headlineMedium)
                    Text("Your ESP32 companion", style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    shape = RoundedCornerShape(28.dp)) {
                    Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.primary) {
                                Icon(if (connected) Icons.Default.Check else Icons.Default.Info, null,
                                    Modifier.padding(12.dp).size(24.dp), tint = MaterialTheme.colorScheme.onPrimary)
                            }
                            Column(Modifier.weight(1f)) {
                                Text(if (connected) "Board connected" else "Connect a board",
                                    style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                Text(if (connected) "$transport · $status" else "Choose a connection to get started",
                                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                            }
                        }
                        if (connected) {
                            Button(onClick = onTerminal, modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.Default.List, null); Spacer(Modifier.width(8.dp)); Text("Open terminal")
                            }
                        } else {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf("Wi-Fi", "USB", "BLE").forEach { name ->
                                    FilledTonalButton(onClick = { onConnect(name) }, modifier = Modifier.weight(1f),
                                        contentPadding = PaddingValues(horizontal = 8.dp)) { Text(name) }
                                }
                            }
                        }
                    }
                }
            }
            item { Text("Quick tools", style = MaterialTheme.typography.titleLarge) }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ToolCard("Device health", "Board information", Icons.Default.Info, Modifier.weight(1f)) { onTool(0) }
                    ToolCard("Firmware", "Flash & recover", Icons.Default.Build, Modifier.weight(1f)) { onTool(3) }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ToolCard("Profiles", "Saved boards", Icons.Default.Star, Modifier.weight(1f)) { onTool(1) }
                    ToolCard("Commands", "Search & pin", Icons.Default.Search, Modifier.weight(1f)) { onTool(2) }
                }
            }
            item { Text("Recent activity", style = MaterialTheme.typography.titleLarge) }
            item {
                OutlinedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (events.isEmpty()) {
                            Text("No activity yet", style = MaterialTheme.typography.titleMedium)
                            Text("Connection events will appear here.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else events.takeLast(3).asReversed().forEach {
                            Text(it, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolCard(title: String, subtitle: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = modifier.heightIn(min = 120.dp), shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Icon(icon, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
