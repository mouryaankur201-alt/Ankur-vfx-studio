package com.antigem.vfxstudio.ui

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
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.antigem.vfxstudio.data.McpToolSpec
import com.antigem.vfxstudio.ui.theme.StudioColors

private const val TERMUX_START_CMD = "cd ~/antigem-vfx-studio/termux-engine && python3 orchestrator.py"

@Composable
fun McpTermuxTab(viewModel: StudioViewModel) {
    val health by viewModel.health.collectAsStateWithLifecycle()
    val projects by viewModel.projects.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val tools = viewModel.allAvailableTools()
    val clipboard = LocalClipboardManager.current

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(StudioColors.Bg)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Health Card
        item {
            Surface(
                color = StudioColors.Surface,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, if (health.online) StudioColors.Green.copy(0.5f) else StudioColors.Crimson.copy(0.5f)),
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
                        Text(
                            text = if (health.online) "Termux Engine ONLINE (${health.latencyMs}ms)" else "Termux Engine OFFLINE",
                            color = StudioColors.TextPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { viewModel.refreshTermuxStatus() }) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Refresh", tint = StudioColors.Cyan)
                        }
                    }
                    Text(
                        text = "Endpoint: ${settings.termuxBaseUrl}\nWS: ${health.wsEndpoint}\nStorage: ${health.studioRoot}",
                        color = StudioColors.TextSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    if (!health.error.isNullOrBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(health.error!!, color = StudioColors.Crimson, fontSize = 11.sp)
                    }
                }
            }
        }

        // Copyable Termux Start Command
        item {
            Surface(
                color = StudioColors.Surface,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, StudioColors.Border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        "Quick Termux Start Command",
                        color = StudioColors.TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF06080D), RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = TERMUX_START_CMD,
                            color = StudioColors.Cyan,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { clipboard.setText(AnnotatedString(TERMUX_START_CMD)) }
                        ) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = "Copy", tint = StudioColors.Cyan)
                        }
                    }
                }
            }
        }

        // Projects Section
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
                }
            }
        }

        // Connected MCP Tools List
        item {
            Text(
                "Connected MCP Tools (${tools.size})",
                color = StudioColors.TextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp
            )
        }

        items(tools, key = { it.qualifiedName }) { tool ->
            ToolSpecCard(tool)
        }
    }
}

@Composable
private fun ToolSpecCard(tool: McpToolSpec) {
    val badgeColor = when (tool.server) {
        "timeline" -> StudioColors.Cyan
        "vfx" -> StudioColors.Crimson
        "audio" -> StudioColors.Green
        else -> StudioColors.Purple
    }
    Surface(
        color = StudioColors.Surface,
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
                    fontWeight = FontWeight.SemiBold
                )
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
