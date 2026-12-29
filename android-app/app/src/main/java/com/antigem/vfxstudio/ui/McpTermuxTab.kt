package com.antigem.vfxstudio.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.antigem.vfxstudio.core.TermuxBridge
import com.antigem.vfxstudio.data.McpToolSpec
import com.antigem.vfxstudio.ui.theme.StudioColors
import kotlinx.coroutines.delay

@Composable
fun McpTermuxTab(viewModel: StudioViewModel) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val health by viewModel.health.collectAsStateWithLifecycle()
    val env by viewModel.envStatus.collectAsStateWithLifecycle()
    val projects by viewModel.projects.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val logs by viewModel.engineLogs.collectAsStateWithLifecycle()
    val cliAgents by viewModel.cliAgents.collectAsStateWithLifecycle()
    val assetCounts by viewModel.assetCounts.collectAsStateWithLifecycle()
    val serviceRunning by viewModel.serviceRunning.collectAsStateWithLifecycle()
    val allTools = viewModel.allAvailableTools()

    var showAddMcpDialog by remember { mutableStateOf(false) }

    val mediaPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importRawMediaFromUri(uri)
    }

    LaunchedEffect(Unit) {
        while (true) {
            viewModel.refreshLogs()
            delay(3500L)
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(StudioColors.Bg)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Engine Health + One-Tap Controls + Foreground Service
        item {
            Surface(
                color = StudioColors.Surface,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(
                    1.dp,
                    if (health.online) StudioColors.Green.copy(0.55f) else StudioColors.Crimson.copy(0.5f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(12.dp)
                                .clip(CircleShape)
                                .background(if (health.online) StudioColors.Green else StudioColors.Crimson)
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (health.online) "Termux Engine ONLINE (${health.latencyMs}ms)" else "Termux Engine OFFLINE",
                                color = StudioColors.TextPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp
                            )
                            Text(
                                text = "${settings.termuxBaseUrl} • ${allTools.count { settings.enabledMcpServers.contains(it.server) }}/${allTools.size} tools armed",
                                color = StudioColors.TextSecondary,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        IconButton(onClick = { viewModel.refreshTermuxStatus() }) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Refresh", tint = StudioColors.Cyan)
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { viewModel.oneTapSetupAndStart() },
                            colors = ButtonDefaults.buttonColors(containerColor = StudioColors.Cyan),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1.25f)
                        ) {
                            Icon(Icons.Filled.Build, contentDescription = null, tint = Color(0xFF001A20), modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Setup & Start", color = Color(0xFF001A20), fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                        Button(
                            onClick = { viewModel.oneTapStartEngine() },
                            colors = ButtonDefaults.buttonColors(containerColor = StudioColors.Green),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(0.85f)
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
                            Text("Start", color = Color.Black, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                        Button(
                            onClick = { viewModel.oneTapStopEngine() },
                            colors = ButtonDefaults.buttonColors(containerColor = StudioColors.Crimson),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(0.85f)
                        ) {
                            Icon(Icons.Filled.Stop, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                            Text("Stop", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Persistent Foreground Service",
                                color = StudioColors.TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                if (serviceRunning) "Watchdog notification active (4s poll)" else "Auto-monitor Termux + quick actions",
                                color = StudioColors.TextSecondary,
                                fontSize = 10.sp
                            )
                        }
                        Switch(
                            checked = settings.watchdogEnabled,
                            onCheckedChange = { viewModel.toggleForegroundService(it) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color(0xFF001A20),
                                checkedTrackColor = StudioColors.Cyan
                            )
                        )
                    }
                }
            }
        }

        // 2. Built-in Raw Material Hub (LUTs, SFX, Beats & Phone Gallery Import)
        item {
            Surface(
                color = StudioColors.Surface,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, StudioColors.Purple.copy(0.5f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Raw Material Hub (In-App Assets)",
                        color = StudioColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                    Text(
                        "LUTs: ${assetCounts.luts} • SFX/Loops: ${assetCounts.sfx} • Fonts: ${assetCounts.fonts} (/sdcard/AntiGemStudio/assets/)",
                        color = StudioColors.TextSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { viewModel.generateRawMaterialPack() },
                            colors = ButtonDefaults.buttonColors(containerColor = StudioColors.Purple),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.LibraryMusic, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Get Starter Pack", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = {
                                mediaPicker.launch(arrayOf("video/*", "audio/*", "image/*"))
                            },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.UploadFile, contentDescription = null, tint = StudioColors.Cyan, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Import Media", color = StudioColors.Cyan, fontSize = 11.sp, maxLines = 1)
                        }
                    }
                }
            }
        }

        // 3. AntiGem CLI Agents Status (Antigravity / Claude Code / OpenCode)
        item {
            Surface(
                color = StudioColors.Surface,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, StudioColors.Border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "AntiGem Editing Agents (Termux CLI)",
                        color = StudioColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                    if (cliAgents.isEmpty()) {
                        Text(
                            "Start Termux engine to detect Antigravity (agy), Claude Code (claude), and OpenCode (opencode).",
                            color = StudioColors.TextSecondary,
                            fontSize = 11.sp
                        )
                    } else {
                        cliAgents.forEach { a ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (a.installed) Icons.Filled.CheckCircle else Icons.Filled.ErrorOutline,
                                    contentDescription = null,
                                    tint = if (a.installed) StudioColors.Green else StudioColors.TextSecondary,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(a.label, color = StudioColors.TextPrimary, fontSize = 12.sp, modifier = Modifier.weight(1f))
                                if (a.installed) {
                                    Text(
                                        text = "READY",
                                        color = StudioColors.Green,
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                } else {
                                    Surface(
                                        onClick = { viewModel.installCliAgent(a.id) },
                                        color = StudioColors.SurfaceElevated,
                                        shape = RoundedCornerShape(8.dp),
                                        border = BorderStroke(1.dp, StudioColors.Cyan)
                                    ) {
                                        Text(
                                            text = "Install",
                                            color = StudioColors.Cyan,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                        )
                                    }
                                }
                            }
                        }
                        OutlinedButton(
                            onClick = { viewModel.installCliAgent("omniroute") },
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Install & Launch OmniRoute in Termux", fontSize = 10.sp, color = StudioColors.Amber)
                        }
                    }
                }
            }
        }

        // 4. Custom External MCP Servers & Keys (OmniRoute / GitHub / Remote HTTP)
        item {
            Surface(
                color = StudioColors.Surface,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, StudioColors.Border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Custom MCP Servers & Keys",
                            color = StudioColors.TextPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Surface(
                            onClick = { viewModel.syncExternalMcpTools() },
                            color = StudioColors.SurfaceElevated,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, StudioColors.Green)
                        ) {
                            Text(
                                "Sync",
                                color = StudioColors.Green,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        Surface(
                            onClick = { showAddMcpDialog = true },
                            color = StudioColors.CyanDim,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, StudioColors.Cyan)
                        ) {
                            Text(
                                "+ Add",
                                color = StudioColors.Cyan,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    if (settings.externalMcpServers.isEmpty()) {
                        Text(
                            "Add your personal OmniRoute, GitHub, or remote HTTP MCP endpoints + Bearer API keys (stored locally in DataStore).",
                            color = StudioColors.TextSecondary,
                            fontSize = 10.sp
                        )
                    } else {
                        settings.externalMcpServers.forEach { ext ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(ext.name, color = StudioColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    Text(ext.url, color = StudioColors.TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                                }
                                Switch(
                                    checked = ext.enabled,
                                    onCheckedChange = { viewModel.toggleExternalMcpServer(ext.id, it) }
                                )
                                IconButton(onClick = { viewModel.removeExternalMcpServer(ext.id) }) {
                                    Icon(Icons.Filled.Delete, contentDescription = "Remove", tint = StudioColors.Crimson, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }

        // 5. One-Tap Readiness Checklist
        item {
            Surface(
                color = StudioColors.Surface,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, StudioColors.Border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "One-Tap Readiness Checklist",
                        color = StudioColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                    ChecklistRow("Termux App Installed", env.termuxInstalled, "Open") {
                        TermuxBridge.openTermuxApp(context)
                    }
                    ChecklistRow("RUN_COMMAND Permission", env.runCommandGranted, "Allow") {
                        TermuxBridge.openAppInfoSettings(context)
                    }
                    ChecklistRow("Shared Storage (/sdcard/AntiGemStudio)", env.storageGranted, "Grant") {
                        TermuxBridge.openStorageSettings(context)
                    }
                    ChecklistRow("Battery Unrestricted", env.batteryUnrestricted, "Fix") {
                        TermuxBridge.openBatteryOptimizationSettings(context)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { clipboard.setText(AnnotatedString(TermuxBridge.ONE_TAP_SETUP_SCRIPT)) },
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp), tint = StudioColors.Cyan)
                            Spacer(Modifier.width(4.dp))
                            Text("Copy Setup Script", fontSize = 10.sp, color = StudioColors.Cyan)
                        }
                        OutlinedButton(
                            onClick = { TermuxBridge.openTermuxApp(context) },
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(14.dp), tint = StudioColors.TextPrimary)
                            Spacer(Modifier.width(4.dp))
                            Text("Open Termux", fontSize = 10.sp, color = StudioColors.TextPrimary)
                        }
                    }
                }
            }
        }

        // 6. Per-Server MCP Toggles
        item {
            Surface(
                color = StudioColors.Surface,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, StudioColors.Border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Built-in MCP Server Toggles",
                        color = StudioColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                    listOf(
                        Triple("timeline", "Timeline MCP", "9 tools • clips, beats, speed ramps, layers"),
                        Triple("vfx", "VFX & Motion MCP", "4 tools • glow flare, glitch, RGBA text, MP4"),
                        Triple("audio", "Audio & Assets MCP", "4 tools • keyframes, scipy beats, Hindi TTS"),
                        Triple("browser", "AI Browser MCP", "3 tools • Flow, Vids, cookie-auth downloads")
                    ).forEach { (key, title, desc) ->
                        val enabled = settings.enabledMcpServers.contains(key)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(title, color = StudioColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                Text(desc, color = StudioColors.TextSecondary, fontSize = 10.sp)
                            }
                            Switch(
                                checked = enabled,
                                onCheckedChange = { viewModel.toggleMcpServer(key, it) },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color(0xFF001A20),
                                    checkedTrackColor = StudioColors.Green
                                )
                            )
                        }
                    }
                }
            }
        }

        // 7. Live Engine Log Console
        item {
            Surface(
                color = Color(0xFF05070B),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, StudioColors.Border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Live Engine Log (engine.log)",
                            color = StudioColors.Cyan,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { viewModel.refreshLogs() }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Refresh logs", tint = StudioColors.TextSecondary, modifier = Modifier.size(16.dp))
                        }
                        IconButton(onClick = { viewModel.clearLogs() }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Filled.DeleteSweep, contentDescription = "Clear logs", tint = StudioColors.TextSecondary, modifier = Modifier.size(16.dp))
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    val logText = if (logs.isEmpty()) {
                        "No engine logs yet. Tap 'Setup & Start' or 'Start' above."
                    } else {
                        logs.takeLast(24).joinToString("\n")
                    }
                    Text(
                        text = logText,
                        color = Color(0xFFB7F7D4),
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }

        // 8. Projects Section
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    "Projects (${projects.size})",
                    color = StudioColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        val id = "reel_${System.currentTimeMillis() % 10000}"
                        viewModel.createQuickProject(id, "Studio Reel $id", 30)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = StudioColors.Cyan),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, tint = Color(0xFF001A20))
                    Spacer(Modifier.width(4.dp))
                    Text("New Reel", color = Color(0xFF001A20), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        items(projects, key = { it.projectId }) { proj ->
            val active = proj.projectId == settings.activeProjectId
            Surface(
                onClick = { viewModel.setActiveProject(proj.projectId) },
                color = if (active) Color(0xFF0B2A36) else StudioColors.Surface,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, if (active) StudioColors.Cyan else StudioColors.Border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        "${proj.name} (${proj.projectId})",
                        color = StudioColors.TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                    Text(
                        "${proj.fps}fps • ${proj.durationSec}s • V:${proj.videoCount} FX:${proj.vfxCount} MG:${proj.mgCount} A:${proj.audioCount} Beats:${proj.beatsCount}",
                        color = StudioColors.TextSecondary,
                        fontSize = 11.sp
                    )
                    if (!proj.lastExportPath.isNullOrBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Surface(
                            onClick = { viewModel.shareProjectExport(proj.projectId) },
                            color = StudioColors.Green.copy(alpha = 0.16f),
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, StudioColors.Green)
                        ) {
                            Text(
                                "Share final.mp4",
                                color = StudioColors.Green,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
        }

        // 9. Connected MCP Tools Catalog
        item {
            Text(
                "Connected MCP Tools (${allTools.size})",
                color = StudioColors.TextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp
            )
        }

        items(allTools, key = { it.qualifiedName }) { tool ->
            ToolSpecCard(tool, enabled = settings.enabledMcpServers.contains(tool.server))
        }
    }

    if (showAddMcpDialog) {
        AddExternalMcpDialog(
            onDismiss = { showAddMcpDialog = false },
            onAdd = { name, url, key ->
                viewModel.addExternalMcpServer(name, url, key)
                showAddMcpDialog = false
            }
        )
    }
}

@Composable
private fun AddExternalMcpDialog(
    onDismiss: () -> Unit,
    onAdd: (String, String, String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioColors.Surface,
        title = { Text("Add Custom MCP Server / Key", color = StudioColors.TextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name (e.g. OmniRoute MCP / GitHub)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Server URL (https://... or http://127.0.0.1:...)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("Bearer API / MCP Key (optional)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onAdd(name, url, apiKey) },
                colors = ButtonDefaults.buttonColors(containerColor = StudioColors.Cyan)
            ) {
                Text("Add", color = Color(0xFF001A20), fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = StudioColors.TextSecondary)
            }
        }
    )
}

@Composable
private fun ChecklistRow(
    label: String,
    ok: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (ok) Icons.Filled.CheckCircle else Icons.Filled.ErrorOutline,
            contentDescription = null,
            tint = if (ok) StudioColors.Green else StudioColors.Amber,
            modifier = Modifier.size(16.dp)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = label,
            color = StudioColors.TextPrimary,
            fontSize = 11.sp,
            modifier = Modifier.weight(1f)
        )
        if (!ok) {
            Surface(
                onClick = onAction,
                color = StudioColors.SurfaceElevated,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, StudioColors.Amber)
            ) {
                Text(
                    text = actionLabel,
                    color = StudioColors.Amber,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }
    }
}

@Composable
private fun ToolSpecCard(tool: McpToolSpec, enabled: Boolean) {
    val badgeColor = when (tool.server) {
        "timeline" -> StudioColors.Cyan
        "vfx" -> StudioColors.Crimson
        "audio" -> StudioColors.Green
        else -> StudioColors.Purple
    }
    Surface(
        color = StudioColors.Surface.copy(alpha = if (enabled) 1f else 0.45f),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, StudioColors.Border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    color = badgeColor.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = tool.server.uppercase(),
                        color = badgeColor,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = tool.name,
                    color = StudioColors.TextPrimary,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                if (!enabled) {
                    Text("PAUSED", color = StudioColors.TextSecondary, fontSize = 9.sp)
                }
            }
            if (tool.description.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = tool.description,
                    color = StudioColors.TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 2
                )
            }
        }
    }
}
