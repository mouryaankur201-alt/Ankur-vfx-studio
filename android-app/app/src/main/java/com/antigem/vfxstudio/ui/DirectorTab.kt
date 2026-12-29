package com.antigem.vfxstudio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.antigem.vfxstudio.data.AgentEngineMode
import com.antigem.vfxstudio.data.ChatMessage
import com.antigem.vfxstudio.data.MODEL_PRESETS
import com.antigem.vfxstudio.data.MessageRole
import com.antigem.vfxstudio.data.ModelSettings
import com.antigem.vfxstudio.data.SubagentLaneState
import com.antigem.vfxstudio.ui.theme.StudioColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DirectorTab(viewModel: StudioViewModel) {
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val isRunning by viewModel.isAgentRunning.collectAsStateWithLifecycle()
    val health by viewModel.health.collectAsStateWithLifecycle()
    val lanes by viewModel.subagentLanes.collectAsStateWithLifecycle()
    val toolCount = viewModel.activeToolsForAgent().size

    var input by remember { mutableStateOf("") }
    var showModelDialog by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(StudioColors.Bg)
    ) {
        // Header with active model badge, Termux status dot, and Model/OmniRoute Settings button
        Surface(color = StudioColors.Surface, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(if (health.online) StudioColors.Green else StudioColors.Crimson)
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "AntiGem Director",
                            color = StudioColors.TextPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                        Text(
                            text = "${settings.agentMode.label} • ${settings.modelName} • $toolCount tools • #${settings.activeProjectId}",
                            color = StudioColors.TextSecondary,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = { viewModel.launchParallelSwarm() }) {
                        Icon(Icons.Filled.Bolt, contentDescription = "4x Fast Edit", tint = StudioColors.Amber)
                    }
                    IconButton(onClick = { viewModel.clearChat() }) {
                        Icon(Icons.Filled.DeleteSweep, contentDescription = "Clear", tint = StudioColors.TextSecondary)
                    }
                    IconButton(onClick = { showModelDialog = true }) {
                        Icon(Icons.Filled.Settings, contentDescription = "Model & OmniRoute Settings", tint = StudioColors.Cyan)
                    }
                }

                // AntiGem-style Multi-Agent Selector Strip
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AgentEngineMode.entries.forEach { mode ->
                        val selected = settings.agentMode == mode
                        Surface(
                            onClick = { viewModel.setAgentMode(mode) },
                            shape = RoundedCornerShape(16.dp),
                            color = if (selected) StudioColors.CyanDim else StudioColors.SurfaceElevated,
                            border = BorderStroke(
                                1.dp,
                                if (selected) StudioColors.Cyan else StudioColors.Border
                            )
                        ) {
                            Text(
                                text = mode.label,
                                color = if (selected) StudioColors.Cyan else StudioColors.TextSecondary,
                                fontSize = 10.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                }

                // Live 4-Lane Parallel Subagent Monitor
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    lanes.forEach { lane ->
                        SubagentLaneCard(lane, modifier = Modifier.weight(1f))
                    }
                }
            }
        }

        // Messages + Think->Act->Observe step cards
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(messages, key = { it.id }) { msg ->
                ChatBubble(msg)
            }
            if (isRunning) {
                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(6.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = StudioColors.Cyan
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Running ${settings.agentMode.label}...",
                            color = StudioColors.Cyan,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }

        // Quick prompt chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            QuickChip("4x Fast Edit") {
                viewModel.launchParallelSwarm("dark moody glow reel edit", "ANTIGEM VFX")
            }
            QuickChip("Raw Materials") {
                viewModel.generateRawMaterialPack()
            }
            QuickChip("Glow + Kinetic") {
                input = "Add dark_moody_glow VFX (0.5s-4s) and chromatic kinetic_text 'DROP NOW' at 1.0s on project ${settings.activeProjectId}"
            }
            QuickChip("Auto Captions") {
                input = "Use audio__generate_word_captions to add Hinglish word-by-word kinetic captions for project ${settings.activeProjectId}: Bhai yeh VFX edit next level hai!"
            }
            QuickChip("Render MP4") {
                viewModel.triggerFinalRender()
            }
        }

        // Input Composer
        Surface(color = StudioColors.Surface, modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(
                            "Direct ${settings.agentMode.label} (beat cut, glow, VO)...",
                            fontSize = 12.sp
                        )
                    },
                    maxLines = 4,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = StudioColors.Cyan,
                        unfocusedBorderColor = StudioColors.Border,
                        focusedTextColor = StudioColors.TextPrimary,
                        unfocusedTextColor = StudioColors.TextPrimary
                    )
                )
                Spacer(Modifier.width(8.dp))
                if (isRunning) {
                    IconButton(
                        onClick = { viewModel.stopAgent() },
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(StudioColors.Crimson)
                    ) {
                        Icon(Icons.Filled.Stop, contentDescription = "Stop", tint = Color.White)
                    }
                } else {
                    IconButton(
                        onClick = {
                            if (input.isNotBlank()) {
                                viewModel.sendDirectorPrompt(input)
                                input = ""
                            }
                        },
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(StudioColors.Cyan)
                    ) {
                        Icon(Icons.Filled.Send, contentDescription = "Send", tint = Color(0xFF001A20))
                    }
                }
            }
        }
    }

    if (showModelDialog) {
        ModelSettingsDialog(
            initial = settings,
            onDismiss = { showModelDialog = false },
            onSave = {
                viewModel.saveSettings(it)
                showModelDialog = false
            }
        )
    }
}

@Composable
private fun SubagentLaneCard(lane: SubagentLaneState, modifier: Modifier = Modifier) {
    val dotColor = when (lane.status) {
        "running" -> StudioColors.Amber
        "done" -> StudioColors.Green
        "error" -> StudioColors.Crimson
        else -> StudioColors.Border
    }
    Surface(
        color = StudioColors.SurfaceElevated,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, dotColor.copy(alpha = 0.5f)),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = lane.label,
                    color = StudioColors.TextPrimary,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
            Text(
                text = if (lane.elapsedMs > 0) "${lane.elapsedMs}ms" else lane.status.uppercase(),
                color = if (lane.status == "done") StudioColors.Green else StudioColors.TextSecondary,
                fontSize = 8.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun QuickChip(label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = StudioColors.SurfaceElevated,
        border = BorderStroke(1.dp, StudioColors.Border)
    ) {
        Text(
            text = label,
            color = StudioColors.Cyan,
            fontSize = 11.sp,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
        )
    }
}

@Composable
private fun ChatBubble(msg: ChatMessage) {
    val isUser = msg.role == MessageRole.USER
    val accent = when (msg.role) {
        MessageRole.USER -> StudioColors.Cyan
        MessageRole.ASSISTANT -> StudioColors.TextPrimary
        MessageRole.THINK -> StudioColors.Purple
        MessageRole.ACT -> StudioColors.Amber
        MessageRole.OBSERVE -> StudioColors.Green
        MessageRole.ERROR -> StudioColors.Crimson
    }
    val bg = when (msg.role) {
        MessageRole.USER -> Color(0xFF0B2A36)
        MessageRole.ASSISTANT -> StudioColors.SurfaceElevated
        MessageRole.THINK -> Color(0xFF1A142B)
        MessageRole.ACT -> Color(0xFF261E0B)
        MessageRole.OBSERVE -> Color(0xFF0C2319)
        MessageRole.ERROR -> Color(0xFF2A1018)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
    ) {
        Surface(
            color = bg,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
            modifier = Modifier.fillMaxWidth(if (isUser) 0.88f else 0.96f)
        ) {
            Column(modifier = Modifier.padding(10.dp)) {
                if (!isUser) {
                    Text(
                        text = buildString {
                            append(msg.role.name)
                            if (!msg.toolName.isNullOrBlank()) append(" • ${msg.toolName}")
                        },
                        color = accent,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(3.dp))
                }
                Text(
                    text = msg.content,
                    color = StudioColors.TextPrimary,
                    fontSize = if (msg.role in listOf(MessageRole.ACT, MessageRole.OBSERVE)) 11.sp else 13.sp,
                    fontFamily = if (msg.role in listOf(MessageRole.ACT, MessageRole.OBSERVE)) {
                        FontFamily.Monospace
                    } else FontFamily.Default
                )
            }
        }
    }
}

@Composable
private fun ModelSettingsDialog(
    initial: ModelSettings,
    onDismiss: () -> Unit,
    onSave: (ModelSettings) -> Unit
) {
    var baseUrl by remember { mutableStateOf(initial.baseUrl) }
    var modelName by remember { mutableStateOf(initial.modelName) }
    var apiKey by remember { mutableStateOf(initial.apiKey) }
    var termuxUrl by remember { mutableStateOf(initial.termuxBaseUrl) }
    var projectId by remember { mutableStateOf(initial.activeProjectId) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioColors.Surface,
        title = { Text("OmniRoute & Model Switcher", color = StudioColors.TextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Pick OmniRoute or any OpenAI-compatible API / personal key (saved in DataStore).",
                    color = StudioColors.TextSecondary,
                    fontSize = 11.sp
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    MODEL_PRESETS.forEach { preset ->
                        QuickChip(preset.label) {
                            baseUrl = preset.baseUrl
                            modelName = preset.modelName
                        }
                    }
                }
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Base URL (OmniRoute / OpenAI)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = modelName,
                    onValueChange = { modelName = it },
                    label = { Text("Model Name (auto / Neon / Helium)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("Personal API / OmniRoute Key") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = termuxUrl,
                    onValueChange = { termuxUrl = it },
                    label = { Text("Termux Engine URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = projectId,
                    onValueChange = { projectId = it },
                    label = { Text("Active Project ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        initial.copy(
                            baseUrl = baseUrl,
                            modelName = modelName,
                            apiKey = apiKey,
                            termuxBaseUrl = termuxUrl,
                            activeProjectId = projectId
                        )
                    )
                },
                colors = ButtonDefaults.buttonColors(containerColor = StudioColors.Cyan)
            ) {
                Text("Save", color = Color(0xFF001A20), fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = StudioColors.TextSecondary)
            }
        }
    )
}
